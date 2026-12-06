package cn.normanclub.payment;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.junit.jupiter.api.Assertions.*;

class WechatVirtualSettlementMigrationTest {
    private static final String DDL = "/db/schema/wechat-virtual-settlement-v17.sql";

    @Test void blankUpgradeKeepsExistingVirtualIncomeLockedAndEnforcesAllocationConstraints() throws Exception {
        String url=database();
        try(var db=connection(url)){
            var datasource=new SingleConnectionDataSource(db,true);
            Flyway.configure().dataSource(datasource).target("16").load().migrate();
            insertOrders(db);
            sql(db,"""
                INSERT INTO wallet_income(income_id,order_id,player_id,fund_mode,amount,release_at)
                VALUES('old-income','order-1','member-1','virtual_pending',1200,2000000000000)
                """);
            assertEquals(1,Flyway.configure().dataSource(datasource).target("17").load().migrate().migrationsExecuted);
            assertEquals(1,scalar(db,"SELECT COUNT(*) FROM wallet_income WHERE fund_mode='virtual_pending' AND amount=1200 AND release_at=2000000000000"));
            assertEquals(0,scalar(db,"SELECT COUNT(*) FROM wechat_virtual_settlement_receipt"));
            assertEquals(0,scalar(db,"SELECT COUNT(*) FROM wechat_virtual_settlement_allocation"));
            insertReceipt(db);
            assertEquals(0,scalar(db,"SELECT allocated FROM wechat_virtual_settlement_receipt"));
            assertThrows(SQLException.class,()->sql(db,"UPDATE wechat_virtual_settlement_receipt SET allocated=2001"));
            assertThrows(SQLException.class,()->sql(db,"UPDATE wechat_virtual_settlement_receipt SET allocated=-1"));
            assertThrows(SQLException.class,()->sql(db,"UPDATE wechat_virtual_settlement_receipt SET settled_at=4"));
            assertThrows(SQLException.class,()->sql(db,"UPDATE wechat_virtual_settlement_receipt SET paid_at=0"));
            assertThrows(SQLException.class,()->sql(db,"UPDATE wechat_virtual_settlement_receipt SET paid_at=3"));
            assertThrows(SQLException.class,()->sql(db,"""
                INSERT INTO wechat_virtual_settlement_receipt(id,source_id,reference,app_id,offer_id,payer_scope,amount,paid_at,settled_at,recorded_by,recorded_at)
                VALUES('receipt-2','C-002','WX-084','other-app','other-offer','payer-2',1000,1,2,'staff-2',3)
                """));
            assertThrows(SQLException.class,()->sql(db,"""
                INSERT INTO wechat_virtual_settlement_receipt(id,source_id,reference,app_id,offer_id,payer_scope,amount,paid_at,settled_at,recorded_by,recorded_at)
                VALUES('receipt-2','C-001','WX-085','app-1','offer-1','payer-1',1000,1,2,'SYSTEM',3)
                """));
            assertThrows(SQLException.class,()->sql(db,allocation("missing-order","receipt-1",200)));
            assertThrows(SQLException.class,()->sql(db,allocation("order-1","missing-receipt",200)));
            assertThrows(SQLException.class,()->sql(db,allocation("order-1","receipt-1",0)));
            sql(db,allocation("order-1","receipt-1",800));
            assertThrows(SQLException.class,()->sql(db,allocation("order-1","receipt-1",400)));
            sql(db,"""
                INSERT INTO wechat_virtual_settlement_receipt(id,source_id,reference,app_id,offer_id,payer_scope,amount,paid_at,settled_at,recorded_by,recorded_at)
                VALUES('receipt-2','C-002','WX-085','app-1','offer-1','payer-1',1000,1,2,'SYSTEM',3)
                """);
            sql(db,allocation("order-1","receipt-2",400));
            assertEquals(1200,scalar(db,"SELECT SUM(amount) FROM wechat_virtual_settlement_allocation WHERE order_id='order-1'"));
            assertThrows(SQLException.class,()->sql(db,"DELETE FROM wechat_virtual_settlement_receipt WHERE id='receipt-1'"));
            assertThrows(SQLException.class,()->sql(db,"DELETE FROM club_order WHERE id='order-1'"));
        }
    }

    @Test void flywayRegistersExistingDbaSchemaWithoutCreatingOrRewritingRows() throws Exception {
        String url=database();
        flyway(url,"16").migrate();
        try(var db=connection(url)){
            provision(db);
            insertReceipt(db);
            sql(db,"UPDATE wechat_virtual_settlement_receipt SET allocated=600");
        }
        assertEquals(1,flyway(url,"17").migrate().migrationsExecuted);
        assertEquals(0,flyway(url,"17").migrate().migrationsExecuted);
        try(var db=connection(url)){
            assertEquals(600,scalar(db,"SELECT allocated FROM wechat_virtual_settlement_receipt WHERE reference='WX-084'"));
        }
    }

    @Test void rejectsDbaSchemaWithMissingUniqueReference() throws Exception {
        String url=database();
        flyway(url,"16").migrate();
        try(var db=connection(url)){
            provision(db);
            sql(db,"ALTER TABLE wechat_virtual_settlement_receipt DROP CONSTRAINT uq_virtual_settlement_reference");
        }
        assertThrows(FlywayException.class,()->flyway(url,"17").migrate());
    }

    @Test void rejectsDbaSchemaWithWeakenedReceiptCapacity() throws Exception {
        String url=database();
        flyway(url,"16").migrate();
        try(var db=connection(url)){
            provision(db);
            sql(db,"ALTER TABLE wechat_virtual_settlement_receipt DROP CONSTRAINT ck_virtual_settlement_capacity");
            sql(db,"ALTER TABLE wechat_virtual_settlement_receipt ADD CONSTRAINT ck_virtual_settlement_capacity CHECK(amount>0 AND allocated>=0)");
        }
        assertThrows(FlywayException.class,()->flyway(url,"17").migrate());
    }

    private static String database(){
        return "jdbc:h2:mem:virtual_settlement_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    }

    private static Flyway flyway(String url,String target){
        return Flyway.configure().dataSource(url,"sa","").target(target).load();
    }

    private static Connection connection(String url)throws SQLException{
        return DriverManager.getConnection(url,"sa","");
    }

    private static void provision(Connection db)throws Exception{
        try(var stream=WechatVirtualSettlementMigrationTest.class.getResourceAsStream(DDL)){
            assertNotNull(stream);
            for(String statement:new String(stream.readAllBytes(),StandardCharsets.UTF_8).split(";")){
                if(!statement.isBlank())sql(db,statement);
            }
        }
    }

    private static void insertOrders(Connection db)throws SQLException{
        sql(db,"INSERT INTO club_user(id,name,created_at) VALUES('buyer-1','测试用户',1)");
        sql(db,"""
            INSERT INTO club_order(id,boss_id,boss_name,game_id,game_name,region,service_type,task,unit_price,
                quantity,amount,commission_bps,earnings,status,note,created_at,expires_at,paid_at)
            VALUES('order-1','buyer-1','测试用户','delta','三角洲','国服','escort','测试任务',
                1500,1,1500,2000,1200,'completed','',1,3,2)
            """);
    }

    private static void insertReceipt(Connection db)throws SQLException{
        sql(db,"""
            INSERT INTO wechat_virtual_settlement_receipt(id,source_id,reference,app_id,offer_id,payer_scope,amount,paid_at,settled_at,recorded_by,recorded_at)
            VALUES('receipt-1','C-001','WX-084','app-1','offer-1','payer-1',2000,1,2,'SYSTEM',3)
            """);
    }

    private static String allocation(String order,String receipt,long amount){
        return "INSERT INTO wechat_virtual_settlement_allocation(order_id,receipt_id,amount,released_by,released_at) VALUES('"
            +order+"','"+receipt+"',"+amount+",'SYSTEM',3)";
    }

    private static void sql(Connection db,String sql)throws SQLException{
        try(var statement=db.createStatement()){statement.execute(sql);}
    }

    private static long scalar(Connection db,String sql)throws SQLException{
        try(var statement=db.createStatement();var result=statement.executeQuery(sql)){
            assertTrue(result.next());
            return result.getLong(1);
        }
    }
}
