package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Retires the WeChat balance cash-out channel added by V20. The schema returns to bank-only
 * withdrawals. Any recorded WeChat payout stops the migration so funds are reconciled manually first.
 */
public class V21__Remove_wechat_balance_withdrawals extends BaseJavaMigration {
    private static final List<String> WECHAT_TABLES = List.of(
        "wallet_wechat_bill", "wallet_wechat_payout", "wallet_wechat_merchant_quota", "wallet_wechat_authorization");
    private static final List<String> BANK_COLUMNS = List.of("holder_cipher", "number_cipher", "bank_name", "last_four");

    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws Exception {
        var database = context.getConnection();
        var metadata = database.getMetaData();
        boolean mysql = "MySQL".equals(metadata.getDatabaseProductName());
        String catalog = mysql ? database.getCatalog() : null, schema = mysql ? null : database.getSchema();
        boolean upper = metadata.storesUpperCaseIdentifiers();
        int present = 0;
        for (String table : WECHAT_TABLES) if (exists(metadata, catalog, schema, name(table, upper))) present++;
        boolean settled = columns(metadata, catalog, schema, name("withdrawal_allocation", upper)).containsKey("settled_amount");

        if (present > 0 || settled) {
            // A DBA may already have run the same DDL; partially removed schemas need manual review.
            if (present != WECHAT_TABLES.size() || !settled) throw new SQLException("V21 found a partially removed WeChat withdrawal schema");
            requireEmpty(database, "SELECT COUNT(*) FROM wallet_wechat_payout", "WeChat payouts exist; reconcile them before V21");
            requireEmpty(database, "SELECT COUNT(*) FROM wallet_wechat_bill", "WeChat transfer bills exist; reconcile them before V21");
            requireEmpty(database, "SELECT COUNT(*) FROM withdrawal_allocation WHERE settled_amount<>0", "Partially settled withdrawals exist");
            requireEmpty(database, """
                SELECT COUNT(*) FROM withdrawal_request
                WHERE holder_cipher IS NULL OR number_cipher IS NULL OR bank_name IS NULL OR last_four IS NULL
                """, "Withdrawals without a bank snapshot exist");
            try (var ddl = getClass().getResourceAsStream("/db/schema/remove-wechat-balance-withdrawals-v21.sql");
                    var statement = database.createStatement()) {
                if (ddl == null) throw new SQLException("Missing V21 withdrawal DDL");
                for (String sql : new String(ddl.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    String clean = sql.lines().filter(line -> !line.trim().startsWith("--")).reduce("", (a, b) -> a + "\n" + b);
                    if (!clean.isBlank()) statement.execute(clean);
                }
            }
        }

        for (String table : WECHAT_TABLES) {
            if (exists(metadata, catalog, schema, name(table, upper))) throw new SQLException("V21 could not remove " + table);
        }
        if (columns(metadata, catalog, schema, name("withdrawal_allocation", upper)).containsKey("settled_amount")) {
            throw new SQLException("V21 could not remove withdrawal_allocation.settled_amount");
        }
        var request = columns(metadata, catalog, schema, name("withdrawal_request", upper));
        for (String column : BANK_COLUMNS) {
            Boolean nullable = request.get(column);
            if (nullable == null || nullable) throw new SQLException("V21 requires withdrawal_request." + column + " NOT NULL");
        }
    }

    private static void requireEmpty(Connection database, String sql, String message) throws SQLException {
        try (var statement = database.createStatement(); var rows = statement.executeQuery(sql)) {
            if (!rows.next() || rows.getLong(1) != 0) throw new SQLException(message);
        }
    }

    private static String name(String table, boolean upper) { return upper ? table.toUpperCase(Locale.ROOT) : table; }

    private static boolean exists(DatabaseMetaData metadata, String catalog, String schema, String table) throws SQLException {
        try (var rows = metadata.getTables(catalog, schema, table, new String[]{"TABLE"})) { return rows.next(); }
    }

    private static Map<String, Boolean> columns(DatabaseMetaData metadata, String catalog, String schema, String table) throws SQLException {
        Map<String, Boolean> result = new HashMap<>();
        try (var rows = metadata.getColumns(catalog, schema, table, null)) {
            while (rows.next()) {
                result.put(rows.getString("COLUMN_NAME").toLowerCase(Locale.ROOT),
                    rows.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls);
            }
        }
        return result;
    }
}
