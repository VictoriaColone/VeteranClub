package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Extends staff_account.ck_staff_role to support the read-only 'viewer' role.
 */
public class V26__Staff_viewer_role extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 1; }

    @Override
    public void migrate(Context context) throws Exception {
        Connection db = context.getConnection();
        boolean mysql = "MySQL".equals(db.getMetaData().getDatabaseProductName());
        try (var sql = db.createStatement()) {
            if (hasConstraint(db, mysql)) {
                sql.execute(mysql
                    ? "ALTER TABLE staff_account DROP CHECK ck_staff_role"
                    : "ALTER TABLE staff_account DROP CONSTRAINT ck_staff_role");
            }
            sql.execute("ALTER TABLE staff_account ADD CONSTRAINT ck_staff_role CHECK (role IN ('admin','customer_service','finance','viewer'))");
        }
    }

    private static boolean hasConstraint(Connection db, boolean mysql) throws SQLException {
        String schema = mysql ? db.getCatalog() : db.getSchema();
        try (var query = db.prepareStatement("""
                SELECT COUNT(*) FROM information_schema.table_constraints
                WHERE table_schema = ? AND LOWER(table_name) = 'staff_account'
                  AND LOWER(constraint_name) = 'ck_staff_role'
                """)) {
            query.setString(1, schema);
            try (var rows = query.executeQuery()) {
                return rows.next() && rows.getInt(1) > 0;
            }
        }
    }
}
