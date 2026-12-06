package cn.normanclub.payment;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WechatDirectWalletHoldMigrationTest {
    private static final long FINISHED_AT = 1_790_000_000_000L;
    private static final long OLD_RELEASE_AT = FINISHED_AT + 86_400_000L;

    @Test void shortensOnlyVerifiedDirectIncomeDeadlinesAndPreservesExistingFunds() throws SQLException {
        String url = "jdbc:h2:mem:direct_hold_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var source = new SingleConnectionDataSource(connection, true);
            assertEquals(18, migrate(source, "18"));
            var db = new JdbcTemplate(source);
            db.update("INSERT INTO club_user(id,name,created_at) VALUES('buyer','测试用户',1)");

            insertIncome(db, "jsapi", "wechat", "real");
            insertIncome(db, "h5", "wechat_h5", "real");
            insertIncome(db, "native", "wechat_native", "real");
            insertIncome(db, "virtual", "wechat_virtual", "real");
            insertIncome(db, "simulated", "wechat", "simulation");
            insertIncome(db, "unfinished", "wechat", "real");
            insertIncome(db, "unverified", "wechat_h5", "real");
            insertIncome(db, "unmatched", "wechat", "real");
            insertIncome(db, "already-released", "wechat", "real");
            db.update("UPDATE club_order SET status='confirming',finished_at=NULL WHERE id='unfinished'");
            db.update("UPDATE payment_notification SET event_key='test.unknown:unverified' WHERE payment_id='p-unverified'");
            db.update("UPDATE payment_attempt SET amount=200 WHERE id='p-unmatched'");
            db.update("UPDATE wallet_income SET release_at=? WHERE income_id='already-released'", FINISHED_AT - 1);
            db.update("UPDATE wallet_income SET frozen=100,paid=200,blocked=TRUE WHERE income_id='h5'");
            db.update("""
                INSERT INTO withdrawal_request(id,user_id,player_id,player_name,request_key,amount,status,
                    holder_cipher,number_cipher,bank_name,last_four,created_at,updated_at)
                VALUES('withdrawal','buyer','member','成员','withdrawal',100,'approved','holder','number','银行','0000',5,6)
                """);
            db.update("INSERT INTO withdrawal_allocation(withdrawal_id,income_id,amount) VALUES('withdrawal','h5',100)");
            var funds = db.queryForList("SELECT income_id,fund_mode,amount,blocked,frozen,paid FROM wallet_income ORDER BY income_id");
            var allocations = db.queryForList("SELECT * FROM withdrawal_allocation");
            var requests = db.queryForList("SELECT * FROM withdrawal_request");

            assertEquals(1, migrate(source, "19"));
            assertEquals(0, migrate(source, "19"));
            for (String id : new String[]{"jsapi", "h5", "native"}) assertEquals(FINISHED_AT, releaseAt(db, id), id);
            for (String id : new String[]{"virtual", "simulated", "unfinished", "unverified", "unmatched"})
                assertEquals(OLD_RELEASE_AT, releaseAt(db, id), id);
            assertEquals(FINISHED_AT - 1, releaseAt(db, "already-released"));
            assertEquals(funds, db.queryForList("SELECT income_id,fund_mode,amount,blocked,frozen,paid FROM wallet_income ORDER BY income_id"));
            assertEquals(allocations, db.queryForList("SELECT * FROM withdrawal_allocation"));
            assertEquals(requests, db.queryForList("SELECT * FROM withdrawal_request"));
        }
    }

    private static int migrate(DataSource source, String target) {
        return Flyway.configure().dataSource(source).target(target).load().migrate().migrationsExecuted;
    }

    private static long releaseAt(JdbcTemplate db, String id) {
        return db.queryForObject("SELECT release_at FROM wallet_income WHERE income_id=?", Long.class, id);
    }

    private static void insertIncome(JdbcTemplate db, String id, String channel, String fundMode) {
        db.update("""
            INSERT INTO club_order(id,boss_id,boss_name,game_id,game_name,region,service_type,task,unit_price,
                quantity,amount,commission_bps,earnings,status,note,created_at,expires_at,paid_at,finished_at,payment_id)
            VALUES(?,'buyer','测试用户','delta','三角洲','国服','escort','测试任务',1500,1,1500,2000,1200,'completed','',1,3,2,?,?)
            """, id, FINISHED_AT, "p-" + id);
        db.update("""
            INSERT INTO payment_attempt(id,order_id,user_id,channel,request_key,amount,currency,status,
                transaction_id,merchant_id,created_at,updated_at)
            VALUES(?,?,'buyer',?,?,1500,'CNY','paid',?,'test-merchant',1,2)
            """, "p-" + id, id, channel, id, "tx-" + id);
        db.update("INSERT INTO payment_notification(event_key,payment_id,received_at) VALUES(?,?,2)", channel + ":fixture-" + id, "p-" + id);
        db.update("""
            INSERT INTO income_entry(id,order_id,player_id,player_name,amount,status,created_at)
            VALUES(?,?,'member','成员',1200,'credited',?)
            """, id, id, FINISHED_AT);
        db.update("""
            INSERT INTO wallet_income(income_id,order_id,player_id,fund_mode,amount,release_at) VALUES(?,?,'member',?,1200,?)
            """, id, id, fundMode, OLD_RELEASE_AT);
    }
}
