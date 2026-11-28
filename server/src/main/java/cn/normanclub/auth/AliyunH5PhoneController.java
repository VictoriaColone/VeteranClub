package cn.normanclub.auth;

import cn.normanclub.common.ApiResponse;
import cn.normanclub.common.Inputs;
import cn.normanclub.security.AbuseService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import static cn.normanclub.common.ApiException.require;

@RestController
@RequestMapping("/v1/auth/phone/h5")
class AliyunH5PhoneController {
    private final AliyunH5PhoneConfig config;
    private final AliyunH5PhoneProvider provider;
    private final AuthService auth;
    private final AuthController cookies;
    private final AbuseService abuse;

    AliyunH5PhoneController(AliyunH5PhoneConfig config, AliyunH5PhoneProvider provider, AuthService auth,
                            AuthController cookies, AbuseService abuse) {
        this.config = config;
        this.provider = provider;
        this.auth = auth;
        this.cookies = cookies;
        this.abuse = abuse;
    }

    @PostMapping("/token")
    ApiResponse<AliyunH5PhoneProvider.Tokens> token(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        requireH5(request);
        new Inputs(body);
        abuse.limit("h5-phone-token", abuse.ip(request), 20, 60_000);
        return ApiResponse.ok(provider.acquireTokens(), request);
    }

    @PostMapping("/login")
    ApiResponse<?> login(@RequestBody Map<String, Object> body, HttpServletRequest request, HttpServletResponse response) {
        requireH5(request);
        String spToken = new Inputs(body, "spToken").secret("spToken", 1, 4_096);
        require(!spToken.isBlank() && spToken.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)),
            400, "号码授权凭证格式不正确");
        abuse.limit("h5-phone-login", abuse.ip(request), 20, 60_000);
        var login = auth.verifiedPhoneLogin(provider.exchange(spToken), false);
        cookies.cookies(login, response);
        return ApiResponse.ok(login.session(), request);
    }

    private void requireH5(HttpServletRequest request) {
        require(config.enabled(), 503, "H5 手机号登录尚未开通");
        require("h5".equals(request.getHeader("X-Client-Type")) && !"staff".equals(request.getHeader("X-Session-Audience")),
            400, "请在用户网页使用手机号登录");
        String site = request.getHeader("Sec-Fetch-Site");
        require(config.origin.equals(request.getHeader(HttpHeaders.ORIGIN)) && (site == null || "same-origin".equals(site)),
            403, "浏览器请求来源不受信任");
    }
}
