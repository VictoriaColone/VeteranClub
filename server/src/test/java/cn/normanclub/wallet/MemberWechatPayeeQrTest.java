package cn.normanclub.wallet;

import cn.normanclub.admin.AdminService;
import cn.normanclub.auth.AuthMapper;
import cn.normanclub.common.ApiException;
import cn.normanclub.security.Actor;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:wechat_payee_qr;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa",
    "spring.datasource.password=",
    "club.development=true",
    "club.cookie-secure=false",
    "club.jobs-enabled=false",
    "club.allowed-origins=http://localhost:5173",
    "club.sms-provider=outbox",
    "club.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "club.hash-key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
    "logging.file.name=target/wechat-payee-qr-test.log"
})
class MemberWechatPayeeQrTest {
    @Autowired AdminService admin;
    @Autowired WalletService wallets;
    @Autowired JdbcTemplate db;
    @Autowired PasswordEncoder passwords;
    @Autowired AuthMapper auth;

    @Test
    void v24AcceptsPrecreatedSchemaAndPreservesExistingBankWithdrawals() throws Exception {
        String url = "jdbc:h2:mem:v24_pre_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
        try (var conn = DriverManager.getConnection(url, "sa", ""); var sql = conn.createStatement()) {
            var source = new SingleConnectionDataSource(conn, true);
            Flyway.configure().dataSource(source).target("23").load().migrate();
            sql.execute("""
                INSERT INTO withdrawal_request(id,user_id,player_id,player_name,request_key,amount,status,holder_cipher,number_cipher,bank_name,last_four,created_at,updated_at)
                VALUES('WD_LEGACY','u1','p1','测试成员','req_legacy_01',5000,'paid','hc','nc','招商银行','8888',100,200)
                """);
            for (String stmt : Files.readString(Path.of("src/main/resources/db/schema/member-wechat-payee-qr-v24.sql")).split(";")) {
                String clean = stmt.replaceAll("(?m)^--.*$", "").strip();
                if (!clean.isEmpty()) sql.execute(clean);
            }
            var flyway = Flyway.configure().dataSource(source).target("24").load();
            assertEquals(1, flyway.migrate().migrationsExecuted);
            assertEquals(0, flyway.migrate().migrationsExecuted);
            try (var rows = sql.executeQuery("SELECT channel, bank_name, last_four FROM withdrawal_request WHERE id='WD_LEGACY'")) {
                assertTrue(rows.next());
                assertEquals("bank", rows.getString(1));
                assertEquals("招商银行", rows.getString(2));
                assertEquals("8888", rows.getString(3));
            }
        }
    }

    @Test
    void v25SimplifiesWithdrawalStatesToThreeStates() throws Exception {
        String url = "jdbc:h2:mem:v25_pre_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
        try (var conn = DriverManager.getConnection(url, "sa", ""); var sql = conn.createStatement()) {
            var source = new SingleConnectionDataSource(conn, true);
            Flyway.configure().dataSource(source).target("24").load().migrate();
            sql.execute("""
                INSERT INTO withdrawal_request(id,user_id,player_id,player_name,request_key,amount,status,created_at,updated_at) VALUES
                ('WD_APP','u1','p1','成员','k1',100,'approved',1,1),
                ('WD_PROC','u1','p1','成员','k2',100,'processing',1,1),
                ('WD_FAIL','u1','p1','成员','k3',100,'failed',1,1),
                ('WD_CAN','u1','p1','成员','k4',100,'cancelled',1,1),
                ('WD_PAID','u1','p1','成员','k5',100,'paid',1,1)
                """);
            var flyway = Flyway.configure().dataSource(source).target("25").load();
            assertEquals(1, flyway.migrate().migrationsExecuted);
            assertEquals(0, flyway.migrate().migrationsExecuted);
            try (var rows = sql.executeQuery("SELECT id, status FROM withdrawal_request")) {
                var statuses = new java.util.HashMap<String, String>();
                while (rows.next()) statuses.put(rows.getString(1), rows.getString(2));
                assertEquals("pending", statuses.get("WD_APP"));
                assertEquals("pending", statuses.get("WD_PROC"));
                assertEquals("rejected", statuses.get("WD_FAIL"));
                assertEquals("rejected", statuses.get("WD_CAN"));
                assertEquals("paid", statuses.get("WD_PAID"));
            }
        }
    }

    @Test
    void adminConfiguresPlayerPayeeQrAndPlayerWithdrawsToWechatWithoutBankCard() throws Exception {
        String staffPass = "AdminPass123";
        String userPass = "PlayerPass123";
        db.update("INSERT INTO staff_account(id,username,name,password_hash,role,disabled,created_at) VALUES('st_qr_admin','qr_admin','管理员',?,'admin',FALSE,1)",
            passwords.encode(staffPass));
        db.update("INSERT INTO staff_account(id,username,name,password_hash,role,disabled,created_at) VALUES('st_qr_fin','qr_fin','财务',?,'finance',FALSE,1)",
            passwords.encode(staffPass));
        Actor adminActor = new Actor("st_qr_admin", "管理员", "admin", null, "tok_adm", "staff", false);
        Actor financeActor = new Actor("st_qr_fin", "财务", "finance", null, "tok_fin", "staff", false);

        // Ordinary user without player qualification cannot have a payee QR configured.
        db.update("INSERT INTO club_user(id,name,password_hash,disabled,created_at) VALUES('u_ord','普通用户',?,FALSE,1)", passwords.encode(userPass));
        db.update("INSERT INTO service_profile(id,user_id,name,subtitle,game_ids,tags,rating,completed,price,commission_bps,color,avatar,available,approved,bio,created_at) VALUES('p_ord','u_ord','普通用户','','[]','[]',5.0,0,10000,2000,'#fff','',FALSE,FALSE,'',1)");
        var ordDetails = admin.userDetails(adminActor, "u_ord");
        assertFalse(ordDetails.isPlayer());
        assertNull(ordDetails.wechatPayeeQr());
        String qr1 = samplePngDataUrl(240, 360, new Color(20, 140, 80));
        assertEquals(409, assertThrows(ApiException.class,
            () -> admin.saveWechatPayeeQr(adminActor, "u_ord", Map.of("qrCode", qr1))).status);

        // Qualified player without any bank card bound.
        db.update("INSERT INTO club_user(id,name,password_hash,disabled,created_at) VALUES('u_pro','打手一号',?,FALSE,1)", passwords.encode(userPass));
        db.update("INSERT INTO service_profile(id,user_id,name,subtitle,game_ids,tags,rating,completed,price,commission_bps,color,avatar,available,approved,bio,created_at) VALUES('p_pro','u_pro','打手一号','三角洲','[\"delta\"]','[]',5.0,10,10000,2000,'#d9fd88','',TRUE,TRUE,'',1)");
        db.update("INSERT INTO service_qualification(player_id,service_type,game_id,granted_at) VALUES('p_pro','escort','delta',1)");
        db.update("INSERT INTO wallet_income(income_id,order_id,player_id,fund_mode,amount,frozen,paid,release_at,blocked) VALUES('INC_QR_1','ORD_QR_1','p_pro','real',8000,0,0,0,FALSE)");

        Actor playerActor = new Actor("u_pro", "打手一号", "user", "p_pro", "tok_pro", "user", false);

        // Before admin configures payee QR: wechatQrConfigured is false and WeChat withdrawal is rejected (409).
        assertEquals(Boolean.FALSE, wallets.summary(playerActor).get("wechatQrConfigured"));
        assertEquals(409, assertThrows(ApiException.class,
            () -> wallets.withdraw(playerActor, Map.of("amount", 5000, "password", userPass, "channel", "wechat_qr"), "req_wx_unconfigured")).status);

        // Admin uploads rectangular (240x360) payee QR; aspect ratio must be preserved (no square cropping!).
        var saved = admin.saveWechatPayeeQr(adminActor, "u_pro", Map.of("qrCode", qr1));
        assertNotNull(saved.wechatPayeeQr());
        assertTrue(saved.wechatPayeeQr().startsWith("data:image/jpeg;base64,"));
        BufferedImage decoded = readDataUrl(saved.wechatPayeeQr());
        assertEquals(240, decoded.getWidth());
        assertEquals(360, decoded.getHeight());

        var proDetails = admin.userDetails(adminActor, "u_pro");
        assertTrue(proDetails.isPlayer());
        assertEquals(saved.wechatPayeeQr(), proDetails.wechatPayeeQr());
        assertEquals(Boolean.TRUE, wallets.summary(playerActor).get("wechatQrConfigured"));

        // Player initiates Withdraw to WeChat without having any bank card!
        var created = wallets.withdraw(playerActor, Map.of("amount", 5000, "password", userPass, "channel", "wechat_qr"), "req_wx_ok_001");
        String withdrawalId = (String) created.get("id");
        assertEquals("wechat_qr", created.get("channel"));
        assertEquals("微信收款码", created.get("bankName"));
        assertEquals("", created.get("lastFour"));
        assertEquals(3000L, wallets.summary(playerActor).get("available"));
        assertEquals(5000L, wallets.summary(playerActor).get("frozen"));

        // Even if admin subsequently replaces or removes the member's QR, the existing withdrawal retains its QR snapshot.
        admin.saveWechatPayeeQr(adminActor, "u_pro", Map.of("qrCode", ""));
        assertEquals(Boolean.FALSE, wallets.summary(playerActor).get("wechatQrConfigured"));

        var payeeInfo = wallets.details(financeActor, withdrawalId, Map.of());
        assertEquals("wechat_qr", payeeInfo.get("channel"));
        assertEquals(saved.wechatPayeeQr(), payeeInfo.get("qrCode"));

        var paid = wallets.action(financeActor, withdrawalId, "paid", Map.of());
        assertEquals("paid", paid.get("status"));
        assertEquals(5000L, wallets.summary(playerActor).get("settled"));
    }

    private static String samplePngDataUrl(int w, int h, Color color) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setColor(color);
        g.fillRect(16, 16, w - 32, h - 32);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", out);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
    }

    private static BufferedImage readDataUrl(String dataUrl) throws Exception {
        String b64 = dataUrl.substring(dataUrl.indexOf(',') + 1);
        return ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(b64)));
    }
}
