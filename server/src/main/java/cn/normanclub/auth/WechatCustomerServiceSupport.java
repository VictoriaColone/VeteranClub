package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import cn.normanclub.security.AbuseService;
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
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Resolves H5 handoff entry points to the WeChat Mini Program "君茂竞技" customer service page
 * (pages/flow/index?kind=help -> native <button open-type="contact">): fresh single-user Mini Program
 * URL Link for mobile H5 handoff and cached Mini Program QR code (wxacode) once formally released.
 */
@Component
public class WechatCustomerServiceSupport {
    public static final String MINI_PROGRAM_NAME = "君茂竞技";
    private static final String API = "https://api.weixin.qq.com";
    private static final URI STABLE_TOKEN_URI = URI.create(API + "/cgi-bin/stable_token");
    private static final Duration CACHE_TTL = Duration.ofHours(6);
    private static final Duration NEGATIVE_TTL = Duration.ofMinutes(5);

    public record QrImage(byte[] bytes, MediaType contentType) {}
    private record CachedQr(QrImage qr, Instant refreshAfter) {}
    private record CachedToken(String token, Instant expiresAt) {}

    private final WechatLoginConfig config;
    private final AbuseService abuse;
    private final JsonMapper json;
    private final Clock clock;
    private final HttpClient http;

    private CachedToken miniToken;
    private CachedQr cachedQr;

    @Autowired
    public WechatCustomerServiceSupport(WechatLoginConfig config, AbuseService abuse, JsonMapper json, Clock clock) {
        this(config, abuse, json, clock, HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build());
    }

    WechatCustomerServiceSupport(WechatLoginConfig config, AbuseService abuse, JsonMapper json, Clock clock, HttpClient http) {
        this.config = config;
        this.abuse = abuse;
        this.json = json;
        this.clock = clock;
        this.http = http;
    }

    public Map<String, Object> info(String ip) {
        abuse.limit("wechat-customer-service-ip", ip, 30, 60_000);
        QrImage qr = resolveMiniQr();
        String miniUrlLink = generateMiniUrlLink();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", MINI_PROGRAM_NAME);
        if (miniUrlLink != null) out.put("miniUrlLink", miniUrlLink);
        out.put("qrCodeAvailable", qr != null);
        return out;
    }

    public QrImage qrCode(String ip) {
        abuse.limit("wechat-customer-service-qr-ip", ip, 30, 60_000);
        QrImage qr = resolveMiniQr();
        if (qr == null) {
            throw new ApiException(404, "小程序客服码暂不可用");
        }
        return qr;
    }

    private synchronized QrImage resolveMiniQr() {
        if (!config.mini.enabled()) return null;
        Instant now = clock.instant();
        if (cachedQr != null && now.isBefore(cachedQr.refreshAfter())) {
            return cachedQr.qr();
        }
        String token = stableToken();
        QrImage qr = token == null ? null : fetchMiniWxaCode(token);
        if (qr == null && cachedQr != null) qr = cachedQr.qr();
        cachedQr = new CachedQr(qr, now.plus(qr != null ? CACHE_TTL : NEGATIVE_TTL));
        return qr;
    }

    private QrImage fetchMiniWxaCode(String token) {
        URI uri = URI.create(API + "/wxa/getwxacodeunlimit?access_token=" + URLEncoder.encode(token, StandardCharsets.UTF_8));
        String body = "{\"scene\":\"help\",\"page\":\"pages/flow/index\",\"check_path\":false,\"width\":320}";
        try {
            var req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
            var res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            byte[] bytes = res.body();
            if (res.statusCode() != 200 || bytes == null || bytes.length < 64 || bytes.length > 256 * 1024) return null;
            if ((bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8) {
                return new QrImage(bytes, MediaType.IMAGE_JPEG);
            }
            if ((bytes[0] & 0xff) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47) {
                return new QrImage(bytes, MediaType.IMAGE_PNG);
            }
            // Non-image response is a JSON error object from WeChat (e.g. token expired or no online release yet).
            if (bytes.length <= 4096) {
                JsonNode errNode = json.readTree(bytes);
                if (isTokenRejected(errNode.path("errcode").asInt(0))) {
                    invalidateMiniToken(token);
                }
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | JacksonException e) {
            return null;
        }
    }

    private String generateMiniUrlLink() {
        if (!config.mini.enabled()) return null;
        String token = stableToken();
        if (token == null) return null;
        String body = "{\"path\":\"pages/flow/index\",\"query\":\"kind=help\",\"expire_type\":1,\"expire_interval\":1}";
        URI uri = URI.create(API + "/wxa/generate_urllink?access_token=" + URLEncoder.encode(token, StandardCharsets.UTF_8));
        JsonNode res = postJson(uri, body);
        if (res != null) {
            int err = res.path("errcode").asInt(0);
            if (isTokenRejected(err)) {
                invalidateMiniToken(token);
            }
            String link = res.path("url_link").asText("");
            if (err == 0 && link.matches("https://wxaurl\\.cn/[A-Za-z0-9_-]{4,64}")) {
                return link;
            }
        }
        return null;
    }

    private synchronized String stableToken() {
        if (!config.mini.enabled()) return null;
        Instant now = clock.instant();
        if (miniToken != null && now.isBefore(miniToken.expiresAt())) return miniToken.token();
        String body = json.writeValueAsString(json.createObjectNode()
            .put("grant_type", "client_credential")
            .put("appid", config.mini.id())
            .put("secret", config.mini.secret())
            .put("force_refresh", false));
        JsonNode payload = postJson(STABLE_TOKEN_URI, body);
        if (payload == null || payload.path("errcode").asInt(0) != 0) return null;
        String token = payload.path("access_token").asText("");
        long seconds = Math.min(7200, payload.path("expires_in").asLong(0));
        if (token.isBlank() || token.length() > 2048 || seconds <= 0) return null;
        miniToken = new CachedToken(token, now.plusSeconds(seconds - Math.min(60, seconds / 10)));
        return token;
    }

    private static boolean isTokenRejected(int err) {
        return err == 40001 || err == 40014 || err == 42001;
    }

    private synchronized void invalidateMiniToken(String rejected) {
        if (miniToken != null && rejected.equals(miniToken.token())) miniToken = null;
    }

    private JsonNode postJson(URI uri, String body) {
        try {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200 || response.body().length > 65_536) return null;
            return json.readTree(response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | JacksonException e) {
            return null;
        }
    }
}
