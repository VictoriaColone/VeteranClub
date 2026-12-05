package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
final class WechatVirtualPushConfig {
    private final WechatVirtualPushCodec codec;

    WechatVirtualPushConfig(Environment env, Clock clock, JsonMapper json) {
        String tokenFile = env.getProperty("club.wechat-virtual.push-token-file", "").strip();
        String aesKeyFile = env.getProperty("club.wechat-virtual.push-aes-key-file", "").strip();
        if (tokenFile.isEmpty() && aesKeyFile.isEmpty()
                && !env.getProperty("club.wechat-virtual.enabled", Boolean.class, false)) {
            codec = null;
        } else {
            codec = new WechatVirtualPushCodec(secret(tokenFile), secret(aesKeyFile), clock, json);
        }
    }

    WechatVirtualPushCodec codec() {
        if (codec == null) throw new ApiException(503, "微信虚拟支付推送尚未配置");
        return codec;
    }

    private static String secret(String filename) {
        try {
            if (!filename.isEmpty()) {
                Path file = Path.of(filename);
                if (file.isAbsolute() && Files.isRegularFile(file) && Files.size(file) <= 256) {
                    return Files.readString(file).strip();
                }
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // Startup errors must not print the configured paths or credential values.
        }
        throw new IllegalStateException("微信虚拟支付推送凭据文件缺失或无效");
    }
}
