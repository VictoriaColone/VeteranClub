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

    @Test void v21RemovesWechatCashOutAndKeepsBankWithdrawals() throws Exception {
        try (var db = DriverManager.getConnection(database(), "sa", ""); var sql = db.createStatement()) {
            var source = new SingleConnectionDataSource(db,true);
            Flyway.configure().dataSource(source).target("20").load().migrate();
            sql.execute("""
                INSERT INTO withdrawal_request(id,user_id,player_id,player_name,request_key,amount,status,
                   holder_cipher,number_cipher,bank_name,last_four,created_at,updated_at)
                VALUES('bank','user','player','测试成员','bank-key',100,'pending','holder','card','银行','1234',1,2)
                """);
            sql.execute("""
                INSERT INTO wallet_wechat_authorization(user_id,app_id,merchant_id,request_no,recipient_scope,
                   legal_name_scope,state,created_at,updated_at)
                VALUES('user','wxapp','mch','req','scope','name','pending',1,1)
                """);
            var v21 = Flyway.configure().dataSource(source).target("21").load();
            assertEquals(1,v21.migrate().migrationsExecuted);
            assertEquals(0,v21.migrate().migrationsExecuted);
            try (var rows=db.getMetaData().getTables(null,null,"wallet_wechat_%",null)) { assertFalse(rows.next()); }
            try (var rows=db.getMetaData().getColumns(null,null,"withdrawal_allocation","settled_amount")) { assertFalse(rows.next()); }
            try (var rows=sql.executeQuery("SELECT holder_cipher,status FROM withdrawal_request WHERE id='bank'")) {
                assertTrue(rows.next());
                assertEquals("holder",rows.getString(1));
                assertEquals("pending",rows.getString(2));
            }
            assertThrows(Exception.class, () -> sql.execute("""
                INSERT INTO withdrawal_request(id,user_id,player_id,player_name,request_key,amount,status,created_at,updated_at)
                VALUES('nobank','user','player','测试成员','nobank-key',100,'pending',1,2)
                """));
        }
    }

    @Test void v21RefusesWhenWechatPayoutExists() throws Exception {
        try (var db = DriverManager.getConnection(database(), "sa", ""); var sql = db.createStatement()) {
            var source = new SingleConnectionDataSource(db,true);
            Flyway.configure().dataSource(source).target("20").load().migrate();
            sql.execute("""
                INSERT INTO withdrawal_request(id,user_id,player_id,player_name,request_key,amount,status,created_at,updated_at)
                VALUES('wx','user','player','测试成员','wx-key',100,'processing',1,2)
                """);
            sql.execute("""
                INSERT INTO wallet_wechat_payout(withdrawal_id,user_id,app_id,merchant_id,recipient_scope,legal_name_scope,
                   legal_name_cipher,authorization_no,provider_authorization_id,state,run_at)
                VALUES('wx','user','wxapp','mch','scope','name','cipher','auth','pauth','queued',1)
                """);
            assertThrows(FlywayException.class, () -> Flyway.configure().dataSource(source).target("21").load().migrate());
            try (var rows=db.getMetaData().getTables(null,null,"wallet_wechat_payout",null)) { assertTrue(rows.next()); }
        }
    }

    private static String database() {
        return "jdbc:h2:mem:wechat_balance_migration_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
    }
}
