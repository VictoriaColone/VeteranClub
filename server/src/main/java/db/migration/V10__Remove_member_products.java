package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.regex.Pattern;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Restricts the catalog to club products while retaining order snapshots. */
public class V10__Remove_member_products extends BaseJavaMigration {
    private static final String CONSTRAINT = "ck_product_official_only";
    // MySQL can add a character-set introducer and escape the quotes in CHECK_CLAUSE.
    private static final Pattern OFFICIAL_CHECK = Pattern.compile(
            "\\s*\\(*\\s*(?i:seller_type|`seller_type`|\"seller_type\")\\s*=\\s*"
            + "(?:_[a-zA-Z0-9_]+\\s*)?(?:'club'|\\\\'club\\\\')\\s*\\)*\\s*");

    @Override public Integer getChecksum() { return 1; }

    @Override public void migrate(Context context) throws SQLException {
        Connection db = context.getConnection();
        boolean mysql = db.getMetaData().getDatabaseProductName().equals("MySQL");
        String schema = mysql ? db.getCatalog() : db.getSchema();
        boolean alreadyRestricted = hasOfficialConstraint(db, schema);
        try (var sql = db.createStatement()) {
            // club_order.product_id and product_title are independent historical snapshots.
            sql.executeUpdate("DELETE FROM product WHERE seller_type = 'member'");
            if (!hasOfficialDefault(db, schema)) {
                sql.execute("ALTER TABLE product ALTER COLUMN seller_type SET DEFAULT 'club'");
            }
            if (!alreadyRestricted) {
                sql.execute("ALTER TABLE product ADD CONSTRAINT " + CONSTRAINT + " CHECK (seller_type = 'club')");
            }
        }
    }

    private static boolean hasOfficialDefault(Connection db, String schema) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT column_default FROM information_schema.columns
                WHERE table_schema = ? AND LOWER(table_name) = 'product' AND LOWER(column_name) = 'seller_type'
                """)) {
            query.setString(1, schema);
            try (var row = query.executeQuery()) {
                if (!row.next()) throw new SQLException("Required column product.seller_type is missing");
                String value = row.getString(1);
                return "club".equals(value) || "'club'".equals(value);
            }
        }
    }

    private static boolean hasOfficialConstraint(Connection db, String schema) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT constraints.enforced, checks.check_clause
                FROM information_schema.table_constraints constraints
                LEFT JOIN information_schema.check_constraints checks
                    ON checks.constraint_catalog = constraints.constraint_catalog
                    AND checks.constraint_schema = constraints.constraint_schema
                    AND checks.constraint_name = constraints.constraint_name
                WHERE constraints.table_schema = ? AND LOWER(constraints.table_name) = 'product'
                    AND LOWER(constraints.constraint_name) = ?
                """)) {
            query.setString(1, schema);
            query.setString(2, CONSTRAINT);
            try (var row = query.executeQuery()) {
                if (!row.next()) return false;
                String clause = row.getString(2);
                if (!"YES".equals(row.getString(1)) || clause == null || !OFFICIAL_CHECK.matcher(clause).matches()) {
                    throw new SQLException("Expected enforced club-only constraint " + CONSTRAINT + " on product");
                }
                return true;
            }
        }
    }
}
