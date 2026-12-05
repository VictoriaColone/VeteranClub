package cn.normanclub.auth;

import cn.normanclub.config.ClubConfig;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;

class ConfiguredSmsSenderTest {
    @Test void pnvsUsesComplimentaryTemplatesForEachSupportedPurpose() {
        Map<String, String> templates = Map.of("login", "100001", "register", "100001",
            "reset", "100003", "close", "100005", "bind-wechat", "100005");
        templates.forEach((purpose, template) -> {
            var sms = ConfiguredSmsSender.pnvsRequest("test-sign", "13900000001", "001234", purpose);
            assertEquals("86", sms.getCountryCode());
            assertEquals("13900000001", sms.getPhoneNumber());
            assertEquals("test-sign", sms.getSignName());
            assertEquals(template, sms.getTemplateCode());
            assertEquals("{\"code\":\"001234\",\"min\":\"5\"}", sms.getTemplateParam());
            assertEquals(300L, sms.getValidTime());
            assertEquals(6L, sms.getCodeLength());
            assertFalse(sms.getReturnVerifyCode());
        });
        assertThrows(IllegalArgumentException.class,
            () -> ConfiguredSmsSender.pnvsRequest("test-sign", "13900000001", "001234", "unknown"));
    }

    @Test void pnvsNeedsItsSignAndClassicSmsStillRequiresAnApprovedTemplate() {
        var env = new MockEnvironment()
            .withProperty("club.allowed-origins", "https://example.test")
            .withProperty("club.encryption-key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            .withProperty("club.hash-key", "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=")
            .withProperty("club.sms-provider", "aliyun-pnvs");
        assertFalse(new ClubConfig(env).smsEnabled());
        env.setProperty("club.sms-sign", "test-sign");
        assertTrue(new ClubConfig(env).smsEnabled());
        env.setProperty("club.sms-provider", "aliyun");
        assertFalse(new ClubConfig(env).smsEnabled());
        env.setProperty("club.sms-template", "SMS_TEST");
        assertTrue(new ClubConfig(env).smsEnabled());
    }
}
