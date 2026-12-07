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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Resolves H5/Mini-Program entry points for the WeChat Service Account "君茂竞技" (gh_6f722840e5c5):
 * direct WeChat H5 profile URL when __biz is configured or discoverable, fresh single-user Mini Program
 * URL Link for mobile H5 handoff, and cached official service-account QR image for desktop/fallback scan.
 */
@Component
public class WechatCustomerServiceSupport {
    public static final String OFFICIAL_ACCOUNT_NAME = "君茂竞技";
    public static final String OFFICIAL_ACCOUNT_ID = "gh_6f722840e5c5";
    private static final String API = "https://api.weixin.qq.com";
    private static final URI STABLE_TOKEN_URI = URI.create(API + "/cgi-bin/stable_token");
    private static final URI PUBLIC_QR_URI = URI.create("https://open.weixin.qq.com/qr/code?username=" + OFFICIAL_ACCOUNT_ID);
    private static final Pattern BIZ_PATTERN = Pattern.compile("[?&]__biz=([A-Za-z0-9+/=]{8,32}(?:%3[Dd]){0,2})");
    private static final Duration CACHE_TTL = Duration.ofHours(6);
    private static final Duration NEGATIVE_TTL = Duration.ofMinutes(5);

    public record QrImage(byte[] bytes, MediaType contentType) {}
    private record CachedAccountAssets(String biz, QrImage qr, Instant refreshAfter) {}
    private record CachedToken(String token, Instant expiresAt) {}

    private final WechatLoginConfig config;
    private final AbuseService abuse;
    private final JsonMapper json;
    private final Clock clock;
    private final HttpClient http;

    private CachedToken h5Token;
    private CachedToken miniToken;
    private CachedAccountAssets cachedAssets;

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
        CachedAccountAssets assets = resolveAccountAssets();
        String biz = !config.h5Biz.isEmpty() ? config.h5Biz : (assets == null ? null : assets.biz());
        String profileUrl = biz == null ? null
            : "https://mp.weixin.qq.com/mp/profile_ext?action=home&__biz=" + biz + "#wechat_redirect";
        String miniUrlLink = generateMiniUrlLink();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", OFFICIAL_ACCOUNT_NAME);
        out.put("originalId", OFFICIAL_ACCOUNT_ID);
        if (profileUrl != null) out.put("profileUrl", profileUrl);
        if (miniUrlLink != null) out.put("miniUrlLink", miniUrlLink);
        out.put("qrCodeAvailable", assets != null && assets.qr() != null);
        return out;
    }

    public QrImage qrCode(String ip) {
        abuse.limit("wechat-customer-service-qr-ip", ip, 30, 60_000);
        CachedAccountAssets assets = resolveAccountAssets();
        if (assets == null || assets.qr() == null) {
            throw new ApiException(404, "服务号二维码暂不可用");
        }
        return assets.qr();
    }

    private synchronized CachedAccountAssets resolveAccountAssets() {
        if (!config.h5.enabled()) return null;
        Instant now = clock.instant();
        if (cachedAssets != null && now.isBefore(cachedAssets.refreshAfter())) {
            return cachedAssets;
        }
        String token = stableToken(config.h5, true);
        String biz = !config.h5Biz.isEmpty() ? config.h5Biz : (token == null ? null : discoverBiz(token));
        if (biz == null && cachedAssets != null) biz = cachedAssets.biz();
        QrImage qr = token == null ? null : fetchOfficialQr(token);
        if (qr == null) qr = fetchImageUri(PUBLIC_QR_URI);
        if (qr == null && cachedAssets != null) qr = cachedAssets.qr();
        Duration ttl = qr != null ? CACHE_TTL : NEGATIVE_TTL;
        cachedAssets = new CachedAccountAssets(biz, qr, now.plus(ttl));
        return cachedAssets;
    }

    private String discoverBiz(String token) {
        String encoded = URLEncoder.encode(token, StandardCharsets.UTF_8);
        String[][] probes = {
            {"/cgi-bin/freepublish/batchget?access_token=", "{\"offset\":0,\"count\":1,\"no_content\":1}"},
            {"/cgi-bin/draft/batchget?access_token=", "{\"offset\":0,\"count\":1,\"no_content\":1}"},
            {"/cgi-bin/material/batchget_material?access_token=", "{\"type\":\"news\",\"offset\":0,\"count\":1}"}
        };
        for (String[] probe : probes) {
            JsonNode res = postJson(URI.create(API + probe[0] + encoded), probe[1]);
            if (res == null) continue;
            int err = res.path("errcode").asInt(0);
            if (isTokenRejected(err)) {
                invalidateToken(token, true);
                return null;
            }
            if (err != 0) continue;
            Matcher m = BIZ_PATTERN.matcher(res.toString());
            if (m.find()) {
                String candidate = m.group(1).replace("%3D", "=").replace("%3d", "=");
                if (candidate.matches("[A-Za-z0-9+/=]{8,32}")) return candidate;
            }
        }
        return null;
    }

    private QrImage fetchOfficialQr(String token) {
        String encoded = URLEncoder.encode(token, StandardCharsets.UTF_8);
        String body = "{\"action_name\":\"QR_LIMIT_STR_SCENE\",\"action_info\":{\"scene\":{\"scene_str\":\"junmao_customer_service\"}}}";
        JsonNode created = postJson(URI.create(API + "/cgi-bin/qrcode/create?access_token=" + encoded), body);
        if (created == null) return null;
        int err = created.path("errcode").asInt(0);
        if (isTokenRejected(err)) {
            invalidateToken(token, true);
            return null;
        }
        if (err != 0) return null;
        String ticket = created.path("ticket").asText("");
        if (ticket.isBlank() || ticket.length() > 512) return null;
        URI showUri = URI.create("https://mp.weixin.qq.com/cgi-bin/showqrcode?ticket="
            + URLEncoder.encode(ticket, StandardCharsets.UTF_8));
        return fetchImageUri(showUri);
    }

    private QrImage fetchImageUri(URI uri) {
        try {
            var res = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
            byte[] bytes = res.body();
            if (res.statusCode() != 200 || bytes == null || bytes.length < 64 || bytes.length > 256 * 1024) return null;
            if ((bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8) {
                return new QrImage(bytes, MediaType.IMAGE_JPEG);
            }
            if ((bytes[0] & 0xff) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47) {
                return new QrImage(bytes, MediaType.IMAGE_PNG);
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    private String generateMiniUrlLink() {
        if (!config.mini.enabled()) return null;
        String token = stableToken(config.mini, false);
        if (token == null) return null;
        String body = "{\"path\":\"pages/flow/index\",\"query\":\"kind=help\",\"expire_type\":1,\"expire_interval\":1}";
        URI uri = URI.create(API + "/wxa/generate_urllink?access_token=" + URLEncoder.encode(token, StandardCharsets.UTF_8));
        JsonNode res = postJson(uri, body);
        if (res != null) {
            int err = res.path("errcode").asInt(0);
            if (isTokenRejected(err)) {
                invalidateToken(token, false);
            }
            String link = res.path("url_link").asText("");
            if (err == 0 && link.matches("https://wxaurl\\.cn/[A-Za-z0-9_-]{4,64}")) {
                return link;
            }
        }
        return null;
    }

    private synchronized String stableToken(WechatLoginConfig.App app, boolean isH5) {
        if (!app.enabled()) return null;
        Instant now = clock.instant();
        CachedToken current = isH5 ? h5Token : miniToken;
        if (current != null && now.isBefore(current.expiresAt())) return current.token();
        String body = json.writeValueAsString(json.createObjectNode()
            .put("grant_type", "client_credential")
            .put("appid", app.id())
            .put("secret", app.secret())
            .put("force_refresh", false));
        JsonNode payload = postJson(STABLE_TOKEN_URI, body);
        if (payload == null || payload.path("errcode").asInt(0) != 0) return null;
        String token = payload.path("access_token").asText("");
        long seconds = Math.min(7200, payload.path("expires_in").asLong(0));
        if (token.isBlank() || token.length() > 2048 || seconds <= 0) return null;
        CachedToken fresh = new CachedToken(token, now.plusSeconds(seconds - Math.min(60, seconds / 10)));
        if (isH5) h5Token = fresh;
        else miniToken = fresh;
        return token;
    }

    private static boolean isTokenRejected(int err) {
        return err == 40001 || err == 40014 || err == 42001;
    }

    private synchronized void invalidateToken(String rejected, boolean isH5) {
        if (isH5) {
            if (h5Token != null && rejected.equals(h5Token.token())) h5Token = null;
        } else if (miniToken != null && rejected.equals(miniToken.token())) {
            miniToken = null;
        }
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
