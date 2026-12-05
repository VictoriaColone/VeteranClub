package cn.normanclub.payment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import cn.normanclub.common.ApiException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class WechatVirtualSandboxClientTest {
    private static final String APP_ID = "wx1234567890123456";
    private static final String APP_SECRET = "fixture-app-secret";
    private static final String APP_KEY = "fixture-sandbox-key";
    private static final String OPEN_ID = "fixture-openid-1234";
    private static final String PAYMENT_ID = "fixture-order-1234";
    private static final Instant NOW = Instant.parse("2026-11-27T04:00:00Z");
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void signsTheExactSandboxBodyAndReturnsWechatErrorsWithoutTranslation() throws Exception {
        HttpClient http = mock(HttpClient.class);
        var tokenResponse = response(200, "{\"access_token\":\"fixture+token/\",\"expires_in\":7200}");
        var rejectedResponse = response(200, "{\"errcode\":268490002,\"errmsg\":\"fixture invalid request field\"}");
        var paidResponse = response(200, "{\"errcode\":0,\"order\":{\"status\":2,\"paid_fee\":6800}}");
        when(http.<byte[]>send(any(HttpRequest.class), any())).thenReturn(tokenResponse, rejectedResponse, paidResponse);
        var client = new WechatVirtualSandboxClient(Clock.fixed(NOW, ZoneOffset.UTC), json, http);
        verifyNoInteractions(http);

        var rejected = client.query(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, PAYMENT_ID);
        assertEquals(268490002, rejected.path("errcode").asInt());
        assertEquals("fixture invalid request field", rejected.path("errmsg").asText());
        var paid = client.query(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, PAYMENT_ID);
        assertEquals(6800, paid.path("order").path("paid_fee").asInt());

        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(3)).send(requests.capture(), any());
        HttpRequest token = requests.getAllValues().getFirst();
        assertEquals("https://api.weixin.qq.com/cgi-bin/stable_token", token.uri().toString());
        assertEquals("POST", token.method());
        var tokenBody = json.readTree(readBody(token));
        assertEquals("client_credential", tokenBody.path("grant_type").asText());
        assertEquals(APP_ID, tokenBody.path("appid").asText());
        assertEquals(APP_SECRET, tokenBody.path("secret").asText());
        assertFalse(tokenBody.path("force_refresh").asBoolean(true));

        HttpRequest query = requests.getAllValues().get(1);
        String body = readBody(query);
        assertEquals("{\"openid\":\"fixture-openid-1234\",\"env\":1,\"order_id\":\"fixture-order-1234\"}", body);
        assertEquals("https://api.weixin.qq.com/xpay/query_order?access_token=fixture%2Btoken%2F&pay_sig="
                + WechatVirtualSandboxClient.hmac(APP_KEY, "/xpay/query_order&" + body), query.uri().toString());
        assertEquals("POST", query.method());
        assertEquals(Duration.ofSeconds(8), query.timeout().orElseThrow());
    }

    @Test void refreshesTokenBeforeExpiryWithoutForcingWechatToInvalidateIt() throws Exception {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW, NOW.plusSeconds(6_899), NOW.plusSeconds(6_900));
        HttpClient http = mock(HttpClient.class);
        var firstToken = response(200, "{\"access_token\":\"first-token\",\"expires_in\":7200}");
        var secondToken = response(200, "{\"access_token\":\"second-token\",\"expires_in\":7200}");
        var orderResponse = response(200, "{\"errcode\":1}");
        when(http.<byte[]>send(any(HttpRequest.class), any())).thenReturn(
                firstToken, orderResponse, orderResponse, secondToken, orderResponse);
        var client = new WechatVirtualSandboxClient(clock, json, http);
        for (int index = 0; index < 3; index++) client.query(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, PAYMENT_ID);

        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(5)).send(requests.capture(), any());
        assertTrue(requests.getAllValues().get(2).uri().getQuery().startsWith("access_token=first-token&"));
        assertFalse(json.readTree(readBody(requests.getAllValues().get(3))).path("force_refresh").asBoolean(true));
        assertTrue(requests.getAllValues().get(4).uri().getQuery().startsWith("access_token=second-token&"));
    }

    @Test void sendsSignedProductionCashQueriesWithOnlyTheSelectedId() throws Exception {
        HttpClient http = mock(HttpClient.class);
        var token = response(200, "{\"access_token\":\"fixture-token\",\"expires_in\":7200}");
        var result = response(200, "{\"errcode\":0}");
        when(http.<byte[]>send(any(HttpRequest.class), any())).thenReturn(token, result, result);
        var client = new WechatVirtualSandboxClient(Clock.fixed(NOW, ZoneOffset.UTC), json, http);
        client.queryProduction(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, PAYMENT_ID);
        client.queryProductionByWechatId(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, "wechat-refund-id");

        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(3)).send(requests.capture(), any());
        HttpRequest query = requests.getAllValues().get(1);
        String queryBody = readBody(query);
        assertEquals(0, json.readTree(queryBody).path("env").asInt(-1));
        assertFalse(json.readTree(queryBody).has("wx_order_id"));
        assertTrue(query.uri().getQuery().endsWith("pay_sig=" + WechatVirtualSandboxClient.hmac(APP_KEY, "/xpay/query_order&" + queryBody)));
        HttpRequest externalRefund = requests.getAllValues().get(2);
        String externalBody = readBody(externalRefund);
        assertEquals("wechat-refund-id", json.readTree(externalBody).path("wx_order_id").asText());
        assertFalse(json.readTree(externalBody).has("order_id"));
        assertEquals(0, json.readTree(externalBody).path("env").asInt(-1));
        assertTrue(externalRefund.uri().getQuery().endsWith("pay_sig="
            + WechatVirtualSandboxClient.hmac(APP_KEY, "/xpay/query_order&" + externalBody)));
    }

    @Test void transportFailureNeverExposesTokenOrRequestUri() throws Exception {
        HttpClient http = mock(HttpClient.class);
        var tokenResponse = response(200, "{\"access_token\":\"secret-token\",\"expires_in\":7200}");
        when(http.<byte[]>send(any(HttpRequest.class), any()))
                .thenReturn(tokenResponse)
                .thenThrow(new IOException("https://api.weixin.qq.com/xpay/query_order?access_token=secret-token"));
        var client = new WechatVirtualSandboxClient(Clock.fixed(NOW, ZoneOffset.UTC), json, http);

        var error = assertThrows(ApiException.class, () -> client.query(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, PAYMENT_ID));
        assertEquals(502, error.status);
        assertFalse(error.getMessage().contains("secret-token"));
        assertFalse(error.getMessage().contains("https://"));
        assertNull(error.getCause());
    }

    @Test void signsExactProductionCoinBodiesWithAppAndFreshUserKeys() throws Exception {
        String sessionKey = "9hAb/NEYUlkaMBEsmFgzig==";
        String userIp = "203.0.113.5";
        HttpClient http = mock(HttpClient.class);
        var token = response(200, "{\"access_token\":\"fixture-token\",\"expires_in\":7200}");
        var result = response(200, "{\"errcode\":0}");
        when(http.<byte[]>send(any(HttpRequest.class), any())).thenReturn(token, result, result, result);
        var client = new WechatVirtualSandboxClient(Clock.fixed(NOW, ZoneOffset.UTC), json, http);
        client.queryCoinBalance(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, sessionKey, userIp);
        client.debitCoins(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, sessionKey, userIp, PAYMENT_ID, 68);
        client.cancelCoinDebit(APP_ID, APP_SECRET, APP_KEY, OPEN_ID, sessionKey, userIp, PAYMENT_ID, "fixture-refund", 14);

        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(4)).send(requests.capture(), any());
        var balance = requests.getAllValues().get(1);
        var debit = requests.getAllValues().get(2);
        var cancel = requests.getAllValues().get(3);
        assertEquals("/xpay/query_user_balance", balance.uri().getPath());
        assertEquals("/xpay/currency_pay", debit.uri().getPath());
        assertEquals("/xpay/cancel_currency_pay", cancel.uri().getPath());
        for (HttpRequest request : java.util.List.of(balance, debit, cancel)) {
            String body = readBody(request);
            assertFalse(body.contains(sessionKey));
            assertFalse(request.uri().toString().contains(sessionKey));
            var data = json.readTree(body);
            assertEquals(OPEN_ID, data.path("openid").asText());
            assertEquals(userIp, data.path("user_ip").asText());
            assertEquals(0, data.path("env").asInt(-1));
            assertEquals("access_token=fixture-token&pay_sig=" + WechatVirtualSandboxClient.hmac(APP_KEY, request.uri().getPath() + "&" + body)
                + "&signature=" + WechatVirtualSandboxClient.hmac(sessionKey, body), request.uri().getRawQuery());
        }
        assertEquals(68, json.readTree(readBody(debit)).path("amount").asInt());
        var cancelBody = json.readTree(readBody(cancel));
        assertEquals(14, cancelBody.path("amount").asInt());
        assertEquals(PAYMENT_ID, cancelBody.path("pay_order_id").asText());
        assertEquals("fixture-refund", cancelBody.path("order_id").asText());
    }

    @Test void matchesWechatPublishedSignatureExamples() {
        String body = "{\"openid\": \"xxx\", \"user_ip\": \"127.0.0.1\", \"env\": 0}";
        assertEquals("c37809f27c6d7fd1837ad2500a04512b66b34fd793a39a385fade56dca89a4b5",
                WechatVirtualSandboxClient.hmac("12345", "/xpay/query_user_balance&" + body));
        assertEquals("089d9e8dc5d308977360c4b79ec600a93d736802802a807d634192328032f6c7",
                WechatVirtualSandboxClient.hmac("9hAb/NEYUlkaMBEsmFgzig==", body));
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<byte[]> response(int status, String body) {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        return response;
    }

    private static String readBody(HttpRequest request) throws Exception {
        var completion = new CompletableFuture<String>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

            @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }

            @Override public void onNext(ByteBuffer buffer) {
                byte[] next = new byte[buffer.remaining()];
                buffer.get(next);
                bytes.writeBytes(next);
            }

            @Override public void onError(Throwable error) { completion.completeExceptionally(error); }

            @Override public void onComplete() { completion.complete(bytes.toString(StandardCharsets.UTF_8)); }
        });
        return completion.get(1, TimeUnit.SECONDS);
    }
}
