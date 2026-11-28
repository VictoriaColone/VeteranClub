package cn.normanclub.auth;

import cn.normanclub.config.ClubConfig;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
final class AliyunH5PhoneConfig implements H5PhoneLoginAvailability {
    private static final String PREFIX = "club.aliyun-phone-h5.";
    private final boolean enabled;
    final String origin;
    final String sceneCode;

    AliyunH5PhoneConfig(Environment environment, ClubConfig club) {
        enabled = environment.getProperty(PREFIX + "enabled", Boolean.class, false);
        origin = environment.getProperty(PREFIX + "origin", "").strip();
        sceneCode = environment.getProperty(PREFIX + "scene-code", "").strip();
        if (enabled && (!club.cookieSecure || !origin.startsWith("https://") || !club.allowedOrigins.contains(origin)
                || !sceneCode.matches("[A-Za-z0-9_-]{1,128}"))) {
            throw new IllegalStateException("H5 手机号登录需要安全 Cookie、允许的 HTTPS 用户站点和号码认证方案 Code");
        }
    }

    @Override public boolean enabled() { return enabled; }
}
