package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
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
    private static final String API = "https://api.weixin.qq.com";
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
