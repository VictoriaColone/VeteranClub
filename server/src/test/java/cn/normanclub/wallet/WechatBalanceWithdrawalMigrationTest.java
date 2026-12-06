package cn.normanclub.wallet;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.junit.jupiter.api.Assertions.*;

class WechatBalanceWithdrawalMigrationTest {
    private static final String DDL = "/db/schema/wechat-balance-withdrawals-v20.sql";

    @Test void registersDbaSchemaAndPreservesInFlightBankSnapshots() throws Exception {
        try (var db = DriverManager.getConnection(database(), "sa", ""); var sql = db.createStatement()) {
            var source = new SingleConnectionDataSource(db,true);
            Flyway.configure().dataSource(source).target("19").load().migrate();
            sql.execute("""
                INSERT INTO withdrawal_request(id,user_id,player_id,player_name,request_key,amount,status,
                   holder_cipher,number_cipher,bank_name,last_four,created_at,updated_at)
                VALUES('fixture','user','player','测试成员','fixture-key',100,'processing','holder','card','银行','1234',1,2)
                """);
            sql.execute("INSERT INTO withdrawal_allocation(withdrawal_id,income_id,amount) VALUES('fixture','income',100)");
            try (var ddl = getClass().getResourceAsStream(DDL)) {
                assertNotNull(ddl);
                for (String statement : new String(ddl.readAllBytes(),StandardCharsets.UTF_8).split(";"))
                    if (!statement.isBlank()) sql.execute(statement);
            }
            var v20 = Flyway.configure().dataSource(source).target("20").load();
            assertEquals(1,v20.migrate().migrationsExecuted);
            assertEquals(0,v20.migrate().migrationsExecuted);
            try (var rows=sql.executeQuery("""
                SELECT w.holder_cipher,w.number_cipher,w.status,w.last_four,a.settled_amount
                FROM withdrawal_request w JOIN withdrawal_allocation a ON a.withdrawal_id=w.id
                """)) {
                assertTrue(rows.next());
                assertEquals("holder",rows.getString(1));
                assertEquals("card",rows.getString(2));
                assertEquals("processing",rows.getString(3));
                assertEquals("1234",rows.getString(4));
                assertEquals(0,rows.getLong(5));
                assertFalse(rows.next());
            }
        }
    }

    @Test void refusesPartiallyPreCreatedSchema() throws Exception {
        try (var db = DriverManager.getConnection(database(), "sa", ""); var sql = db.createStatement()) {
            var source = new SingleConnectionDataSource(db,true);
            Flyway.configure().dataSource(source).target("19").load().migrate();
            sql.execute("ALTER TABLE withdrawal_allocation ADD COLUMN settled_amount BIGINT NOT NULL DEFAULT 0");
            assertThrows(FlywayException.class, () -> Flyway.configure().dataSource(source).target("20").load().migrate());
        }
    }

    private static String database() {
        return "jdbc:h2:mem:wechat_balance_migration_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
    }
}
