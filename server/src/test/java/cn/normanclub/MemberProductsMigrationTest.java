package cn.normanclub;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class MemberProductsMigrationTest {
    @Test void removesActiveAndInactiveMemberProductsAndPreservesOrderAndWalletHistory() throws Exception {
        try (var db = DriverManager.getConnection(testUrl(), "sa", ""); var sql = db.createStatement()) {
            var source = new SingleConnectionDataSource(db, true);
            Flyway.configure().dataSource(source).target("9").load().migrate();
            sql.execute("INSERT INTO club_user(id, name, created_at) VALUES ('seller', 'Seller', 1), ('buyer', 'Buyer', 1)");
            sql.execute("""
                    INSERT INTO service_profile(id, user_id, name, subtitle, game_ids, tags, color, avatar, bio, created_at)
                    VALUES ('player', 'seller', 'Player', '', '[]', '[]', '#fff', 'P', '', 1)
                    """);
            sql.execute("""
                    INSERT INTO product(id, user_id, player_id, seller_type, seller_name, game_id, service_type,
                                        title, description, price, task, active, created_at)
                    VALUES ('private-active', 'seller', 'player', 'member', 'Seller', 'delta', 'escort',
                            'Historical private product', '', 40000, 'Escort', TRUE, 1),
                           ('private-inactive', 'seller', 'player', 'member', 'Seller', 'delta', 'hourly',
                            'Inactive private product', '', 5000, '', FALSE, 1),
                           ('club-inactive', NULL, NULL, 'club', 'Club', 'delta', 'hourly',
                            'Inactive official product', '', 6000, '', FALSE, 1)
                    """);
            sql.execute("""
                    INSERT INTO club_order(id, product_id, product_title, boss_id, boss_name, game_id, game_name,
                                           region, service_type, task, preferred_player_id, preferred_player_name,
                                           player_id, player_name, unit_price, quantity, amount, commission_bps, earnings,
                                           status, note, created_at, expires_at, paid_at, payment_id)
                    VALUES ('old-order', 'private-active', 'Historical private product', 'buyer', 'Buyer', 'delta', 'Delta',
                            'CN', 'escort', 'Escort', 'player', 'Player', 'player', 'Player', 40000, 1, 40000, 2000, 32000,
                            'completed', '', 1, 2, 2, 'old-payment')
                    """);
            sql.execute("INSERT INTO order_member(order_id, player_id, name, position) VALUES ('old-order', 'player', 'Player', 1)");
            sql.execute("""
                    INSERT INTO payment_attempt(id, order_id, user_id, channel, request_key, amount,
                                                currency, status, created_at, updated_at)
                    VALUES ('old-payment', 'old-order', 'buyer', 'wechat', 'old-pay-key', 40000, 'CNY', 'success', 1, 2)
                    """);
            sql.execute("""
                    INSERT INTO income_entry(id, order_id, player_id, player_name, amount, status, created_at)
                    VALUES ('old-income', 'old-order', 'player', 'Player', 32000, 'pending', 3)
                    """);
            sql.execute("""
                    INSERT INTO wallet_income(income_id, order_id, player_id, fund_mode, amount, frozen, paid, release_at)
                    VALUES ('old-income', 'old-order', 'player', 'real', 32000, 16000, 3000, 3)
                    """);
            sql.execute("""
                    INSERT INTO withdrawal_request(id, user_id, player_id, player_name, request_key, amount, status,
                                                   holder_cipher, number_cipher, bank_name, last_four, created_at, updated_at)
                    VALUES ('old-withdrawal', 'seller', 'player', 'Player', 'old-withdraw-key', 16000, 'pending',
                            'test-holder-cipher', 'test-number-cipher', 'Test bank', '0000', 4, 4)
                    """);
            sql.execute("""
                    INSERT INTO withdrawal_allocation(withdrawal_id, income_id, amount)
                    VALUES ('old-withdrawal', 'old-income', 16000)
                    """);

            var migration = Flyway.configure().dataSource(source).target("10").load();
            assertEquals(1, migration.migrate().migrationsExecuted);
            assertEquals(0, migration.migrate().migrationsExecuted);
            assertScalar(sql, "SELECT COUNT(*) FROM product WHERE seller_type = 'member'", "0");
            assertScalar(sql, "SELECT COUNT(*) FROM product WHERE seller_type = 'club'", "7");
            assertScalar(sql, "SELECT price FROM product WHERE id = 'club-inactive' AND active = FALSE", "6000");

            try (var row = sql.executeQuery("""
                    SELECT o.product_id, o.product_title, o.status, o.preferred_player_id, o.amount, o.earnings,
                           m.player_id, p.amount AS paid_order_amount, w.amount AS wallet_amount, w.frozen, w.paid,
                           r.status AS withdrawal_status, a.amount AS allocated_amount
                    FROM club_order o
                    JOIN order_member m ON m.order_id = o.id
                    JOIN payment_attempt p ON p.id = o.payment_id AND p.order_id = o.id
                    JOIN income_entry i ON i.order_id = o.id AND i.player_id = m.player_id
                    JOIN wallet_income w ON w.income_id = i.id AND w.order_id = o.id
                    JOIN withdrawal_allocation a ON a.income_id = w.income_id
                    JOIN withdrawal_request r ON r.id = a.withdrawal_id
                    WHERE o.id = 'old-order'
                    """)) {
                assertTrue(row.next());
                assertEquals("private-active", row.getString("product_id"));
                assertEquals("Historical private product", row.getString("product_title"));
                assertEquals("completed", row.getString("status"));
                assertEquals("player", row.getString("preferred_player_id"));
                assertEquals(40000, row.getInt("amount"));
                assertEquals(32000, row.getInt("earnings"));
                assertEquals("player", row.getString("player_id"));
                assertEquals(40000, row.getInt("paid_order_amount"));
                assertEquals(32000, row.getLong("wallet_amount"));
                assertEquals(16000, row.getLong("frozen"));
                assertEquals(3000, row.getLong("paid"));
                assertEquals("pending", row.getString("withdrawal_status"));
                assertEquals(16000, row.getLong("allocated_amount"));
                assertFalse(row.next());
            }
            assertThrows(SQLException.class, () -> sql.execute("DELETE FROM club_order WHERE id = 'old-order'"));

            var rejected = assertThrows(SQLException.class, () -> sql.execute("""
                    INSERT INTO product(id, user_id, player_id, seller_type, seller_name, game_id, service_type,
                                        title, description, price, task, active, created_at)
                    VALUES ('new-private', 'seller', 'player', 'member', 'Seller', 'delta', 'hourly',
                            'Rejected product', '', 5000, '', TRUE, 5)
                    """));
            assertTrue(rejected.getMessage().contains("ck_product_official_only"));
            sql.execute("""
                    INSERT INTO product(id, seller_name, game_id, service_type, title, description, price, task, active, created_at)
                    VALUES ('new-official', 'Club', 'delta', 'hourly', 'New official product', '', 5000, '', TRUE, 5)
                    """);
            assertScalar(sql, "SELECT seller_type FROM product WHERE id = 'new-official'", "club");
        }
    }

    @Test void recognizesAnAdministratorPreparedSchema() throws Exception {
        try (var db = DriverManager.getConnection(testUrl(), "sa", ""); var sql = db.createStatement()) {
            var source = new SingleConnectionDataSource(db, true);
            Flyway.configure().dataSource(source).target("9").load().migrate();
            String script = Files.readString(Path.of("../deploy/rds/remove-member-products-v10.sql")).replaceAll("(?m)^--.*$", "");
            for (String statement : script.split(";")) {
                if (!statement.isBlank()) sql.execute(statement);
            }

            var migration = Flyway.configure().dataSource(source).target("10").load();
            assertEquals(1, migration.migrate().migrationsExecuted);
            assertEquals(0, migration.migrate().migrationsExecuted);
        }
    }

    @Test void rejectsAnAdministratorPreparedConstraintThatAllowsMemberProducts() throws Exception {
        try (var db = DriverManager.getConnection(testUrl(), "sa", ""); var sql = db.createStatement()) {
            var source = new SingleConnectionDataSource(db, true);
            Flyway.configure().dataSource(source).target("9").load().migrate();
            sql.execute("ALTER TABLE product ADD CONSTRAINT ck_product_official_only CHECK (seller_type IN ('club', 'member'))");

            var migration = Flyway.configure().dataSource(source).target("10").load();
            var error = assertThrows(FlywayException.class, migration::migrate);
            assertTrue(error.getMessage().contains("Expected enforced club-only constraint"));
        }
    }

    private static String testUrl() {
        return "jdbc:h2:mem:product_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
    }

    private static void assertScalar(Statement sql, String query, String expected) throws SQLException {
        try (var row = sql.executeQuery(query)) {
            assertTrue(row.next());
            assertEquals(expected, row.getString(1));
            assertFalse(row.next());
        }
    }
}
