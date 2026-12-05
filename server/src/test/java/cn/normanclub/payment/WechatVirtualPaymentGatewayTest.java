package cn.normanclub.payment;

import cn.normanclub.auth.WechatLoginService.MiniPaymentIdentity;
import cn.normanclub.business.Rows.Payment;
import cn.normanclub.common.ApiException;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatVirtualPaymentGatewayTest {
    private static final String APP = "wx0000000000000001";
    private static final String OPEN_ID = "synthetic_open_id_01";
    private static final String PAYMENT = "abcdefabcdefabcdefabcdefabcdefab";
    private static final String RECHARGE = "C1234567890123456789012345678901";
    private static final String OFFER = "test-offer";
    private static final String IP = "192.0.2.10";
    private final WechatVirtualPaymentProvider provider = mock(WechatVirtualPaymentProvider.class);
    private final WechatVirtualPaymentMapper db = mock(WechatVirtualPaymentMapper.class);
    private final Crypto crypto = mock(Crypto.class);
    private final WechatVirtualPaymentGateway gateway = new WechatVirtualPaymentGateway(provider,db,crypto,Clock.systemUTC());
    private final Actor owner = new Actor("user-fixture","","user",null,"session","user",true);

    @Test void uncertainRechargeIsNotReplacedAndConfirmedUncreatedReusesTheExactReservedRecharge() {
        var payment=payment();
        configure(payment);
        var recharge=new WechatVirtualPaymentMapper.Recharge();
        recharge.id=RECHARGE;recharge.status="pending";recharge.amount=200;recharge.targetCoins=2;recharge.paymentId=PAYMENT;
        when(db.pendingRecharge(owner.id())).thenReturn(recharge);
        var identity=new MiniPaymentIdentity(OPEN_ID,"fresh session key");
        when(provider.verifyCode(owner,"freshWx")).thenReturn(identity);
        when(provider.queryBalance(identity,IP)).thenReturn(0L);
        when(provider.queryRecharge(RECHARGE,OPEN_ID,200)).thenReturn(
            new WechatVirtualPaymentProvider.Query("pending",null,-1,false,false,-1),
            new WechatVirtualPaymentProvider.Query("not_created",null,0,false,false,-1));
        when(provider.signRecharge(RECHARGE,200,identity)).thenReturn(Map.of("mode","short_series_coin"));

        var uncertain=gateway.prepare(payment,owner,"freshWx",IP,false);
        assertEquals("recharge_pending",uncertain.get("kind"));
        assertEquals(RECHARGE,uncertain.get("rechargeId"));
        var restored=gateway.prepare(payment,owner,"freshWx",IP,false);
        assertEquals("recharge",restored.get("kind"));
        assertEquals(RECHARGE,restored.get("rechargeId"));
        assertEquals(2,restored.get("rechargeCoins"));
        verify(db,never()).insertRecharge(any());
    }

    @Test void rechargeConfirmationCannotReturnServiceDebitProofAndRebindingCannotReuseAnExistingAttempt() {
        var payment=payment();
        configure(payment);
        when(provider.verifyCode(owner,"differentWx")).thenReturn(new MiniPaymentIdentity("different_openid_02","key"));
        assertEquals(403,assertThrows(ApiException.class,()->gateway.prepare(payment,owner,"differentWx",IP,false)).status);
        assertNull(gateway.query(payment).payment());
        assertEquals(502,assertThrows(ApiException.class,()->gateway.verifiedDebit(payment,RECHARGE)).status);
        assertEquals("xpay:"+PAYMENT,gateway.verifiedDebit(payment,PAYMENT).transactionId());
        assertEquals(409,assertThrows(ApiException.class,()->WechatVirtualPaymentGateway.coins(199)).status);
        verify(provider,never()).queryBalance(any(),anyString());
    }

    private Payment payment() {
        var payment=new Payment();payment.id=PAYMENT;payment.userId=owner.id();payment.amount=200;payment.status="pending";
        return payment;
    }

    private void configure(Payment payment) {
        var context=new WechatVirtualPaymentMapper.Context();
        context.paymentId=payment.id;context.appId=APP;context.offerId=OFFER;context.openidCipher="fixture cipher";
        when(provider.enabled()).thenReturn(true);
        when(provider.appId()).thenReturn(APP);
        when(provider.offerId()).thenReturn(OFFER);
        when(db.context(payment.id)).thenReturn(context);
        when(crypto.decrypt(context.openidCipher)).thenReturn(OPEN_ID);
    }
}
