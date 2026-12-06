package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V20__Wechat_balance_withdrawals extends BaseJavaMigration {
    private static final String AUTHORIZATION = "wallet_wechat_authorization";
    private static final String PAYOUT = "wallet_wechat_payout";
    private static final String QUOTA = "wallet_wechat_merchant_quota";
    private static final String BILL = "wallet_wechat_bill";
    private static final Map<String, Integer> BANK_COLUMNS = Map.of(
        "holder_cipher", 1024, "number_cipher", 1024, "bank_name", 80, "last_four", 4);
    private static final List<String> NEW_TABLES = List.of(AUTHORIZATION, PAYOUT, QUOTA, BILL);

    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws Exception {
        var database = context.getConnection();
        var metadata = database.getMetaData();
        boolean mysql = "MySQL".equals(metadata.getDatabaseProductName());
        var schema = new Schema(metadata, mysql ? database.getCatalog() : null, mysql ? null : database.getSchema());
        int newTables = 0;
        for (String table : NEW_TABLES) if (!schema.columns(table).isEmpty()) newTables++;
        var allocation = schema.columns("withdrawal_allocation");
        if (newTables == 0 && !allocation.containsKey("settled_amount")) {
            verifyBankFields(schema, false);
            try (var ddl = getClass().getResourceAsStream("/db/schema/wechat-balance-withdrawals-v20.sql");
                    var statement = database.createStatement()) {
                if (ddl == null) throw new SQLException("Missing V20 withdrawal DDL");
                for (String sql : new String(ddl.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!sql.isBlank()) statement.execute(sql);
                }
            }
        }

        // A DBA may pre-create the schema from the same SQL. Registration then only reads metadata.
        verifyBankFields(schema, true);
        var settled = schema.columns("withdrawal_allocation").get("settled_amount");
        if (settled == null || settled.type != Types.BIGINT || settled.nullable || settled.defaultValue == null
                || !settled.defaultValue.replaceAll("[\\s()']", "").equalsIgnoreCase("0")) {
            throw new SQLException("Invalid V20 settled withdrawal allocation column");
        }
        schema.verifyTable(AUTHORIZATION, List.of("user_id", "app_id"), List.of(
            "merchant_id","request_no","recipient_scope","legal_name_scope","state","provider_authorization_id",
            "package_cipher","created_at","updated_at"));
        schema.verifyTable(PAYOUT, List.of("withdrawal_id"), List.of(
            "user_id","app_id","merchant_id","recipient_scope","legal_name_scope","legal_name_cipher","authorization_no",
            "provider_authorization_id","paid_amount","state","active_bill_no","run_at","lease_token","lease_until"));
        schema.verifyTable(QUOTA, List.of("merchant_id"), List.of());
        schema.verifyTable(BILL, List.of("bill_no"), List.of(
            "withdrawal_id","merchant_id","recipient_scope","amount","state","created_at","reserved_day",
            "finished_day","provider_bill_no"));
        schema.verifyUnique(AUTHORIZATION, "request_no");
        schema.verifyUnique(BILL, "provider_bill_no");
        schema.verifyForeignKey(PAYOUT,"withdrawal_id","withdrawal_request","id");
        schema.verifyForeignKey(BILL,"withdrawal_id","withdrawal_request","id");
        if (mysql) verifyTransactionalTables(database);
    }

    private static void verifyTransactionalTables(Connection database) throws SQLException {
        try (var statement = database.prepareStatement("""
            SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=?
              AND table_name IN ('wallet_wechat_authorization','wallet_wechat_payout','wallet_wechat_merchant_quota',
                                 'wallet_wechat_bill','wallet_income','withdrawal_request','withdrawal_allocation')
              AND UPPER(engine)='INNODB' AND table_type='BASE TABLE'
            """)) {
            statement.setString(1,database.getCatalog());
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || rows.getInt(1)!=7) throw new SQLException("V20 withdrawal requires transactional InnoDB tables");
            }
        }
    }

    private static void verifyBankFields(Schema schema, boolean nullable) throws SQLException {
        var withdrawal = schema.columns("withdrawal_request");
        for (var column : BANK_COLUMNS.entrySet()) {
            var metadata = withdrawal.get(column.getKey());
            if (metadata == null || metadata.type != Types.VARCHAR || metadata.size != column.getValue() || metadata.nullable != nullable) {
                throw new SQLException("Invalid V20 withdrawal account fields; verify DBA schema pre-creation");
            }
        }
    }

    private record Column(int type, int size, boolean nullable, String defaultValue) {}

    private record Schema(DatabaseMetaData db, String catalog, String schema) {
        private String identifier(String name) throws SQLException {
            return db.storesUpperCaseIdentifiers() ? name.toUpperCase(Locale.ROOT) : name;
        }

        Map<String, Column> columns(String table) throws SQLException {
            Map<String, Column> columns = new HashMap<>();
            try (var rows = db.getColumns(catalog, schema, identifier(table), null)) {
                while (rows.next()) {
                    if (!table.equalsIgnoreCase(rows.getString("TABLE_NAME"))) continue;
                    columns.put(rows.getString("COLUMN_NAME").toLowerCase(Locale.ROOT),
                        new Column(rows.getInt("DATA_TYPE"), rows.getInt("COLUMN_SIZE"),
                            rows.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls, rows.getString("COLUMN_DEF")));
                }
            }
            return columns;
        }

        void verifyTable(String table, List<String> primary, List<String> fields) throws SQLException {
            var columns = columns(table);
            Map<Short, String> key = new TreeMap<>();
            try (var rows = db.getPrimaryKeys(catalog, schema, identifier(table))) {
                while (rows.next()) key.put(rows.getShort("KEY_SEQ"), rows.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
            }
            if (columns.size() != primary.size() + fields.size() || !columns.keySet().containsAll(fields)
                    || !List.copyOf(key.values()).equals(primary)) {
                throw new SQLException("Incomplete V20 table " + table);
            }
        }

        void verifyUnique(String table, String expected) throws SQLException {
            Map<String, Map<Short, String>> indexes = new HashMap<>();
            try (var rows = db.getIndexInfo(catalog, schema, identifier(table), true, false)) {
                while (rows.next()) {
                    String column = rows.getString("COLUMN_NAME");
                    if (column != null) indexes.computeIfAbsent(rows.getString("INDEX_NAME"), ignored -> new TreeMap<>())
                        .put(rows.getShort("ORDINAL_POSITION"), column.toLowerCase(Locale.ROOT));
                }
            }
            if (indexes.values().stream().noneMatch(key -> List.copyOf(key.values()).equals(List.of(expected)))) {
                throw new SQLException("Missing V20 unique transfer identifier in " + table);
            }
        }

        void verifyForeignKey(String table, String column, String target, String targetColumn) throws SQLException {
            try (var rows = db.getImportedKeys(catalog, schema, identifier(table))) {
                while (rows.next()) {
                    short rule = rows.getShort("DELETE_RULE");
                    if (column.equalsIgnoreCase(rows.getString("FKCOLUMN_NAME"))
                            && target.equalsIgnoreCase(rows.getString("PKTABLE_NAME"))
                            && targetColumn.equalsIgnoreCase(rows.getString("PKCOLUMN_NAME"))
                            && (rule == DatabaseMetaData.importedKeyNoAction || rule == DatabaseMetaData.importedKeyRestrict)) return;
                }
            }
            throw new SQLException("Missing V20 wallet foreign key in " + table);
        }
    }
}
