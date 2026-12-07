package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Objects;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** User-level default contact WeChat ID edited in profile and prefilled when placing orders. */
public class V23__Default_contact_wechat extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        boolean mysql = "MySQL".equals(db.getMetaData().getDatabaseProductName());
        boolean installed;
        try (var query = db.prepareStatement("SELECT column_default FROM information_schema.columns WHERE table_schema=? "
                + "AND LOWER(table_name)='club_user' AND LOWER(column_name)='default_wechat_cipher'")) {
            query.setString(1, mysql ? db.getCatalog() : db.getSchema());
            try (var result = query.executeQuery()) {
                installed = result.next();
                if (installed) {
                    String defaultValue = result.getString(1);
                    if (defaultValue != null && !"NULL".equalsIgnoreCase(defaultValue)) {
                        throw new SQLException("Invalid default WeChat contact default");
                    }
                }
            }
        }
        // A DBA may pre-create the column from the same SQL; the application then verifies and backfills.
        if (!installed) {
            try (var sql = getClass().getResourceAsStream("/db/schema/default-contact-wechat-v23.sql");
                    var statement = db.createStatement()) {
                statement.execute(new String(Objects.requireNonNull(sql).readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        try (var statement = db.createStatement();
                var result = statement.executeQuery("SELECT default_wechat_cipher FROM club_user WHERE 1=0")) {
            var column = result.getMetaData();
            if (column.getColumnType(1) != Types.VARCHAR || column.getPrecision(1) != 512
                    || column.isNullable(1) != ResultSetMetaData.columnNullable) {
                throw new SQLException("Invalid club_user.default_wechat_cipher");
            }
        }
        // Copy any V16 mini-program contact WeChat ciphertexts into the account-level default column.
        if (!db.isReadOnly()) {
            try (var statement = db.createStatement()) {
                statement.executeUpdate("""
                    UPDATE club_user u
                    SET default_wechat_cipher = (
                        SELECT i.contact_wechat_cipher FROM login_identity i
                        WHERE i.user_id = u.id AND i.provider = 'wechat-mini' AND i.contact_wechat_cipher IS NOT NULL
                        ORDER BY i.created_at DESC, i.id DESC LIMIT 1
                    )
                    WHERE u.default_wechat_cipher IS NULL AND u.closed_at IS NULL
                      AND EXISTS (
                          SELECT 1 FROM login_identity i
                          WHERE i.user_id = u.id AND i.provider = 'wechat-mini' AND i.contact_wechat_cipher IS NOT NULL
                      )
                    """);
            }
        }
    }
}
