package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import com.aliyun.dypnsapi20170525.Client;
import com.aliyun.dypnsapi20170525.models.GetAuthTokenRequest;
import com.aliyun.dypnsapi20170525.models.GetAuthTokenResponseBody;
import com.aliyun.dypnsapi20170525.models.GetPhoneWithTokenRequest;
import com.aliyun.dypnsapi20170525.models.GetPhoneWithTokenResponseBody;
import com.aliyun.teaopenapi.models.Config;
import com.aliyun.teautil.models.RuntimeOptions;
import org.springframework.stereotype.Component;

@Component
class AliyunH5PhoneProvider {
    record Tokens(String accessToken, String jwtToken) {
        @Override public String toString() { return "AliyunH5PhoneTokens[redacted]"; }
    }

    private final AliyunH5PhoneConfig config;

    AliyunH5PhoneProvider(AliyunH5PhoneConfig config) { this.config = config; }

    Tokens acquireTokens() {
        GetAuthTokenResponseBody body;
        try {
            var input = new GetAuthTokenRequest().setOrigin(config.origin).setUrl(config.origin + "/")
                .setSceneCode(config.sceneCode).setBizType(1);
            body = client().getAuthTokenWithOptions(input, runtime()).getBody();
        } catch (Exception ex) {
            // Provider errors can contain request data; keep only the platform error.
            throw unavailable();
        }
        return verifiedTokens(body);
    }

    String exchange(String spToken) {
        GetPhoneWithTokenResponseBody body;
        try {
            // The carrier consumes each spToken at most once; retries require a fresh authorization.
            body = client().getPhoneWithTokenWithOptions(new GetPhoneWithTokenRequest().setSpToken(spToken), runtime()).getBody();
        } catch (Exception ex) {
            throw unavailable();
        }
        return verifiedPhone(body);
    }

    static Tokens verifiedTokens(GetAuthTokenResponseBody body) {
        if (body == null || !"OK".equals(body.getCode()) || body.getTokenInfo() == null) throw unavailable();
        var tokens = body.getTokenInfo();
        if (!validToken(tokens.getAccessToken()) || !validToken(tokens.getJwtToken())) throw unavailable();
        return new Tokens(tokens.getAccessToken(), tokens.getJwtToken());
    }

    static String verifiedPhone(GetPhoneWithTokenResponseBody body) {
        if (body == null) throw unavailable();
        if (!"OK".equals(body.getCode())) throw new ApiException(401, "号码授权未通过，请重新授权或使用其他方式登录");
        String phone = body.getData() == null ? null : body.getData().getMobile();
        if (phone == null || !phone.matches("1[3-9][0-9]{9}")) throw unavailable();
        return phone;
    }

    private static boolean validToken(String value) {
        return value != null && !value.isBlank() && value.length() <= 8_192 && value.chars().noneMatch(Character::isISOControl);
    }

    private static RuntimeOptions runtime() {
        return new RuntimeOptions().setAutoretry(false).setMaxAttempts(1);
    }

    private static Client client() throws Exception {
        return new Client(new Config().setCredential(new com.aliyun.credentials.Client())
            .setEndpoint("dypnsapi.aliyuncs.com").setConnectTimeout(3_000).setReadTimeout(5_000));
    }

    private static ApiException unavailable() {
        return new ApiException(503, "号码认证暂不可用，请使用其他方式登录或稍后重试");
    }
}
