package cn.normanclub.payment;

import cn.normanclub.auth.WechatLoginService;
import cn.normanclub.auth.WechatLoginService.MiniPaymentIdentity;
import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.Crypto;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatVirtualPaymentProviderTest {
    private static final String APP_ID = "wx1234567890abcdef";
    private static final String APP_SECRET = "1234567890abcdefghijklmnopqrstuv";
    private static final String APP_KEY = "fixture-production-app-key";
    private static final String OPEN_ID = "fixture-openid-example";
    private static final String SESSION_KEY = "9hAb/NEYUlkaMBEsmFgzig==";
    private static final String PAYMENT_ID = "payment-20261206-example";
    private static final String REFUND_ID = "refund-20261206-example";
    private static final String WX_REFUND_ID = "wx-internal-refund";
    private static final String RECHARGE_ID = "C" + "a".repeat(31);
    private static final String USER_IP = "203.0.113.5";
    private static final int AMOUNT = 6800;

    private final JsonMapper json = JsonMapper.builder().build();
    private final WechatVirtualSandboxClient client = mock(WechatVirtualSandboxClient.class);
    private MockEnvironment env;
    @TempDir Path temp;

    @BeforeEach void configure() throws Exception {
        Path secret = Files.writeString(temp.resolve("mini-secret"), APP_SECRET);
        Path key = Files.writeString(temp.resolve("production-key"), APP_KEY);
        env = new MockEnvironment()
            .withProperty("club.allowed-origins", "https://club.example.com")
            .withProperty("club.encryption-key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            .withProperty("club.hash-key", "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=")
            .withProperty("club.wechat-login.mini-enabled", "true")
            .withProperty("club.wechat-login.mini-app-id", APP_ID)
            .withProperty("club.wechat-login.mini-app-secret-file", secret.toString())
            .withProperty("club.wechat-virtual.enabled", "true")
            .withProperty("club.wechat-virtual.offer-id", "fixture-offer")
            .withProperty("club.wechat-virtual.app-key-file", key.toString());
    }

    @Test void disablesCheckoutWhileWorkersArePaused() {
        var identity = new MiniPaymentIdentity(OPEN_ID, SESSION_KEY);
        env.setProperty("club.jobs-enabled", "false");
        var paused = provider();
        assertTrue(paused.enabled());
        assertFalse(paused.checkoutEnabled());
        assertThrows(ApiException.class, () -> paused.signRecharge(RECHARGE_ID, AMOUNT, identity));
        assertThrows(ApiException.class, () -> paused.debit(PAYMENT_ID, AMOUNT, USER_IP, identity));
        verifyNoInteractions(client);
    }

    @Test void acceptsOnlySettledCashTopUpsAndSubtractsRefundsAndProviderFees() {
        var now = Instant.parse("2026-12-06T02:00:00Z");
        var club = new ClubConfig(env);
        var crypto = new Crypto(club);
        var verifier = new WechatVirtualSettlementVerifier(new WechatVirtualPaymentConfig(env,club),
            client,crypto,Clock.fixed(now,ZoneOffset.UTC));
        String originalReference = "fixture-cash-charge";
        var charge = new WechatVirtualSettlementVerifier.Charge(RECHARGE_ID,APP_ID,"fixture-offer",
            crypto.encrypt(OPEN_ID),originalReference,AMOUNT);
        long paid = now.minusSeconds(400_000).getEpochSecond(), confirmed = now.minusSeconds(600).getEpochSecond();
        var order = json.createObjectNode().put("order_id",RECHARGE_ID).put("wx_order_id",originalReference)
            .put("openid",OPEN_ID).put("env_type",1).put("order_type",0).put("status",4).put("sett_state",2)
            .put("paid_time",paid).put("sett_time",confirmed).put("order_fee",AMOUNT).put("paid_fee",AMOUNT)
            .put("left_fee",AMOUNT-100).put("platform_fee_fen",500).put("cps_fee_fen",25);
        var proof = json.createObjectNode().put("errcode",0);
        when(client.queryProduction(APP_ID,APP_SECRET,APP_KEY,OPEN_ID,RECHARGE_ID)).thenReturn(
            proof.deepCopy().set("order",order.deepCopy().put("sett_state",1)),
            proof.deepCopy().set("order",order.deepCopy().put("wx_order_id","different-cash-charge")),
            proof.deepCopy().set("order",order.deepCopy().put("platform_fee_fen",-1)),
            proof.deepCopy().set("order",order));
        assertTrue(verifier.verify(charge).isEmpty());
        assertEquals(502,assertThrows(ApiException.class,()->verifier.verify(charge)).status);
        assertEquals(502,assertThrows(ApiException.class,()->verifier.verify(charge)).status);
        var receipt = verifier.verify(charge).orElseThrow();
        assertEquals(originalReference,receipt.reference());
        assertEquals(RECHARGE_ID,receipt.sourceId());
        assertEquals(APP_ID,receipt.appId());
        assertEquals("fixture-offer",receipt.offerId());
        assertEquals(verifier.payerScope(APP_ID,"fixture-offer",charge.openidCipher()),receipt.payerScope());
        assertEquals(6175,receipt.amount());
        assertEquals(paid*1000,receipt.paidAt());
        assertEquals(confirmed*1000,receipt.settledAt());
        assertEquals(receipt,verifier.verifyHistorical(RECHARGE_ID,APP_ID,"fixture-offer",charge.openidCipher()).orElseThrow());
        assertTrue(verifier.verifyHistorical(RECHARGE_ID,APP_ID,"other-offer",charge.openidCipher()).isEmpty());
    }

    @Test void requiresLiveBoundPaymentBeforeConfirmingAmountsOrSettlement() {
        var provider = provider();
        when(client.queryProduction(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, RECHARGE_ID))
            .thenReturn(payment(2, 7, 4, 1), payment(1, 7, 4, 1), payment(1, 7, 4, 2));
        assertThrows(ApiException.class, () -> provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT));
        var paid = provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT);
        assertEquals("paid", paid.status());
        assertEquals("wx-internal-payment", paid.transactionId());
        assertTrue(paid.delivered());
        assertFalse(paid.settled());
        assertTrue(provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT).settled());
        assertThrows(ApiException.class, () -> provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT + 100));
    }

    @Test void distinguishesAConfirmedUncreatedRechargeFromPendingAndClosed() {
        var provider = provider();
        when(client.queryProduction(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, RECHARGE_ID))
            .thenReturn(json.readTree("{\"errcode\":268490011}"), payment(1, 0, 0, 0),
                payment(1, 0, 1, 0), payment(1, 0, 6, 0));
        assertEquals("pending", provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT).status());
        assertEquals("not_created", provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT).status());
        assertEquals("pending", provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT).status());
        assertEquals("closed", provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT).status());
    }

    @Test void doesNotTreatRefundPhasesAsNewlyPaidOrClosedCashOrders() {
        var provider = provider();
        when(client.queryProduction(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, RECHARGE_ID))
            .thenReturn(payment(1, 0, 5, 0), payment(1, 7, 8, 0));
        assertThrows(ApiException.class, () -> provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT));
        assertThrows(ApiException.class, () -> provider.queryRecharge(RECHARGE_ID, OPEN_ID, AMOUNT));
    }

    @Test void checksTheOfficialExternalRefundIdAndFinalAmountBeforeConfirmingAppleRefund() {
        var provider = provider();
        when(client.queryProductionByWechatId(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, WX_REFUND_ID))
            .thenReturn(externalRefund(1, 5, AMOUNT, WX_REFUND_ID), externalRefund(2, 8, AMOUNT, WX_REFUND_ID),
                externalRefund(1, 8, AMOUNT, "other-refund"), externalRefund(1, 8, AMOUNT + 1, WX_REFUND_ID),
                externalRefund(1, 8, AMOUNT, WX_REFUND_ID));
        assertEquals("processing", provider.queryExternalRefund(WX_REFUND_ID, OPEN_ID, AMOUNT).status());
        assertThrows(ApiException.class, () -> provider.queryExternalRefund(WX_REFUND_ID, OPEN_ID, AMOUNT));
        assertThrows(ApiException.class, () -> provider.queryExternalRefund(WX_REFUND_ID, OPEN_ID, AMOUNT));
        assertThrows(ApiException.class, () -> provider.queryExternalRefund(WX_REFUND_ID, OPEN_ID, AMOUNT));
        var result = provider.queryExternalRefund(WX_REFUND_ID, OPEN_ID, AMOUNT);
        assertEquals("refunded", result.status());
        assertEquals(WX_REFUND_ID, result.transactionId());
    }

    @Test void signsExactWholeYuanCoinRechargeWithoutGoodsAndOnlyQueriesReservedRechargeIds() {
        var provider = provider();
        var identity = new MiniPaymentIdentity(OPEN_ID, SESSION_KEY);
        var parameters = provider.signRecharge(RECHARGE_ID, 6800, identity);
        assertEquals("short_series_coin", parameters.get("mode"));
        String signed = (String) parameters.get("signData");
        var signData = json.readTree(signed);
        assertEquals(68, signData.path("buyQuantity").asInt());
        assertEquals(0, signData.path("env").asInt(-1));
        assertEquals("CNY", signData.path("currencyType").asText());
        assertEquals(RECHARGE_ID, signData.path("outTradeNo").asText());
        assertEquals(RECHARGE_ID, signData.path("attach").asText());
        assertFalse(signData.has("productId"));
        assertFalse(signData.has("goodsPrice"));
        assertEquals(WechatVirtualSandboxClient.hmac(APP_KEY, "requestVirtualPayment&" + signed), parameters.get("paySig"));
        assertEquals(WechatVirtualSandboxClient.hmac(SESSION_KEY, signed), parameters.get("signature"));
        assertThrows(ApiException.class, () -> provider.signRecharge(RECHARGE_ID, 6801, identity));
        assertThrows(ApiException.class, () -> provider.queryRecharge(PAYMENT_ID, OPEN_ID, 6800));
        verifyNoInteractions(client);
        when(client.queryProduction(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, RECHARGE_ID))
            .thenReturn(coinRecharge(6800, 1), coinRecharge(6700, 1), coinRecharge(6800, 2));
        assertEquals("paid", provider.queryRecharge(RECHARGE_ID, OPEN_ID, 6800).status());
        assertThrows(ApiException.class, () -> provider.queryRecharge(RECHARGE_ID, OPEN_ID, 6800));
        assertThrows(ApiException.class, () -> provider.queryRecharge(RECHARGE_ID, OPEN_ID, 6800));
    }

    @Test void coinBalanceUsesAuthenticatedIdentityAndRequiresAnIntegralNonnegativeBalance() {
        var provider = provider();
        var identity = new MiniPaymentIdentity(OPEN_ID, SESSION_KEY);
        when(client.queryCoinBalance(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, SESSION_KEY, USER_IP))
            .thenReturn(json.readTree("{\"errcode\":0,\"balance\":99}"), json.readTree("{\"errcode\":0,\"balance\":0.5}"),
                json.readTree("{\"errcode\":268490009}"));
        assertEquals(99L, provider.queryBalance(identity, USER_IP));
        assertEquals(502, assertThrows(ApiException.class, () -> provider.queryBalance(identity, USER_IP)).status);
        assertEquals(409, assertThrows(ApiException.class, () -> provider.queryBalance(identity, USER_IP)).status);
    }

    @Test void coinDebitAcceptsOnlyMatchedSuccessOrDocumentedDuplicateAndCannotUseRechargeId() {
        var provider = provider();
        var identity = new MiniPaymentIdentity(OPEN_ID, SESSION_KEY);
        assertThrows(ApiException.class, () -> provider.debit(RECHARGE_ID, 6800, USER_IP, identity));
        assertThrows(ApiException.class, () -> provider.debit(PAYMENT_ID, 6801, USER_IP, identity));
        verifyNoInteractions(client);
        when(client.debitCoins(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, SESSION_KEY, USER_IP, PAYMENT_ID, 68))
            .thenReturn(coinResult(268490006, null), coinResult(0, "wrong"), coinResult(268490004, "wrong"),
                coinResult(268490004, null), coinResult(0, PAYMENT_ID));
        assertEquals("insufficient", provider.debit(PAYMENT_ID, 6800, USER_IP, identity).status());
        assertThrows(ApiException.class, () -> provider.debit(PAYMENT_ID, 6800, USER_IP, identity));
        assertThrows(ApiException.class, () -> provider.debit(PAYMENT_ID, 6800, USER_IP, identity));
        assertEquals(PAYMENT_ID, provider.debit(PAYMENT_ID, 6800, USER_IP, identity).reference());
        assertEquals("paid", provider.debit(PAYMENT_ID, 6800, USER_IP, identity).status());
    }

    @Test void coinRefundRequiresExactOrderIdAndNeverMarksAmbiguousDuplicatesRefunded() {
        var provider = provider();
        var identity = new MiniPaymentIdentity(OPEN_ID, SESSION_KEY);
        when(client.cancelCoinDebit(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, SESSION_KEY, USER_IP, PAYMENT_ID, REFUND_ID, 14))
            .thenReturn(coinResult(268490014, null), coinResult(268490009,null),coinResult(268490011,null),
                coinResult(268490004, REFUND_ID), coinResult(268490005, REFUND_ID),coinResult(0, "wrong"), coinResult(0, REFUND_ID));
        assertEquals("processing", provider.cancelDebit(PAYMENT_ID, REFUND_ID, 1400, USER_IP, identity).status());
        assertEquals("session_expired",provider.cancelDebit(PAYMENT_ID,REFUND_ID,1400,USER_IP,identity).status());
        assertThrows(ApiException.class, () -> provider.cancelDebit(PAYMENT_ID, REFUND_ID, 1400, USER_IP, identity));
        assertThrows(ApiException.class, () -> provider.cancelDebit(PAYMENT_ID, REFUND_ID, 1400, USER_IP, identity));
        assertThrows(ApiException.class, () -> provider.cancelDebit(PAYMENT_ID, REFUND_ID, 1400, USER_IP, identity));
        assertThrows(ApiException.class, () -> provider.cancelDebit(PAYMENT_ID, REFUND_ID, 1400, USER_IP, identity));
        assertEquals("refunded", provider.cancelDebit(PAYMENT_ID, REFUND_ID, 1400, USER_IP, identity).status());
    }

    private WechatVirtualPaymentProvider provider() {
        return new WechatVirtualPaymentProvider(new WechatVirtualPaymentConfig(env, new ClubConfig(env)),
            client, mock(WechatLoginService.class), json);
    }

    private tools.jackson.databind.JsonNode payment(int environment, int type, int status, int settlement) {
        var response = json.createObjectNode().put("errcode", 0);
        response.putObject("order").put("order_id", RECHARGE_ID).put("env_type", environment).put("order_type", type)
            .put("status", status).put("order_fee", AMOUNT).put("paid_fee", AMOUNT).put("left_fee", AMOUNT)
            .put("paid_time", 1796510000).put("provide_time", 1796510001).put("sett_state", settlement)
            .put("sett_time", 1796510100).put("wx_order_id", "wx-internal-payment");
        return response;
    }

    private tools.jackson.databind.JsonNode externalRefund(int environment, int status, int amount, String wxRefundId) {
        var response = json.createObjectNode().put("errcode", 0);
        response.putObject("order").put("env_type", environment).put("order_type", 8).put("status", status)
            .put("refund_fee", amount).put("paid_time", 1796510100).put("wx_order_id", wxRefundId);
        return response;
    }

    private tools.jackson.databind.JsonNode coinRecharge(int amountFen, int environment) {
        var response = json.createObjectNode().put("errcode", 0);
        response.putObject("order").put("order_id", RECHARGE_ID).put("env_type", environment).put("order_type", 7)
            .put("status", 4).put("order_fee", amountFen).put("paid_fee", amountFen).put("paid_time", 1796510100)
            .put("wx_order_id", "wx-internal-recharge");
        return response;
    }

    private tools.jackson.databind.JsonNode coinResult(int code, String id) {
        var response = json.createObjectNode().put("errcode", code);
        if (id != null) response.put("order_id", id);
        return response;
    }
}
