package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class WechatVirtualSandboxClient {
    private static final String API = "https://api.weixin.qq.com";
    private static final URI TOKEN_URI = URI.create(API + "/cgi-bin/stable_token");
    private static final String QUERY_PATH = "/xpay/query_order";
    private static final String START_ORDER_EXPORT_PATH = "/xpay/start_download_order";
    private static final String QUERY_ORDER_EXPORT_PATH = "/xpay/query_download_order";
    private static final String BALANCE_PATH = "/xpay/query_user_balance";
    private static final String DEBIT_PATH = "/xpay/currency_pay";
    private static final String CANCEL_DEBIT_PATH = "/xpay/cancel_currency_pay";
    private static final int PRODUCTION = 0;
    private static final int SANDBOX = 1;
    private static final int MAX_RESPONSE_BYTES = 32_768;
    private static final int MAX_ORDER_EXPORT_BYTES = 512 * 1024;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);

    private final Clock clock;
    private final JsonMapper json;
    private final HttpClient http;
    private CachedToken cachedToken;

    @Autowired
    public WechatVirtualSandboxClient(Clock clock, JsonMapper json) {
        this(clock, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    WechatVirtualSandboxClient(Clock clock, JsonMapper json, HttpClient http) {
        this.clock = clock;
        this.json = json;
        this.http = http;
    }

    public JsonNode query(String appId, String appSecret, String appKey, String openId, String paymentId) {
        if (appId == null || appId.isBlank() || appSecret == null || appSecret.isBlank()
                || appKey == null || appKey.isBlank()) {
            throw new ApiException(503, "微信虚拟支付沙箱配置不完整");
        }
        if (openId == null || openId.isBlank() || paymentId == null || paymentId.isBlank()) {
            throw new ApiException(400, "微信虚拟支付查单信息不完整");
        }
        return query(appId, appSecret, appKey, openId, paymentId, SANDBOX);
    }

    JsonNode queryProduction(String appId, String appSecret, String appKey, String openId, String orderId) {
        return query(appId, appSecret, appKey, openId, orderId, PRODUCTION);
    }

    JsonNode queryProductionByWechatId(String appId, String appSecret, String appKey, String openId, String wechatOrderId) {
        var body = json.createObjectNode().put("openid", openId).put("env", PRODUCTION).put("wx_order_id", wechatOrderId);
        return postXpay(QUERY_PATH, body, appId, appSecret, appKey);
    }

    JsonNode startOrderExport(String appId,String appSecret,String appKey,String openId,int beginDay,int endDay){
        var body=json.createObjectNode().put("begin_ds",beginDay).put("end_ds",endDay).put("order_type",1)
            .put("order_info",openId).put("env",PRODUCTION).put("pay_channel",1);
        return postXpay(START_ORDER_EXPORT_PATH,body,appId,appSecret,appKey);
    }

    JsonNode queryOrderExport(String appId,String appSecret,String appKey,String taskId){
        var body=json.createObjectNode().put("task_id",taskId).put("env",PRODUCTION);
        return postXpay(QUERY_ORDER_EXPORT_PATH,body,appId,appSecret,appKey);
    }

    byte[] downloadOrderExport(URI target){
        var request=HttpRequest.newBuilder(target).timeout(REQUEST_TIMEOUT).GET().build();
        var response=http.sendAsync(request,info->new BoundedOrderExport());
        try{
            var file=response.get(REQUEST_TIMEOUT.toMillis(),TimeUnit.MILLISECONDS);
            if(file.statusCode()!=200||!target.equals(file.uri()))throw unavailable();
            return file.body();
        }catch(InterruptedException error){
            response.cancel(true);
            Thread.currentThread().interrupt();
            throw unavailable();
        }catch(ExecutionException|TimeoutException error){
            response.cancel(true);
            throw unavailable();
        }
    }

    private static final class BoundedOrderExport implements HttpResponse.BodySubscriber<byte[]> {
        private final ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> body=new CompletableFuture<>();
        private Flow.Subscription subscription;

        @Override public CompletionStage<byte[]> getBody(){return body;}
        @Override public void onSubscribe(Flow.Subscription subscription){
            this.subscription=subscription;
            subscription.request(1);
        }
        @Override public void onNext(List<ByteBuffer> chunks){
            for(var chunk:chunks){
                if(chunk.remaining()>MAX_ORDER_EXPORT_BYTES-buffer.size()){
                    subscription.cancel();
                    body.completeExceptionally(unavailable());
                    return;
                }
                byte[] bytes=new byte[chunk.remaining()];
                chunk.get(bytes);
                buffer.writeBytes(bytes);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable ignored){body.completeExceptionally(unavailable());}
        @Override public void onComplete(){body.complete(buffer.toByteArray());}
    }

    private JsonNode query(String appId, String appSecret, String appKey, String openId, String orderId, int env) {
        var body = json.createObjectNode().put("openid", openId).put("env", env).put("order_id", orderId);
        return postXpay(QUERY_PATH, body, appId, appSecret, appKey);
    }

    JsonNode queryCoinBalance(String appId, String appSecret, String appKey, String openId, String sessionKey, String userIp) {
        var body = json.createObjectNode().put("openid", openId).put("env", PRODUCTION).put("user_ip", userIp);
        return postXpay(BALANCE_PATH, body, appId, appSecret, appKey, sessionKey);
    }

    JsonNode debitCoins(String appId, String appSecret, String appKey, String openId, String sessionKey, String userIp,
                        String debitId, int coins) {
        var body = json.createObjectNode().put("openid", openId).put("env", PRODUCTION).put("user_ip", userIp)
            .put("amount", coins).put("order_id", debitId);
        return postXpay(DEBIT_PATH, body, appId, appSecret, appKey, sessionKey);
    }

    JsonNode cancelCoinDebit(String appId, String appSecret, String appKey, String openId, String sessionKey,
                             String userIp, String debitId, String refundId, int coins) {
        var body = json.createObjectNode().put("openid", openId).put("env", PRODUCTION).put("user_ip", userIp)
            .put("pay_order_id", debitId).put("order_id", refundId).put("amount", coins);
        return postXpay(CANCEL_DEBIT_PATH, body, appId, appSecret, appKey, sessionKey);
    }

    private JsonNode postXpay(String path, JsonNode payload, String appId, String appSecret, String appKey) {
        return postXpay(path, payload, appId, appSecret, appKey, null);
    }

    private JsonNode postXpay(String path, JsonNode payload, String appId, String appSecret, String appKey, String sessionKey) {
        String body = json.writeValueAsString(payload);
        String token = accessToken(appId, appSecret);
        String query = "?access_token=" + URLEncoder.encode(token, StandardCharsets.UTF_8)
            + "&pay_sig=" + hmac(appKey, path + "&" + body);
        if (sessionKey != null) query += "&signature=" + hmac(sessionKey, body);
        URI uri = URI.create(API + path + query);
        return post(uri, body);
    }

    private synchronized String accessToken(String appId, String appSecret) {
        Instant now = clock.instant();
        String secretFingerprint = hmac(appSecret, "wechat-stable-token-cache");
        if (cachedToken != null && cachedToken.appId.equals(appId)
                && cachedToken.secretFingerprint.equals(secretFingerprint) && now.isBefore(cachedToken.expiresAt)) {
            return cachedToken.value;
        }

        String body = json.writeValueAsString(json.createObjectNode().put("grant_type", "client_credential")
                .put("appid", appId).put("secret", appSecret).put("force_refresh", false));
        JsonNode result = post(TOKEN_URI, body);
        String token = result.path("access_token").asText("");
        long seconds = Math.min(7_200, result.path("expires_in").asLong(0));
        if (result.path("errcode").asInt(0) != 0 || token.isBlank() || seconds <= 0) {
            throw new ApiException(502, "微信虚拟支付凭证获取失败");
        }
        long refreshMargin = Math.min(300, Math.max(1, seconds / 10));
        cachedToken = new CachedToken(appId, secretFingerprint, token, now.plusSeconds(seconds - refreshMargin));
        return token;
    }

    private JsonNode post(URI uri, String body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200 || response.body().length > MAX_RESPONSE_BYTES) throw unavailable();
            JsonNode result = json.readTree(response.body());
            if (result == null || !result.isObject()) throw unavailable();
            return result;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | JacksonException error) {
            // Transport and parser errors may contain the URI or response body.
            throw unavailable();
        }
    }

    private static ApiException unavailable() {
        return new ApiException(502, "微信虚拟支付服务暂不可用");
    }

    public static String hmac(String key, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("无法生成微信虚拟支付签名", error);
        }
    }

    private record CachedToken(String appId, String secretFingerprint, String value, Instant expiresAt) {}
}
