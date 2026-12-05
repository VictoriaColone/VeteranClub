package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Objects;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V13__Wechat_virtual_payments extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        var metadata = db.getMetaData();
        boolean mysql = "MySQL".equals(metadata.getDatabaseProductName());
        String schema = mysql ? db.getCatalog() : db.getSchema();
        if (!exists(db, schema, "wechat_virtual_payment_context") && !exists(db, schema, "wechat_virtual_recharge")) {
            try (var ddl = getClass().getResourceAsStream("/db/schema/wechat-virtual-payments-v13.sql");
                 var statement = db.createStatement()) {
                var statements = new String(Objects.requireNonNull(ddl).readAllBytes(), StandardCharsets.UTF_8).split(";");
                for (String sql : statements) if (!sql.isBlank()) statement.execute(sql);
            }
        }
        try (var statement = db.createStatement(); var ignored = statement.executeQuery("SELECT "
                + "p.payment_id,p.app_id,p.offer_id,p.openid_cipher,p.debit_ip_cipher,p.debit_lease_until,"
                + "p.refund_request_id,p.refund_ip_cipher,p.refund_lease_until,r.amount,r.target_coins,r.channel_order_id,r.cash_refund_id,r.status,r.created_at "
                + "FROM wechat_virtual_payment_context p JOIN wechat_virtual_recharge r ON p.payment_id=r.payment_id WHERE 1=0")) {
            // Cloud production may pre-provision this table before the DML-only application runs Flyway.
        }
        validateKey(metadata, mysql, schema, "wechat_virtual_payment_context", "payment_id");
        validateKey(metadata, mysql, schema, "wechat_virtual_recharge", "id");
    }

    private boolean exists(java.sql.Connection db, String schema, String table) throws SQLException {
        try (var lookup = db.prepareStatement("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema=? AND LOWER(table_name)=?")) {
            lookup.setString(1, schema);
            lookup.setString(2, table);
            try (var rows = lookup.executeQuery()) { return rows.next(); }
        }
    }

    private void validateKey(java.sql.DatabaseMetaData metadata, boolean mysql, String schema, String table, String column)
            throws SQLException {
        String name = metadata.storesUpperCaseIdentifiers() ? table.toUpperCase(Locale.ROOT) : table;
        try (var keys = metadata.getPrimaryKeys(mysql ? schema : null, mysql ? null : schema, name)) {
            if (!keys.next() || !column.equalsIgnoreCase(keys.getString("COLUMN_NAME")) || keys.next()) {
                throw new SQLException("Invalid " + table + " primary key");
            }
        }
    }
}
