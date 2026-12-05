package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Objects;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V12__Account_avatars extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        var metadata = db.getMetaData();
        boolean mysql = "MySQL".equals(metadata.getDatabaseProductName());
        String schema = mysql ? db.getCatalog() : db.getSchema();
        String table;
        try (var query = db.prepareStatement(
                "SELECT table_name FROM information_schema.tables WHERE table_schema=? AND LOWER(table_name)='account_avatar'")) {
            query.setString(1, schema);
            try (var rows = query.executeQuery()) {
                if (rows.next()) table = rows.getString(1);
                else {
                    try (var ddl = getClass().getResourceAsStream("/db/schema/account-avatars-v12.sql");
                            var statement = db.createStatement()) {
                        statement.execute(new String(Objects.requireNonNull(ddl).readAllBytes(), StandardCharsets.UTF_8));
                    }
                    table = metadata.storesUpperCaseIdentifiers() ? "account_avatar".toUpperCase(Locale.ROOT) : "account_avatar";
                }
            }
        }
        try (var statement = db.createStatement();
                var ignored = statement.executeQuery("SELECT user_id,user_jpeg,escort_jpeg FROM account_avatar WHERE 1=0")) {
            // Check that the DML-only application identity can read the installed table.
        }
        try (var keys = metadata.getPrimaryKeys(mysql ? schema : null, mysql ? null : schema, table)) {
            if (!keys.next() || !"user_id".equalsIgnoreCase(keys.getString("COLUMN_NAME")) || keys.next()) {
                throw new SQLException("Invalid account_avatar primary key");
            }
        }
    }
}
