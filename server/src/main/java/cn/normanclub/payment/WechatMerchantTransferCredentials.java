package cn.normanclub.payment;

import cn.normanclub.config.ClubConfig;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.core.env.Environment;

record WechatMerchantTransferCredentials(String merchantId, String appId, String serial, String privateKeyPath,
                                         String publicKeyPath, String publicKeyId, String apiKey, String origin) {
    static final String PREFIX = "club.wechat-transfer.";

    static WechatMerchantTransferCredentials load(Environment env, ClubConfig club) {
        String appId = value(env, "app-id");
        String loginApp = env.getProperty("club.wechat-login.mini-app-id", "").trim();
        if (club.development || !club.cookieSecure || !env.getProperty("club.wechat-login.mini-enabled", Boolean.class, false)
            || !appId.matches("wx[0-9a-fA-F]{16}") || !appId.equals(loginApp)) {
            throw new IllegalStateException("正式微信转账要求 HTTPS 生产环境和专用商户已绑定的小程序 AppID");
        }
        String merchantId = value(env, "merchant-id");
        String serial = value(env, "serial");
        String publicKeyId = value(env, "public-key-id");
        if (!merchantId.matches("[0-9]{6,20}") || !serial.matches("[A-Fa-f0-9]{20,64}")
            || !publicKeyId.matches("PUB_KEY_ID_[0-9]+")) {
            throw new IllegalStateException("微信转账专用商户号、证书序列号或微信支付公钥 ID 无效");
        }
        String origin = value(env, "origin");
        if (!club.allowedOrigins.contains(origin)) throw new IllegalStateException("微信转账通知来源须列入 HTTPS 用户站点");
        URI site = URI.create(origin);
        if (!"https".equals(site.getScheme()) || site.getPort() != -1 || site.getHost() == null
            || site.getRawUserInfo() != null || site.getRawQuery() != null || site.getRawFragment() != null
            || !site.getRawPath().isEmpty()) {
            throw new IllegalStateException("微信转账通知来源须为标准 HTTPS 域名");
        }
        String privateKeyPath = file(env, "private-key-path", 16_384).toString();
        String publicKeyPath = file(env, "public-key-path", 16_384).toString();
        String apiKey = readApiKey(file(env, "api-key-file", 1024));
        return new WechatMerchantTransferCredentials(merchantId, appId, serial, privateKeyPath,
            publicKeyPath, publicKeyId, apiKey, origin);
    }

    private static Path file(Environment env, String key, int maxBytes) {
        try {
            Path path = Path.of(value(env, key));
            if (path.isAbsolute() && Files.isRegularFile(path) && Files.isReadable(path)
                && Files.size(path) <= maxBytes) return path;
        } catch (IOException | IllegalArgumentException ex) {
            // Configuration errors must not include paths or key contents.
        }
        throw new IllegalStateException("微信转账专用凭据文件无效：" + key);
    }

    private static String readApiKey(Path path) {
        try {
            String key = Files.readString(path).strip();
            if (key.getBytes(StandardCharsets.UTF_8).length == 32) return key;
        } catch (IOException ex) {
            // Do not leak the configured file location.
        }
        throw new IllegalStateException("微信转账专用 APIv3 密钥无效");
    }

    private static String value(Environment env, String key) { return env.getProperty(PREFIX + key, "").trim(); }

    @Override public String toString() { return "WechatMerchantTransferCredentials[redacted]"; }
}
