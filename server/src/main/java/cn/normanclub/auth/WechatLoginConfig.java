package cn.normanclub.auth;

import cn.normanclub.config.ClubConfig;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
class WechatLoginConfig {
    static final String CALLBACK_PATH = "/v1/auth/wechat/h5/callback";
    static final String PUBLIC_CALLBACK_PATH = "/api" + CALLBACK_PATH;
    private static final String PREFIX = "club.wechat-login.";

    record App(boolean enabled, String id, String secret) {
        @Override public String toString() { return "WechatLoginApp[enabled=" + enabled + "]"; }
    }

    final App mini;
    final App miniPhone;
    final App h5;
    final String h5Origin;
    final String h5Biz;

    WechatLoginConfig(Environment env, ClubConfig club) {
        boolean miniEnabled = env.getProperty(PREFIX + "mini-enabled", Boolean.class, false);
        boolean phoneEnabled = env.getProperty("club.phone-login.mini-enabled", Boolean.class, false);
        App miniCredentials = app(env, "mini", miniEnabled || phoneEnabled);
        mini = new App(miniEnabled, miniCredentials.id(), miniCredentials.secret());
        miniPhone = new App(phoneEnabled, miniCredentials.id(), miniCredentials.secret());
        h5 = app(env, "h5", env.getProperty(PREFIX + "h5-enabled", Boolean.class, false));
        h5Origin = env.getProperty(PREFIX + "h5-origin", "").trim();
        h5Biz = env.getProperty(PREFIX + "h5-biz", "").trim();
        if (!h5Biz.isEmpty() && !h5Biz.matches("[A-Za-z0-9+/=]{8,32}")) {
            throw new IllegalStateException("微信服务号 __biz 格式无效");
        }
        if (h5.enabled() && (!club.cookieSecure || !club.allowedOrigins.contains(h5Origin)
                || !"https".equals(URI.create(h5Origin).getScheme()))) {
            throw new IllegalStateException("微信网页登录要求安全 Cookie 和已列入 ALLOWED_ORIGINS 的 HTTPS 用户站点");
        }
    }

    private App app(Environment env, String channel, boolean enabled) {
        String id = env.getProperty(PREFIX + channel + "-app-id", "").trim();
        String secret = enabled ? readSecret(env.getProperty(PREFIX + channel + "-app-secret-file", "")) : "";
        if (enabled && (!id.matches("wx[0-9a-fA-F]{16}") || !secret.matches("[A-Za-z0-9]{32}"))) {
            throw new IllegalStateException("微信登录 " + channel + " 渠道需要配置有效的 AppID 和 AppSecret");
        }
        return new App(enabled, id, secret);
    }

    private String readSecret(String file) {
        try {
            if (!file.isBlank()) {
                Path path = Path.of(file);
                if (Files.isRegularFile(path) && Files.size(path) <= 1024) return Files.readString(path).strip();
            }
        } catch (IOException | InvalidPathException e) {
            // Configuration errors do not include the file name or its contents.
        }
        return "";
    }
}
