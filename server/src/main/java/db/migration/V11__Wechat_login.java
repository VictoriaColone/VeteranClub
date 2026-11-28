package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Verifies the DBA-installed OAuth state table for DML-only application accounts. */
public class V11__Wechat_login extends BaseJavaMigration {
    private static final String TABLE = "wechat_login_state";

    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        var metadata = db.getMetaData();
        boolean mysql = "MySQL".equals(metadata.getDatabaseProductName());
        String catalog = mysql ? db.getCatalog() : null;
        String schema = mysql ? null : db.getSchema();
        try (var query = db.prepareStatement(
                "SELECT table_name FROM information_schema.tables WHERE table_schema=? AND LOWER(table_name)=?")) {
            query.setString(1, mysql ? catalog : schema);
            query.setString(2, TABLE);
            String actualTable;
            try (var rows = query.executeQuery()) {
                actualTable = rows.next() ? rows.getString(1) : null;
            }
            if (actualTable == null) {
                try (var ddl = getClass().getResourceAsStream("/db/schema/wechat-login-v11.sql");
                        var statement = db.createStatement()) {
                    statement.execute(new String(Objects.requireNonNull(ddl).readAllBytes(), StandardCharsets.UTF_8));
                }
                actualTable = metadata.storesUpperCaseIdentifiers() ? TABLE.toUpperCase(Locale.ROOT) : TABLE;
            }
            verify(db, catalog, schema, actualTable);
        }
    }

    private void verify(Connection db, String catalog, String schema, String table) throws SQLException {
        var metadata = db.getMetaData();
        try (var statement = db.createStatement();
                var ignored = statement.executeQuery("SELECT state_hash,browser_hash,account_id,session_hash,expires_at FROM wechat_login_state WHERE 1=0")) {
            // Confirm that the runtime account can access the required columns.
        }
        try (var keys = metadata.getPrimaryKeys(catalog, schema, table)) {
            if (!keys.next() || !"state_hash".equalsIgnoreCase(keys.getString("COLUMN_NAME")) || keys.next()) {
                throw new SQLException("Invalid wechat_login_state primary key");
            }
        }
        Map<String, String> indexColumns = new HashMap<>();
        try (var rows = metadata.getIndexInfo(catalog, schema, table, false, false)) {
            while (rows.next()) {
                String name = rows.getString("INDEX_NAME");
                String column = rows.getString("COLUMN_NAME");
                if (name != null && column != null && rows.getShort("ORDINAL_POSITION") == 1) {
                    indexColumns.put(name.toLowerCase(Locale.ROOT), column.toLowerCase(Locale.ROOT));
                }
            }
        }
        if (!"expires_at".equals(indexColumns.get("ix_wechat_login_state_expiry"))
                || !"account_id".equals(indexColumns.get("ix_wechat_login_state_account"))) {
            throw new SQLException("Required wechat_login_state indexes are missing");
        }
    }
}
