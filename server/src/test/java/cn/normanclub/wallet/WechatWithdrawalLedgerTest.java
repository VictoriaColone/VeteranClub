package cn.normanclub.wallet;

import cn.normanclub.admin.StaffService;
import cn.normanclub.auth.AuthMapper;
import cn.normanclub.auth.AuthService;
import cn.normanclub.auth.WechatLoginService;
import cn.normanclub.common.ApiException;
import cn.normanclub.payment.WechatMerchantTransferGateway;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={
    "spring.datasource.url=jdbc:h2:mem:wechat_withdrawal;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa","spring.datasource.password=","club.development=true","club.jobs-enabled=false",
    "club.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "club.hash-key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="})
class WechatWithdrawalLedgerTest {
    private static final String APP = "wx0123456789abcdef";
    private static final String MERCHANT = "1234567890";
    private static final String PASS = "WithdrawFixture_42";
    private static final String NAME = "虚构测试";
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    @Autowired AuthService auth;
    @Autowired AuthMapper users;
    @Autowired StaffService staff;
    @Autowired Crypto crypto;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate sql;
    @Autowired WalletService wallets;
    @Autowired WechatWithdrawalService withdrawals;
    @Autowired WechatWithdrawalRunner runner;
    @Autowired WalletMapper ledger;
    @Autowired WechatWithdrawalMapper payouts;
    @Autowired TestClock clock;
    @MockitoBean WechatMerchantTransferGateway gateway;
    @MockitoBean WechatLoginService login;
    Actor mini, web, finance;
    String openId;
    String authorizationNo;
    String providerAuthorizationId;

    @BeforeEach void setup() {
        int sequence = SEQUENCE.incrementAndGet();
        clock.set(Instant.parse("2026-12-07T04:00:00Z").plus(Duration.ofDays(sequence * 3L)));
        sql.update("UPDATE wallet_wechat_payout SET state='review' WHERE state='queued'");
        when(gateway.enabled()).thenReturn(true);
        when(gateway.merchantId()).thenReturn(MERCHANT);
        when(gateway.miniAppId()).thenReturn(APP);
        when(gateway.singleLimitFen()).thenReturn(20_000);
        when(gateway.userDailyLimitFen()).thenReturn(20_000);
        when(gateway.merchantDailyLimitFen()).thenReturn(500_000);
        when(login.miniAppId()).thenReturn(APP);
        String phone = "1390004%04d".formatted(sequence);
        var signup = auth.verifiedPhoneLogin(phone, true);
        mini = auth.authenticate(signup.token(), "user", true);
        users.userPasswordUpdate(mini.id(), passwords.encode(PASS));
        var webSession = auth.passwordLogin(phone, PASS, "192.0.2." + sequence, false);
        web = auth.authenticate(webSession.token(), "user", false);
        sql.update("UPDATE club_user SET real_name_cipher=?,id_number_cipher=?,identity_submitted_at=1 WHERE id=?",
            crypto.encrypt(NAME), crypto.encrypt("999999199001010016"), mini.id());
        sql.update("UPDATE service_profile SET approved=TRUE WHERE id=?", mini.playerId());
        sql.update("INSERT INTO service_qualification(player_id,service_type,game_id,granted_at) VALUES(?,'escort','delta',1)", mini.playerId());
        sql.update("INSERT INTO wallet_income(income_id,order_id,player_id,fund_mode,amount,release_at) VALUES(?,?,?,'real',35001,0)",
            "income-" + sequence, "order-" + sequence, mini.playerId());
        sql.update("INSERT INTO wallet_income(income_id,order_id,player_id,fund_mode,amount,release_at) VALUES(?,?,?,'virtual_pending',90000,0)",
            "virtual-" + sequence, "virtual-order-" + sequence, mini.playerId());
        Actor operator = new Actor("test-operator","测试管理员","admin",null,"","staff",false);
        String username = "test_fin_" + sequence;
        staff.create(operator, Map.of("username",username,"name","测试财务","role","finance","password",PASS));
        var staffSession = auth.staffLogin(username,PASS,"192.0.2." + (100 + sequence));
        finance = auth.authenticate(staffSession.token(),"staff",false);
        openId = "synthetic-openid-" + sequence;
        providerAuthorizationId = "provider-authorize-" + sequence;
    }

    private void authorizeMini() {
        when(login.boundMiniOpenId(mini.id())).thenReturn(openId);
        when(gateway.authorize(anyString(), eq(openId), anyString())).thenAnswer(invocation -> {
            authorizationNo = invocation.getArgument(0);
            return authorization("WAIT_USER_CONFIRM");
        });
        var view = withdrawals.authorize(mini);
        assertEquals(APP, view.get("appId"));
        assertEquals("test-package", view.get("packageInfo"));
        when(gateway.queryAuthorization(authorizationNo)).thenAnswer(ignored -> authorization("TAKING_EFFECT"));
        assertEquals(true, withdrawals.status(web).get("authorized"));
    }

    private WechatMerchantTransferGateway.Authorization authorization(String state) {
        return new WechatMerchantTransferGateway.Authorization(authorizationNo, APP, openId,
            state.equals("TAKING_EFFECT") ? providerAuthorizationId : null, state,
            "test-package", clock.millis(), clock.millis(), null);
    }

    private WalletMapper.Balance balance() { return ledger.balance(mini.playerId(),clock.millis()); }

    private String applyFor(long amount, String key) {
        var result = wallets.withdrawToWechat(web, Map.of("amount",amount,"password",PASS), key);
        assertEquals("wechat",result.get("payoutChannel"));
        return result.get("id").toString();
    }

    private void approve(String id) {
        wallets.action(finance,id,"approve",Map.of("note","测试审核通过","password",PASS));
    }

    private WechatMerchantTransferGateway.Transfer result(WechatWithdrawalMapper.Bill bill,String state) {
        return new WechatMerchantTransferGateway.Transfer(bill.billNo,"WX"+bill.billNo,MERCHANT,APP,state,
            bill.amount,null,bill.createdAt,clock.millis());
    }

    @Test void protectsCaptureAndSettlesOnlyConfirmedArrivalsByShanghaiDay() {
        assertEquals(false, withdrawals.status(web).get("wechatBound"));
        assertThrows(ApiException.class, () -> applyFor(100,"unbound-fixture"));
        assertThrows(ApiException.class, () -> withdrawals.authorize(web));
        authorizeMini();
        assertThrows(ApiException.class, () -> applyFor(35002,"above-balance-fixture"));

        String id=applyFor(35001,"wechat-ledger-main");
        assertEquals(id,applyFor(35001,"wechat-ledger-main"));
        assertEquals(35001,balance().frozen);
        assertEquals(0,balance().available);
        verify(gateway,never()).submit(anyString(),anyString(),anyInt(),anyString());

        approve(id);
        assertThrows(ApiException.class, () -> wallets.action(finance,id,"paid",Map.of("note","不得手填付款","password",PASS)));
        runner.runOnce();
        var first = payouts.bill(payouts.lockPayout(id).activeBillNo);
        assertEquals(20_000, first.amount);
        verify(gateway).submit(first.billNo, providerAuthorizationId, first.amount, NAME);
        assertEquals(35001,balance().frozen);
        assertEquals(0,balance().paid);

        clock.advance(Duration.ofMinutes(1));
        when(gateway.query(first.billNo)).thenReturn(result(first,"SUCCESS"));
        runner.runOnce();
        assertEquals(15001,balance().frozen);
        assertEquals(20_000,balance().paid);
        runner.runOnce();
        assertNull(payouts.lockPayout(id).activeBillNo);
        verify(gateway,times(1)).submit(anyString(),anyString(),anyInt(),anyString());

        clock.advance(Duration.ofDays(1));
        runner.runOnce();
        var second = payouts.bill(payouts.lockPayout(id).activeBillNo);
        assertEquals(15001,second.amount);
        assertEquals(first.reservedDay+1,second.reservedDay);

        clock.advance(Duration.ofMinutes(1));
        when(gateway.query(second.billNo)).thenReturn(result(second,"FAIL"));
        runner.runOnce();
        assertEquals("failed",ledger.withdrawal(id).status);
        assertEquals(20_000L,ledger.withdrawal(id).paidAmount);
        assertEquals(15001,balance().available);
        assertEquals(0,balance().frozen);
        assertEquals(90000,balance().virtualPending);
    }

    @Test void holdsFundsOnUnknownResponseAndResendsOnlyTheSavedBillAfterVerifiedAbsence() {
        authorizeMini();
        String id=applyFor(12000,"wechat-ledger-unknown");
        approve(id);
        runner.runOnce();
        var first=payouts.bill(payouts.lockPayout(id).activeBillNo);

        when(gateway.query(first.billNo)).thenThrow(new ApiException(503,"暂不可用"));
        clock.advance(Duration.ofMinutes(1));
        runner.runOnce();
        assertEquals(12000,balance().frozen);
        assertEquals(0,balance().paid);
        verify(gateway,times(1)).submit(anyString(),anyString(),anyInt(),anyString());

        doThrow(new WechatMerchantTransferGateway.BillNotFound()).when(gateway).query(first.billNo);
        clock.advance(Duration.ofMinutes(1));
        runner.runOnce();
        verify(gateway,times(2)).submit(first.billNo,providerAuthorizationId,12000,NAME);
        assertEquals(12000,balance().frozen);
        assertEquals(0,balance().paid);

        doReturn(result(first,"SUCCESS")).when(gateway).query(first.billNo);
        clock.advance(Duration.ofMinutes(1));
        runner.runOnce();
        assertEquals("paid",ledger.withdrawal(id).status);
        assertEquals(0,balance().frozen);
        assertEquals(12000,balance().paid);
    }

    @Test void recipientLimitCoversOtherWithdrawalsAndPriorDayAmbiguousBills() {
        authorizeMini();
        String firstId=applyFor(24000,"wechat-limit-first");
        approve(firstId);
        runner.runOnce();
        String firstBill=payouts.lockPayout(firstId).activeBillNo;
        assertNotNull(firstBill);

        String secondId=applyFor(1000,"wechat-limit-second");
        approve(secondId);
        runner.runOnce();
        assertNull(payouts.lockPayout(secondId).activeBillNo);
        when(gateway.query(firstBill)).thenThrow(new ApiException(503,"微信结果未知"));

        clock.advance(Duration.ofDays(1));
        runner.runOnce();
        runner.runOnce();
        assertEquals(firstBill,payouts.lockPayout(firstId).activeBillNo);
        assertNull(payouts.lockPayout(secondId).activeBillNo);
        assertEquals(25000,balance().frozen);
        assertEquals(0,balance().paid);
        verify(gateway,times(1)).submit(anyString(),anyString(),anyInt(),anyString());
    }

    @TestConfiguration(proxyBeanMethods=false)
    static class ClockConfiguration {
        @Bean @Primary TestClock withdrawalTestClock() { return new TestClock(); }
    }

    static class TestClock extends Clock {
        private Instant instant = Instant.parse("2026-12-06T00:00:00Z");
        void set(Instant instant) { this.instant=instant; }
        void advance(Duration duration) { this.instant=instant.plus(duration); }
        @Override public ZoneId getZone(){ return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone){ return Clock.fixed(instant,zone); }
        @Override public Instant instant(){ return instant; }
    }
}
