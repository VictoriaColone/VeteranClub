package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import com.aliyun.dypnsapi20170525.models.SendSmsVerifyCodeRequest;
import com.aliyun.dysmsapi20170525.models.SendSmsRequest;
import com.aliyun.teaopenapi.models.Config;
import com.aliyun.teautil.models.RuntimeOptions;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import org.springframework.stereotype.Component;

@Component
public class ConfiguredSmsSender implements SmsSender {
    private final ClubConfig config;
    private final Clock clock;

    public ConfiguredSmsSender(ClubConfig config, Clock clock) {
        this.config = config;
        this.clock = clock;
    }

    @Override
    public void send(String phone, String code, String purpose) {
        if (!config.smsEnabled()) throw new ApiException(503, "短信服务尚未配置，请联系管理员");
        if (config.smsProvider.equals("outbox")) {
            writeOutbox(phone, code);
            return;
        }
        try {
            var options = new Config().setCredential(new com.aliyun.credentials.Client())
                .setProtocol("https").setConnectTimeout(3000).setReadTimeout(5000);
            var runtime = new RuntimeOptions().setAutoretry(false).setMaxAttempts(1);
            boolean accepted;
            if (config.smsProvider.equals("aliyun-pnvs")) {
                var client = new com.aliyun.dypnsapi20170525.Client(options.setEndpoint("dypnsapi.aliyuncs.com"));
                var body = client.sendSmsVerifyCodeWithOptions(pnvsRequest(config.smsSign, phone, code, purpose), runtime).getBody();
                accepted = body != null && Boolean.TRUE.equals(body.getSuccess()) && "OK".equals(body.getCode());
            } else {
                var client = new com.aliyun.dysmsapi20170525.Client(options.setEndpoint("dysmsapi.aliyuncs.com"));
                var request = new SendSmsRequest().setPhoneNumbers(phone).setSignName(config.smsSign)
                    .setTemplateCode(config.smsTemplate).setTemplateParam("{\"code\":\"" + code + "\"}");
                var body = client.sendSmsWithOptions(request, runtime).getBody();
                accepted = body != null && "OK".equals(body.getCode());
            }
            if (accepted) return;
        } catch (Exception ignored) {
            // SDK errors may contain the signed request, recipient and one-time code.
        }
        throw new ApiException(503, "验证码发送失败，请稍后再试");
    }

    static SendSmsVerifyCodeRequest pnvsRequest(String sign, String phone, String code, String purpose) {
        String template = switch (purpose) {
            case "login", "register" -> "100001";
            case "reset" -> "100003";
            case "close", AuthService.WECHAT_BIND_PURPOSE -> "100005";
            default -> throw new IllegalArgumentException("未知的短信验证码用途");
        };
        // PNVS delivers our code; AuthService binds it to the phone and purpose at verification.
        return new SendSmsVerifyCodeRequest().setCountryCode("86").setPhoneNumber(phone).setSignName(sign)
            .setTemplateCode(template).setTemplateParam("{\"code\":\"" + code + "\",\"min\":\"5\"}")
            .setCodeLength(6L).setValidTime(300L).setInterval(60L).setReturnVerifyCode(false);
    }

    private synchronized void writeOutbox(String phone, String code) {
        try {
            Path file = Path.of(config.smsOutbox).toAbsolutePath();
            Files.createDirectories(file.getParent());
            var permissions = PosixFilePermissions.fromString("rw-------");
            if (!Files.exists(file)) Files.createFile(file, PosixFilePermissions.asFileAttribute(permissions));
            Files.setPosixFilePermissions(file, permissions);
            Files.writeString(file, "{\"at\":" + clock.millis() + ",\"phone\":\"" + phone + "\",\"code\":\""
                + code + "\",\"developmentOnly\":true}\n", StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new ApiException(503, "本地短信收件箱不可用");
        }
    }
}
