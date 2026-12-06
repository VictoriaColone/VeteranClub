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

class WechatVirtualWalletHoldMigrationTest {
    private static final long FINISHED_AT = 1_790_000_000_000L;
    private static final long OLD_RELEASE_AT = FINISHED_AT + 86_400_000L;
    private static final long NEW_RELEASE_AT = FINISHED_AT + 259_200_000L;

    @Test void resetsOnlyCanonicalVirtualIncomeFromTheOriginalConfirmationTime() throws SQLException {
        String url = "jdbc:h2:mem:virtual_hold_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var source = new SingleConnectionDataSource(connection, true);
            assertEquals(17, migrate(source, "17"));
            var db = new JdbcTemplate(source);
            db.update("INSERT INTO club_user(id,name,created_at) VALUES('buyer','测试用户',1)");
            insertIncome(db, "pending-virtual", "wechat_virtual", "virtual_pending", "completed", FINISHED_AT);
            insertIncome(db, "verified-virtual", "wechat_virtual", "real", "completed", FINISHED_AT);
            insertIncome(db, "direct-wechat", "wechat_h5", "real", "completed", FINISHED_AT);
            insertIncome(db, "simulation", "wechat_virtual", "simulation", "completed", FINISHED_AT);
            insertIncome(db, "unconfirmed", "wechat_virtual", "virtual_pending", "confirming", FINISHED_AT);
            insertIncome(db, "no-confirmed-timestamp", "wechat_virtual", "virtual_pending", "completed", null);
            insertIncome(db, "legacy-payment", "wechat_virtual", "virtual_pending", "completed", FINISHED_AT);
            db.update("UPDATE payment_attempt SET transaction_id='legacy' WHERE id='p-legacy-payment'");
            insertIncome(db, "missing-context", "wechat_virtual", "virtual_pending", "completed", FINISHED_AT);
            db.update("DELETE FROM wechat_virtual_payment_context WHERE payment_id='p-missing-context'");
            insertIncome(db, "unverified-real", "wechat_virtual", "real", "completed", FINISHED_AT);

            db.update("""
                INSERT INTO wechat_virtual_settlement_receipt(id,source_id,reference,app_id,offer_id,payer_scope,
                    amount,allocated,paid_at,settled_at,recorded_by,recorded_at)
                VALUES('receipt','source','wx-ref','app','offer','payer',1500,1200,2,3,'SYSTEM',4)
                """);
            db.update("""
                INSERT INTO wechat_virtual_settlement_allocation(order_id,receipt_id,amount,released_by,released_at)
                VALUES('verified-virtual','receipt',1200,'SYSTEM',4)
                """);
            db.update("UPDATE wallet_income SET frozen=100,paid=200,blocked=TRUE WHERE income_id='verified-virtual'");
            db.update("""
                INSERT INTO withdrawal_request(id,user_id,player_id,player_name,request_key,amount,status,
                    holder_cipher,number_cipher,bank_name,last_four,created_at,updated_at)
                VALUES('withdrawal','buyer','member','成员','withdrawal',100,'approved','holder','number','银行','0000',5,6)
                """);
            db.update("INSERT INTO withdrawal_allocation(withdrawal_id,income_id,amount) VALUES('withdrawal','verified-virtual',100)");

            assertEquals(1, migrate(source, "18"));
            assertEquals(0, migrate(source, "18"));
            assertEquals(NEW_RELEASE_AT, releaseAt(db, "pending-virtual"));
            assertEquals(NEW_RELEASE_AT, releaseAt(db, "verified-virtual"));
            for (String id : new String[]{"direct-wechat", "simulation", "unconfirmed", "no-confirmed-timestamp",
                    "legacy-payment", "missing-context", "unverified-real"}) {
                assertEquals(OLD_RELEASE_AT, releaseAt(db, id), id);
            }

            assertEquals(1, db.queryForObject("""
                SELECT COUNT(*) FROM wallet_income
                WHERE income_id='pending-virtual' AND fund_mode='virtual_pending' AND amount=1200 AND frozen=0 AND paid=0
                """, Integer.class));
            assertEquals(1, db.queryForObject("""
                SELECT COUNT(*) FROM wallet_income WHERE income_id='verified-virtual'
                AND fund_mode='real' AND amount=1200 AND frozen=100 AND paid=200 AND blocked=TRUE
                """, Integer.class));
            assertEquals(1, db.queryForObject("""
                SELECT COUNT(*) FROM withdrawal_request r JOIN withdrawal_allocation a ON a.withdrawal_id=r.id
                WHERE r.id='withdrawal' AND r.status='approved' AND a.income_id='verified-virtual' AND a.amount=100
                """, Integer.class));
        }
    }

    private static int migrate(DataSource source, String target) {
        return Flyway.configure().dataSource(source).target(target).load().migrate().migrationsExecuted;
    }

    private static long releaseAt(JdbcTemplate db, String id) {
        return db.queryForObject("SELECT release_at FROM wallet_income WHERE income_id=?", Long.class, id);
    }

    private static void insertIncome(JdbcTemplate db, String id, String channel, String fundMode, String status, Long finishedAt) {
        db.update("""
            INSERT INTO club_order(id,boss_id,boss_name,game_id,game_name,region,service_type,task,unit_price,
                quantity,amount,commission_bps,earnings,status,note,created_at,expires_at,paid_at,finished_at,payment_id)
            VALUES(?,'buyer','测试用户','delta','三角洲','国服','escort','测试任务',1500,1,1500,2000,1200,?,'',1,3,2,?,?)
            """, id, status, finishedAt, "p-"+id);
        db.update("""
            INSERT INTO payment_attempt(id,order_id,user_id,channel,request_key,amount,currency,status,
                transaction_id,merchant_id,created_at,updated_at)
            VALUES(?,?,'buyer',?,?,1500,'CNY','paid',?,'offer',1,2)
            """, "p-"+id, id, channel, id, "xpay:p-"+id);
        if ("wechat_virtual".equals(channel)) {
            db.update("""
                INSERT INTO wechat_virtual_payment_context(payment_id,app_id,offer_id,openid_cipher)
                VALUES(?,'app','offer','openid')
                """, "p-"+id);
        }
        db.update("""
            INSERT INTO wallet_income(income_id,order_id,player_id,fund_mode,amount,release_at)
            VALUES(?,?,'member',?,1200,?)
            """, id, id, fundMode, OLD_RELEASE_AT);
    }
}
