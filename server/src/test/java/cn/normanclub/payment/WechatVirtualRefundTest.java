package cn.normanclub.payment;

import cn.normanclub.auth.WechatLoginService.MiniPaymentIdentity;
import cn.normanclub.business.LedgerMapper;
import cn.normanclub.business.OrderMapper;
import cn.normanclub.business.OrderService;
import cn.normanclub.business.Rows.Payment;
import cn.normanclub.common.ApiException;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:virtual_refunds;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa","spring.datasource.password=","club.development=true","club.cookie-secure=false","club.jobs-enabled=false",
    "club.allowed-origins=http://127.0.0.1:4180","club.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "club.hash-key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=","logging.file.name=target/virtual-refund-test.log"})
class WechatVirtualRefundTest {
    private static final String APP_ID="wx0000000000000001";
    private static final String OFFER="fixture-offer";
    private static final String IP="192.0.2.8";
    private static final String OPEN_ID="example_openid_12345678";

    @Autowired JdbcTemplate sql;
    @Autowired Crypto crypto;
    @Autowired OrderService orders;
    @Autowired OrderMapper orderDb;
    @Autowired LedgerMapper ledgerDb;
    @Autowired PaymentService payments;
    @Autowired WechatVirtualPaymentGateway gateway;
    @Autowired WechatVirtualPaymentMapper context;
    @MockitoBean WechatVirtualPaymentProvider provider;

    final Actor buyer=new Actor(Crypto.id("buyer_"),"买家","user",null,"buyer-session","user",true);
    final Actor admin=new Actor("staff-fixture","财务","finance",null,"staff-session","staff",false);
    final MiniPaymentIdentity identity=new MiniPaymentIdentity(OPEN_ID,"synthetic-original-session");
    Payment paid;

    @BeforeEach void paidOrder() {
        when(provider.enabled()).thenReturn(true);
        when(provider.appId()).thenReturn(APP_ID);
        when(provider.offerId()).thenReturn(OFFER);
        when(provider.matchesBinding(buyer.id(),OPEN_ID)).thenReturn(true);
        sql.update("INSERT INTO club_user(id,name,created_at) VALUES(?,?,1)",buyer.id(),buyer.name());
        paid=new Payment();
        paid.id=Crypto.id("");paid.orderId=Crypto.id("o_");paid.userId=buyer.id();paid.requestKey=Crypto.id("req_");
        paid.channel=WechatVirtualPaymentGateway.CHANNEL;paid.amount=1400;paid.status="paid";paid.currency="CNY";
        sql.update("""
            INSERT INTO club_order(id,boss_id,boss_name,game_id,game_name,region,service_type,task,unit_price,
                quantity,amount,commission_bps,earnings,status,note,created_at,expires_at,paid_at,payment_id)
            VALUES(?,?,?,'delta','三角洲','国服','escort','装备代练',1400,1,1400,2000,1120,'waiting','',1,3,2,?)
            """,paid.orderId,buyer.id(),buyer.name(),paid.id);
        ledgerDb.insertPayment(paid);
        var original=new WechatVirtualPaymentMapper.Context();
        original.paymentId=paid.id;original.appId=APP_ID;original.offerId=OFFER;original.openidCipher=crypto.encrypt(OPEN_ID);
        context.insert(original);
    }

    @Test void approvalQueuesRefundAndWorkerSettlesWithCachedCredentialWithoutAnotherClientAction() {
        gateway.rememberRefundKey(paid,identity,IP);
        String refundId=approve();
        when(provider.cancelDebit(paid.id,refundId.substring(3),1400,IP,identity))
            .thenReturn(new WechatVirtualPaymentProvider.CoinResult("refunded",refundId.substring(3)));
        assertEquals("processing",orderDb.order(paid.orderId).refundStatus);
        assertEquals(1,sql.queryForObject("SELECT COUNT(*) FROM background_task WHERE type='REFUND' AND aggregate_id=?",Integer.class,refundId));
        assertTrue(payments.processRefund(refundId));
        assertTrue(payments.processRefund(refundId));
        verify(provider).cancelDebit(paid.id,refundId.substring(3),1400,IP,identity);
        assertEquals("refunded",orderDb.order(paid.orderId).refundStatus);
        assertEquals("xpay:"+refundId.substring(3),ledgerDb.refundRequest(refundId).channelRefundId);
        assertNull(gateway.refundKey(paid.id));
    }

    @Test void expiredKeyWaitsForOwnersAutomaticRefreshAndReusesTheSameRefundNumber() {
        gateway.rememberRefundKey(paid,identity,IP);
        String refundId=approve();
        when(provider.cancelDebit(paid.id,refundId.substring(3),1400,IP,identity))
            .thenReturn(new WechatVirtualPaymentProvider.CoinResult("session_expired",null));
        assertFalse(payments.processRefund(refundId));
        assertFalse(payments.processRefund(refundId));
        assertEquals(Map.of("refreshRequired",true),payments.virtualRefundSession(buyer));
        var other=new Actor("other","其他用户","user",null,"other-session","user",true);
        assertEquals(Map.of("refreshRequired",false),payments.virtualRefundSession(other));
        var refreshed=new MiniPaymentIdentity(OPEN_ID,"synthetic-fresh-session");
        when(provider.verifyCode(buyer,"fixture_fresh_code")).thenReturn(refreshed);
        when(provider.cancelDebit(paid.id,refundId.substring(3),1400,IP,refreshed))
            .thenReturn(new WechatVirtualPaymentProvider.CoinResult("refunded",refundId.substring(3)));
        assertEquals(Map.of("refreshRequired",false),payments.refreshVirtualRefundSession(buyer,Map.of("code","fixture_fresh_code"),"192.0.2.9"));
        assertTrue(payments.processRefund(refundId));
        assertEquals("refunded",orderDb.order(paid.orderId).refundStatus);
        verify(provider).cancelDebit(paid.id,refundId.substring(3),1400,IP,identity);
        verify(provider).cancelDebit(paid.id,refundId.substring(3),1400,IP,refreshed);
    }

    @Test void uncertainProviderOutcomeStaysHeldAndCannotReplayAfterLeaseOrClientRefresh() {
        gateway.rememberRefundKey(paid,identity,IP);
        String refundId=approve();
        when(provider.cancelDebit(paid.id,refundId.substring(3),1400,IP,identity))
            .thenThrow(new ApiException(502,"fixture lost response"));
        assertTrue(payments.processRefund(refundId));
        sql.update("UPDATE wechat_virtual_payment_context SET refund_lease_until=1 WHERE payment_id=?",paid.id);
        assertTrue(payments.processRefund(refundId));
        assertEquals(Map.of("refreshRequired",false),payments.virtualRefundSession(buyer));
        assertEquals("processing",orderDb.order(paid.orderId).refundStatus);
        assertEquals(1,sql.queryForObject("SELECT COUNT(*) FROM background_task WHERE type='VIRTUAL_REFUND_REVIEW' AND aggregate_id=? AND state='blocked'",Integer.class,refundId));
        verify(provider).cancelDebit(paid.id,refundId.substring(3),1400,IP,identity);
    }

    private String approve() {
        orders.act(buyer,paid.orderId,"refund",Map.of("amount",1400,"reason","测试退款"));
        orders.act(admin,paid.orderId,"review-refund",Map.of("approve",true,"note","审核通过"));
        return orderDb.order(paid.orderId).refundId;
    }
}
