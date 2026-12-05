package cn.normanclub.payment;

import cn.normanclub.auth.WechatLoginService;
import cn.normanclub.auth.WechatLoginService.MiniPaymentIdentity;
import cn.normanclub.common.ApiException;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:coin_wallet;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa","spring.datasource.password=","club.development=true","club.cookie-secure=false","club.jobs-enabled=false",
        "club.allowed-origins=http://127.0.0.1:4180","club.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "club.hash-key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=","logging.file.name=target/coin-wallet-test.log"})
class WechatCoinWalletServiceTest {
    @Autowired WechatCoinWalletService wallet;
    @Autowired WechatCoinWalletController controller;
    @Autowired JdbcTemplate sql;
    @MockitoBean WechatLoginService login;
    @MockitoBean WechatVirtualPaymentProvider provider;
    final Actor owner=new Actor(Crypto.id("buyer_"),"buyer","user",null,"session","user",true);
    final String openId="example_openid_12345678";

    @BeforeEach void setup() {
        sql.update("INSERT INTO club_user(id,name,created_at) VALUES(?,?,1)",owner.id(),"buyer");
        when(provider.enabled()).thenReturn(true); when(provider.checkoutEnabled()).thenReturn(true);
        when(provider.appId()).thenReturn("wx0000000000000001"); when(provider.offerId()).thenReturn("offer");
        when(login.miniOpenId(owner)).thenReturn(openId);
        when(provider.verifyCode(eq(owner),anyString())).thenReturn(new MiniPaymentIdentity(openId,"synthetic_session"));
        when(provider.signRecharge(anyString(),anyInt(),any())).thenReturn(Map.of("signature","temporary"));
    }

    @Test void concurrentReplaysReserveOneTradeAndDifferentKeysSurviveAbandonedRecharge() throws Exception {
        var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(()->{start.await(); return wallet.create(owner,10,"fresh1","repeat_key");});
            var second=executor.submit(()->{start.await(); return wallet.create(owner,10,"fresh2","repeat_key");});
            start.countDown(); var a=first.get(10,TimeUnit.SECONDS); var b=second.get(10,TimeUnit.SECONDS);
            assertEquals(a.get("id"),b.get("id")); assertTrue(a.containsKey("clientParams"));
            assertEquals(409,assertThrows(ApiException.class,()->wallet.create(owner,11,"fresh3","repeat_key")).status);
            assertNotEquals(a.get("id"),wallet.create(owner,10,"fresh4","another_key").get("id"));
            assertEquals(2,wallet.recent(owner).size()); assertFalse(wallet.recent(owner).getFirst().containsKey("clientParams"));
        }
    }

    @Test void checksOwnershipCashAndIssuerAndPreservesRefundAgainstLatePurchasePush() {
        String id=(String)wallet.create(owner,10,"first","wallet_key").get("id");
        var stranger=new Actor("other","other","user",null,"abc","user",true);
        assertEquals(404,assertThrows(ApiException.class,()->wallet.detail(stranger,id)).status);
        assertEquals(403,assertThrows(ApiException.class,()->wallet.confirm(id,"other",10,1000,id)).status);
        assertEquals(409,assertThrows(ApiException.class,()->wallet.confirm(id,openId,5,500,id)).status);
        String wx="channel_"+id;
        when(provider.queryRecharge(id,openId,1000)).thenReturn(new WechatVirtualPaymentProvider.Query("paid",wx,0,true,false,0));
        when(provider.queryExternalRefund("wx_refund",openId,1000)).thenReturn(new WechatVirtualPaymentProvider.RefundResult("refunded","wx_refund"));
        wallet.refund(id,openId,"wx_refund",1000,true,wx);
        wallet.confirm(id,openId,10,100,id); wallet.refund(id,openId,"wx_refund",1000,true,wx);
        assertEquals("refunded",wallet.detail(owner,id).get("status"));
        assertFalse(wallet.create(owner,10,"fresh","wallet_key").containsKey("clientParams"));
        when(provider.offerId()).thenReturn("changed_issuer");
        assertEquals(503,assertThrows(ApiException.class,()->wallet.confirm(id,openId,10,100,id)).status);
    }

    @Test void partialRefundGoesToReviewWithoutEnablingAnotherPaymentOrPostingEarnings() {
        String id=(String)wallet.create(owner,5,"first","review_key").get("id"); String wx="wx_"+id;
        when(provider.queryRecharge(id,openId,500)).thenReturn(new WechatVirtualPaymentProvider.Query("paid",wx,0,true,true,250));
        when(provider.queryExternalRefund("partial",openId,250)).thenReturn(new WechatVirtualPaymentProvider.RefundResult("refunded","partial"));
        assertEquals("review",wallet.detail(owner,id).get("status")); wallet.refund(id,openId,"partial",250,true,wx);
        assertEquals("review",wallet.detail(owner,id).get("status"));
        assertEquals(1,sql.queryForObject("SELECT count(*) FROM background_task WHERE type='COIN_WALLET_REFUND_REVIEW' AND aggregate_id=?",Integer.class,Crypto.sha256("partial").substring(0,40)));
    }

    @Test void checkoutOffPreservesVerificationAndBrowserCannotStartRecharge() {
        String id=(String)wallet.create(owner,1,"first","closed_key").get("id");
        when(provider.checkoutEnabled()).thenReturn(false);
        when(provider.queryRecharge(id,openId,100)).thenReturn(new WechatVirtualPaymentProvider.Query("closed",null,0,false,false,-1));
        assertEquals("closed",wallet.detail(owner,id).get("status"));
        assertEquals(503,assertThrows(ApiException.class,()->wallet.create(owner,1,"fresh","different_key")).status);
        assertEquals(403,assertThrows(ApiException.class,()->controller.capability(owner,new MockHttpServletRequest())).status);
    }
}
