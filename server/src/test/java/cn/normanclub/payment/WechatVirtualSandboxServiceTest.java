package cn.normanclub.payment;

import cn.normanclub.auth.UserIdentityService;
import cn.normanclub.auth.WechatLoginService;
import cn.normanclub.business.CatalogMapper;
import cn.normanclub.business.OrderMapper;
import cn.normanclub.business.Rows.Order;
import cn.normanclub.business.Rows.Product;
import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.AbuseService;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WechatVirtualSandboxServiceTest {
    private static final String APP_ID = "wx1234567890abcdef";
    private static final String APP_SECRET = "1234567890abcdef1234567890abcdef";
    private static final String APP_KEY = "sandbox-app-key-for-unit-test";
    private static final String OPEN_ID = "payer-openid-for-unit-test";
    private static final String SESSION_KEY = "test-wx-session-key";
    private static final String REQUEST_ID = "client-request-id";
    private static final String ORDER_ID = "test-order";
    private static final Actor BUYER = new Actor("buyer", "测试用户", "user", "profile", "hash", "user", true);
    private final JsonMapper json = new JsonMapper();
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-27T00:00:00Z"), ZoneOffset.UTC);
    private final WechatVirtualSandboxClient client = mock(WechatVirtualSandboxClient.class);
    private final WechatLoginService login = mock(WechatLoginService.class);
    private final UserIdentityService identities = mock(UserIdentityService.class);
    private final OrderMapper orders = mock(OrderMapper.class);
    private final CatalogMapper catalog = mock(CatalogMapper.class);
    private final AbuseService abuse = mock(AbuseService.class);
    @TempDir Path temp;
    private MockEnvironment env;
    private WechatVirtualSandboxService service;
    private Order order;

    @BeforeEach void setup() throws Exception {
        Path secret = Files.writeString(temp.resolve("app-secret"), APP_SECRET);
        Path key = Files.writeString(temp.resolve("sandbox-key"), APP_KEY);
        env = new MockEnvironment()
            .withProperty("club.development", "true")
            .withProperty("club.allowed-origins", "http://127.0.0.1:4180")
            .withProperty("club.encryption-key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            .withProperty("club.hash-key", "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=")
            .withProperty("club.wechat-login.mini-enabled", "true")
            .withProperty("club.wechat-login.mini-app-id", APP_ID)
            .withProperty("club.wechat-login.mini-app-secret-file", secret.toString())
            .withProperty("club.wechat-virtual-sandbox.enabled", "true")
            .withProperty("club.wechat-virtual-sandbox.offer-id", "demo-offer")
            .withProperty("club.wechat-virtual-sandbox.app-key-file", key.toString())
            .withProperty("club.wechat-virtual-sandbox.goods", "club-escort-delta=published-sandbox-item");
        service = service();
        order = new Order();
        order.id = ORDER_ID;
        order.bossId = BUYER.id();
        order.productId = "club-escort-delta";
        order.status = "unpaid";
        order.unitPrice = 12800;
        order.quantity = 1;
        order.copies = 3;
        order.amount = 38400;
        order.expiresAt = clock.millis() + 60_000;
        when(orders.order(ORDER_ID)).thenReturn(order);
        var product = new Product();
        product.active = true;
        when(catalog.product(order.productId)).thenReturn(product);
        when(login.verifyMiniPaymentCode(eq(BUYER), anyString()))
            .thenReturn(new WechatLoginService.MiniPaymentIdentity(OPEN_ID, SESSION_KEY));
        when(login.miniOpenId(BUYER)).thenReturn(OPEN_ID);
    }

    private WechatVirtualSandboxService service() {
        var club = new ClubConfig(env);
        return new WechatVirtualSandboxService(new WechatVirtualSandboxConfig(env, club),
            client, login, orders, catalog, new Crypto(club), abuse, clock, json, identities);
    }

    private Map<String, Object> prepare(String code, String request) {
        return service.prepare(BUYER, ORDER_ID, Map.of("code", code, "requestId", request));
    }

    @Test void ineligibleBuyerCannotRequestSandboxPaymentParameters() {
        doThrow(new ApiException(403,"未达到下单年龄")).when(identities).requireOrdering(BUYER);
        assertEquals(403,assertThrows(ApiException.class,()->prepare("one-time-code",REQUEST_ID)).status);
        verifyNoInteractions(login,client);
    }

    private Map<String, Object> query() {
        return service.status(BUYER, ORDER_ID, Map.of("requestId", REQUEST_ID));
    }

    @Test void signsTheImmutablePlatformOrderPriceForSandboxWithOneAttemptPerRequest() {
        var prepared = prepare("one-time-code", REQUEST_ID);
        String attempt = (String) prepared.get("attemptId");
        String payload = (String) prepared.get("signData");
        var data = json.readTree(payload);
        assertEquals("short_series_goods", prepared.get("mode"));
        assertEquals(1, data.path("env").intValue());
        assertEquals("CNY", data.path("currencyType").textValue());
        assertEquals("published-sandbox-item", data.path("productId").textValue());
        assertEquals(3, data.path("buyQuantity").intValue());
        assertEquals(12800, data.path("goodsPrice").intValue());
        assertEquals(attempt, data.path("outTradeNo").textValue());
        assertEquals(WechatVirtualSandboxClient.hmac(APP_KEY, "requestVirtualPayment&" + payload), prepared.get("paySig"));
        assertEquals(WechatVirtualSandboxClient.hmac(SESSION_KEY, payload), prepared.get("signature"));
        assertEquals(attempt, prepare("another-code", REQUEST_ID).get("attemptId"));
        assertNotEquals(attempt, prepare("another-code", "different-request").get("attemptId"));
        assertFalse(prepared.toString().contains(SESSION_KEY));
        assertFalse(prepared.toString().contains(OPEN_ID));
        verifyNoInteractions(client);
    }

    @Test void refusesProductionCookieAndForeignOrders() {
        env.setProperty("club.development", "false");
        env.setProperty("club.allowed-origins", "https://club.example.com");
        assertThrows(IllegalStateException.class, this::service);

        Actor h5 = new Actor(BUYER.id(), BUYER.name(), BUYER.role(), BUYER.playerId(), "hash", "user", false);
        assertFalse(service.available(h5));
        assertEquals(403, assertThrows(ApiException.class,
            () -> service.status(h5, ORDER_ID, Map.of("requestId", REQUEST_ID))).status);
        order.bossId = "another-user";
        assertEquals(404, assertThrows(ApiException.class, this::query).status);
        verifyNoInteractions(client);
    }

    @Test void reportsPaidOnlyForMatchingWechatSandboxEvidenceAndNeverWritesOrder() {
        String attempt = (String) prepare("one-time-code", REQUEST_ID).get("attemptId");
        var evidence = json.createObjectNode();
        evidence.put("errcode", 0);
        var result = evidence.putObject("order");
        result.put("order_id", attempt).put("env_type", 2).put("order_type", 0).put("status", 2)
            .put("order_fee", order.amount).put("paid_fee", order.amount).put("paid_time", 1_000_000);
        when(client.query(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, attempt)).thenReturn(evidence);
        assertEquals("paid", query().get("status"));
        result.put("paid_fee", order.amount - 1);
        assertEquals(503, assertThrows(ApiException.class, this::query).status);
        result.put("paid_fee", order.amount).put("env_type", 1);
        assertEquals(503, assertThrows(ApiException.class, this::query).status);
        result.put("env_type", 2).put("order_id", "different-attempt");
        assertEquals(503, assertThrows(ApiException.class, this::query).status);
        assertEquals("unpaid", order.status);
        assertNull(order.paymentId);
        verify(orders, times(5)).order(ORDER_ID);
        verifyNoMoreInteractions(orders);
    }
}
