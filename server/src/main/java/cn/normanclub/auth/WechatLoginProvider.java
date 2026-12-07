package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static cn.normanclub.common.ApiException.require;

@Component
class WechatLoginProvider {
    record MiniSession(String openId, String sessionKey) {
        @Override public String toString() { return "WechatMiniSession"; }
    }
    record H5User(String openId, String nickname, byte[] avatar) {
        @Override public String toString() { return "WechatH5User"; }
    }
    private static final String API = "https://api.weixin.qq.com";
    private static final Set<String> AVATAR_HOSTS = Set.of("thirdwx.qlogo.cn", "wx.qlogo.cn");
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final WechatLoginConfig config;
    private final JsonMapper json;

    WechatLoginProvider(WechatLoginConfig config, JsonMapper json) {
        this.config = config;
        this.json = json;
    }

    MiniSession miniProgram(String code) {
        JsonNode data = exchange(config.mini, "/sns/jscode2session", "js_code", code);
        String sessionKey = data.path("session_key").asText("");
        try {
            require(sessionKey.length() <= 32 && Base64.getDecoder().decode(sessionKey).length == 16,
                503, "微信登录返回无效");
        } catch (IllegalArgumentException e) {
            throw new ApiException(503, "微信登录返回无效");
        }
        return new MiniSession(openId(data), sessionKey);
    }

    String h5(String code) {
        JsonNode data = exchange(config.h5, "/sns/oauth2/access_token", "code", code);
        require("snsapi_base".equals(data.path("scope").asText("")), 503, "微信登录返回无效");
        return openId(data);
    }

    H5User h5Bind(String code) {
        JsonNode data = exchange(config.h5, "/sns/oauth2/access_token", "code", code);
        String scope = data.path("scope").asText("");
        require("snsapi_userinfo".equals(scope) || "snsapi_base".equals(scope), 503, "微信登录返回无效");
        String openId = openId(data);
        String token = data.path("access_token").asText("");
        if (!"snsapi_userinfo".equals(scope) || token.isBlank()) return new H5User(openId, null, null);
        return fetchH5UserInfo(openId, token);
    }

    private H5User fetchH5UserInfo(String openId, String accessToken) {
        try {
            URI uri = URI.create(API + "/sns/userinfo?access_token=" + URLEncoder.encode(accessToken, StandardCharsets.UTF_8)
                + "&openid=" + URLEncoder.encode(openId, StandardCharsets.UTF_8) + "&lang=zh_CN");
            var response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200 || response.body().length > 16_384) return new H5User(openId, null, null);
            var info = json.readTree(response.body());
            if (info.has("errcode") && info.path("errcode").asInt(0) != 0) return new H5User(openId, null, null);
            String nickname = cleanNickname(info.path("nickname").asText(""));
            byte[] avatar = downloadAvatar(info.path("headimgurl").asText(""));
            return new H5User(openId, nickname, avatar);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new H5User(openId, null, null);
        } catch (IOException | JacksonException | IllegalArgumentException e) {
            return new H5User(openId, null, null);
        }
    }

    private String cleanNickname(String raw) {
        if (raw == null) return null;
        StringBuilder clean = new StringBuilder();
        raw.trim().codePoints().filter(cp -> !Character.isISOControl(cp)).limit(32).forEach(clean::appendCodePoint);
        String value = clean.toString().trim();
        return value.isEmpty() ? null : value;
    }

    private byte[] downloadAvatar(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return null;
        try {
            URI parsed = URI.create(rawUrl.trim());
            String scheme = parsed.getScheme();
            String host = parsed.getHost();
            if ((!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
                    || host == null || !AVATAR_HOSTS.contains(host.toLowerCase(java.util.Locale.ROOT))) {
                return null;
            }
            URI safe = new URI("https", null, host.toLowerCase(java.util.Locale.ROOT), -1,
                parsed.getRawPath(), parsed.getRawQuery(), null);
            var response = http.send(HttpRequest.newBuilder(safe).timeout(Duration.ofSeconds(4)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200 || response.body().length > 512 * 1024) return null;
            return AvatarImage.normalize(response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private String openId(JsonNode data) {
        String openId = data.path("openid").asText("");
        require(openId.matches("[A-Za-z0-9_-]{16,128}"), 503, "微信登录返回无效");
        return openId;
    }

    private JsonNode exchange(WechatLoginConfig.App app, String path, String codeParameter, String code) {
        require(app.enabled(), 503, "微信登录尚未开放");
        require(code != null && code.matches("[A-Za-z0-9_-]{1,256}"), 400, "微信登录凭证格式无效");
        URI uri = URI.create(API + path + "?appid=" + app.id() + "&secret=" + app.secret()
            + "&" + codeParameter + "=" + code + "&grant_type=authorization_code");
        try {
            var response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
            require(response.statusCode() == 200 && response.body().length <= 16_384, 503, "微信登录暂不可用");
            var data = json.readTree(response.body());
            if (data.has("errcode")) {
                int error = data.path("errcode").asInt(-1);
                if (error == 40029 || error == 40163 || error == 40226) {
                    throw new ApiException(401, "微信登录凭证已失效，请重新授权");
                }
                if (error == 45011) throw new ApiException(429, "微信登录操作过于频繁，请稍后再试");
                require(error == 0, 503, "微信登录暂不可用");
            }
            return data;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "微信登录暂不可用");
        } catch (IOException | JacksonException e) {
            throw new ApiException(503, "微信登录暂不可用");
        }
    }
}
