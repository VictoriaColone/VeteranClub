package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Objects;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** WeChat nickname and avatar captured when a mini-program user binds the current WeChat account. */
public class V22__Wechat_profile extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        boolean mysql = "MySQL".equals(db.getMetaData().getDatabaseProductName());
        int installed = 0;
        try (var query = db.prepareStatement("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=? "
                + "AND LOWER(table_name)='login_identity' AND LOWER(column_name) IN ('wechat_nickname_cipher','wechat_avatar_jpeg')")) {
            query.setString(1, mysql ? db.getCatalog() : db.getSchema());
            try (var result = query.executeQuery()) {
                if (result.next()) installed = result.getInt(1);
            }
        }
        // A DBA may pre-create both columns with the same SQL; the application then only verifies them.
        if (installed == 1) throw new SQLException("V22 found a partially installed WeChat profile schema");
        if (installed == 0) {
            try (var sql = getClass().getResourceAsStream("/db/schema/wechat-profile-v22.sql");
                    var statement = db.createStatement()) {
                for (String ddl : new String(Objects.requireNonNull(sql).readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!ddl.isBlank()) statement.execute(ddl);
                }
            }
        }
        try (var statement = db.createStatement();
                var result = statement.executeQuery("SELECT wechat_nickname_cipher,wechat_avatar_jpeg FROM login_identity WHERE 1=0")) {
            var column = result.getMetaData();
            if (column.getColumnType(1) != Types.VARCHAR || column.getPrecision(1) != 512
                    || column.isNullable(1) != ResultSetMetaData.columnNullable) {
                throw new SQLException("Invalid login_identity.wechat_nickname_cipher");
            }
            int avatar = column.getColumnType(2);
            if ((avatar != Types.BLOB && avatar != Types.LONGVARBINARY && avatar != Types.VARBINARY)
                    || column.isNullable(2) != ResultSetMetaData.columnNullable) {
                throw new SQLException("Invalid login_identity.wechat_avatar_jpeg");
            }
        }
    }
}
