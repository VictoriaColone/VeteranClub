package cn.normanclub.payment;

import cn.normanclub.config.ClubConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
class WechatVirtualPaymentConfig {
    private static final String PREFIX = "club.wechat-virtual.";
    final boolean enabled;
    final boolean checkoutEnabled;
    final String appId;
    final String appSecret;
    final String offerId;
    final String appKey;

    WechatVirtualPaymentConfig(Environment env, ClubConfig club) {
        enabled = env.getProperty(PREFIX + "enabled", Boolean.class, false);
        checkoutEnabled = enabled && club.jobsEnabled
            && env.getProperty(PREFIX + "checkout-enabled", Boolean.class, true);
        if (!enabled) {
            appId = appSecret = offerId = appKey = "";
            return;
        }
        if (club.development || !club.cookieSecure || !env.getProperty("club.wechat-login.mini-enabled", Boolean.class, false)) {
            throw new IllegalStateException("正式微信虚拟支付要求 HTTPS 生产环境和小程序微信登录");
        }
        appId = env.getProperty("club.wechat-login.mini-app-id", "").trim();
        offerId = env.getProperty(PREFIX + "offer-id", "").trim();
        if (!appId.matches("wx[0-9a-fA-F]{16}") || !offerId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalStateException("正式微信虚拟支付缺少有效的小程序 AppID 或 OfferID");
        }
        appSecret = readSecret(env, "club.wechat-login.mini-app-secret-file", "[A-Za-z0-9]{32}");
        appKey = readSecret(env, PREFIX + "app-key-file", "[\\x21-\\x7e]{16,128}");
    }

    static String readSecret(Environment env, String property, String format) {
        String value = env.getProperty(property, "").trim();
        try {
            Path path = Path.of(value);
            if (path.isAbsolute() && Files.isRegularFile(path) && Files.size(path) <= 1024) {
                String secret = Files.readString(path).strip();
                if (secret.matches(format)) return secret;
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // Do not expose credential paths or contents through startup errors.
        }
        throw new IllegalStateException("正式微信虚拟支付的凭据文件缺失或无效：" + property);
    }

}
