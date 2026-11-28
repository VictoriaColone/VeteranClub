package cn.normanclub.payment;

import cn.normanclub.config.ClubConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
class WechatVirtualSandboxConfig {
    final boolean enabled;
    final String appId;
    final String appSecret;
    final String offerId;
    final String appKey;
    final Map<String, String> goodsByProduct;

    WechatVirtualSandboxConfig(Environment env, ClubConfig club) {
        enabled = env.getProperty("club.wechat-virtual-sandbox.enabled", Boolean.class, false);
        if (!enabled) {
            appId = appSecret = offerId = appKey = "";
            goodsByProduct = Map.of();
            return;
        }
        if (!club.development || !env.getProperty("club.wechat-login.mini-enabled", Boolean.class, false)) {
            throw new IllegalStateException("微信虚拟支付沙箱要求开发环境和小程序微信登录");
        }
        appId = env.getProperty("club.wechat-login.mini-app-id", "").trim();
        offerId = env.getProperty("club.wechat-virtual-sandbox.offer-id", "").trim();
        if (!appId.matches("wx[0-9a-fA-F]{16}") || !offerId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalStateException("微信虚拟支付沙箱缺少有效的小程序 AppID 或 OfferID");
        }
        appSecret = secretFile(env, "club.wechat-login.mini-app-secret-file");
        appKey = secretFile(env, "club.wechat-virtual-sandbox.app-key-file");
        goodsByProduct = goods(env.getProperty("club.wechat-virtual-sandbox.goods", ""));
    }

    private static String secretFile(Environment env, String property) {
        String path = env.getProperty(property, "").trim();
        if (!path.isEmpty()) {
            try {
                String value = Files.readString(Path.of(path)).strip();
                if (value.matches("[\\x21-\\x7e]{16,128}")) return value;
            } catch (IOException | IllegalArgumentException ignored) {
                // Keep credential paths and values out of startup error messages.
            }
        }
        throw new IllegalStateException("微信虚拟支付沙箱凭据文件缺失或内容无效：" + property);
    }

    private static Map<String, String> goods(String value) {
        var entries = new LinkedHashMap<String, String>();
        for (String mapping : value.split(",", -1)) {
            String[] pair = mapping.trim().split("=", -1);
            if (pair.length != 2 || !pair[0].matches("[A-Za-z0-9_-]{1,48}")
                    || !pair[1].matches("[A-Za-z0-9_-]{1,64}") || entries.putIfAbsent(pair[0], pair[1]) != null) {
                throw new IllegalStateException("微信虚拟支付沙箱需要有效的平台商品到沙箱道具映射");
            }
        }
        return Map.copyOf(entries);
    }
}
