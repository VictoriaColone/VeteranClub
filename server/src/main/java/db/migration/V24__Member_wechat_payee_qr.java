package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.DatabaseMetaData;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Adds admin-configured WeChat payee QR storage for qualified players and per-withdrawal QR snapshots
 * so players with a configured QR can initiate WeChat withdrawals without a bank card or front-end setup.
 */
public class V24__Member_wechat_payee_qr extends BaseJavaMigration {
    private static final List<String> NULLABLE_BANK_COLUMNS = List.of("holder_cipher", "number_cipher", "bank_name", "last_four");

    @Override public Integer getChecksum() { return 1; }

    @Override
    public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        var metadata = db.getMetaData();
        boolean mysql = "MySQL".equals(metadata.getDatabaseProductName());
        String catalog = mysql ? db.getCatalog() : null, schema = mysql ? null : db.getSchema();
        boolean upper = metadata.storesUpperCaseIdentifiers();

        boolean memberQrExists = tableExists(metadata, catalog, schema, ident("member_wechat_payee_qr", upper));
        boolean snapshotQrExists = tableExists(metadata, catalog, schema, ident("withdrawal_wechat_qr", upper));
        boolean channelExists = columns(metadata, catalog, schema, ident("withdrawal_request", upper)).containsKey("channel");

        int present = (memberQrExists ? 1 : 0) + (snapshotQrExists ? 1 : 0) + (channelExists ? 1 : 0);
        if (present > 0 && present < 3) {
            throw new SQLException("V24 found a partially installed WeChat payee QR schema");
        }
        if (present == 0) {
            try (var ddl = getClass().getResourceAsStream("/db/schema/member-wechat-payee-qr-v24.sql");
                    var statement = db.createStatement()) {
                for (String sql : new String(Objects.requireNonNull(ddl).readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    String clean = sql.lines().filter(line -> !line.trim().startsWith("--")).reduce("", (a, b) -> a + "\n" + b);
                    if (!clean.isBlank()) statement.execute(clean);
                }
            }
        }

        try (var statement = db.createStatement()) {
            try (var ignored = statement.executeQuery("SELECT player_id,qr_image,updated_by,updated_at FROM member_wechat_payee_qr WHERE 1=0")) {}
            try (var ignored = statement.executeQuery("SELECT withdrawal_id,qr_image FROM withdrawal_wechat_qr WHERE 1=0")) {}
            try (var res = statement.executeQuery("SELECT channel,holder_cipher,number_cipher,bank_name,last_four FROM withdrawal_request WHERE 1=0")) {
                var meta = res.getMetaData();
                if (meta.isNullable(1) != ResultSetMetaData.columnNoNulls) {
                    throw new SQLException("V24 requires withdrawal_request.channel NOT NULL");
                }
                for (int i = 2; i <= 5; i++) {
                    if (meta.isNullable(i) == ResultSetMetaData.columnNoNulls) {
                        throw new SQLException("V24 requires nullable bank column " + NULLABLE_BANK_COLUMNS.get(i - 2));
                    }
                }
            }
        }
    }

    private static String ident(String name, boolean upper) {
        return upper ? name.toUpperCase(Locale.ROOT) : name;
    }

    private static boolean tableExists(DatabaseMetaData metadata, String catalog, String schema, String table) throws SQLException {
        try (var rows = metadata.getTables(catalog, schema, table, new String[]{"TABLE"})) {
            return rows.next();
        }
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
