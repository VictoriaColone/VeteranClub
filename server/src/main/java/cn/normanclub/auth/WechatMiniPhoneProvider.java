package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import cn.normanclub.security.Crypto;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static cn.normanclub.common.ApiException.require;

@Component
class WechatMiniPhoneProvider {
    private static final String API = "https://api.weixin.qq.com";
    private static final URI TOKEN_URI = URI.create(API + "/cgi-bin/stable_token");
    private static final String PHONE_API = API + "/wxa/business/getuserphonenumber?access_token=";
    private final WechatLoginConfig.App app;
    private final HttpClient http;
    private final JsonMapper json;
    private final Clock clock;
    private String cachedToken;
    private Instant expiresAt = Instant.EPOCH;

    @Autowired
    WechatMiniPhoneProvider(WechatLoginConfig config, JsonMapper json, Clock clock) {
        this(config.miniPhone, json, clock, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    WechatMiniPhoneProvider(WechatLoginConfig.App app, JsonMapper json, Clock clock, HttpClient http) {
        this.app = app;
        this.json = json;
        this.clock = clock;
        this.http = http;
    }

    boolean enabled() {
        return app.enabled();
    }

    String verifiedPhone(String code) {
        require(enabled(), 503, "小程序手机号登录尚未开放");
        require(code != null && code.matches("[A-Za-z0-9_-]{1,256}"), 400, "微信手机号凭证格式无效");
        String token = accessToken();
        URI uri = URI.create(PHONE_API + URLEncoder.encode(token, StandardCharsets.UTF_8));
        JsonNode payload = post(uri, json.writeValueAsString(json.createObjectNode().put("code", code)));
        int err = payload.path("errcode").asInt(-1);
        if (err == 40029 || err == 40163) throw new ApiException(401, "微信手机号凭证已失效，请重新授权");
        if (err == 45011) throw new ApiException(429, "微信手机号认证过于频繁，请稍后再试");
        if (err == 40001 || err == 40014 || err == 42001) invalidateToken(token);
        require(err == 0, 503, "微信手机号认证暂不可用");
        var info = payload.path("phone_info");
        var watermark = info.path("watermark");
        require(Crypto.equal(app.id(), watermark.path("appid").asText("")) && watermark.path("timestamp").asLong(0) > 0,
            401, "微信手机号凭证与当前小程序不匹配");
        require("86".equals(info.path("countryCode").asText("")), 400, "仅支持中国内地手机号");
        return AuthService.phone(info.path("purePhoneNumber").asText(""));
    }

    private synchronized String accessToken() {
        Instant now = clock.instant();
        if (cachedToken != null && now.isBefore(expiresAt)) return cachedToken;
        String body = json.writeValueAsString(json.createObjectNode().put("grant_type", "client_credential")
            .put("appid", app.id()).put("secret", app.secret()).put("force_refresh", false));
        JsonNode payload = post(TOKEN_URI, body);
        String token = payload.path("access_token").asText("");
        long seconds = Math.min(7200, payload.path("expires_in").asLong(0));
        require(payload.path("errcode").asInt(0) == 0 && !token.isBlank() && token.length() <= 2048 && seconds > 0,
            503, "微信手机号认证暂不可用");
        cachedToken = token;
        expiresAt = now.plusSeconds(seconds - Math.min(60, seconds / 10));
        return token;
    }

    private synchronized void invalidateToken(String rejected) {
        if (rejected.equals(cachedToken)) expiresAt = Instant.EPOCH;
    }

    private JsonNode post(URI uri, String body) {
        try {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            require(response.statusCode() == 200 && response.body().length <= 16_384, 503, "微信手机号认证暂不可用");
            var payload = json.readTree(response.body());
            require(payload != null && payload.isObject(), 503, "微信手机号认证暂不可用");
            return payload;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "微信手机号认证暂不可用");
        } catch (IOException | JacksonException e) {
            throw new ApiException(503, "微信手机号认证暂不可用");
        }
    }
}
