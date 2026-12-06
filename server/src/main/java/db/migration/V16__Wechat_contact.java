package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Objects;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V16__Wechat_contact extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        boolean mysql = "MySQL".equals(db.getMetaData().getDatabaseProductName());
        boolean installed;
        try (var query = db.prepareStatement("SELECT column_default FROM information_schema.columns WHERE table_schema=? "
                + "AND LOWER(table_name)='login_identity' AND LOWER(column_name)='contact_wechat_cipher'")) {
            query.setString(1, mysql ? db.getCatalog() : db.getSchema());
            try (var result = query.executeQuery()) {
                installed = result.next();
                if (installed) {
                    String defaultValue = result.getString(1);
                    if (defaultValue != null && !"NULL".equalsIgnoreCase(defaultValue)) {
                        throw new SQLException("Invalid WeChat contact default");
                    }
                }
            }
        }
        if (!installed) {
            try (var sql = getClass().getResourceAsStream("/db/schema/wechat-contact-v16.sql");
                    var statement = db.createStatement()) {
                statement.execute(new String(Objects.requireNonNull(sql).readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        try (var statement = db.createStatement();
                var result = statement.executeQuery("SELECT contact_wechat_cipher FROM login_identity WHERE 1=0")) {
            var column = result.getMetaData();
            if (column.getColumnType(1) != Types.VARCHAR || column.getPrecision(1) != 512
                    || column.isNullable(1) != ResultSetMetaData.columnNullable) {
                throw new SQLException("Invalid login_identity.contact_wechat_cipher");
            }
        }
    }
}
