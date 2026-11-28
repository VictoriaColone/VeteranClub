package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.AbuseService;
import com.aliyun.dypnsapi20170525.models.GetAuthTokenResponseBody;
import com.aliyun.dypnsapi20170525.models.GetPhoneWithTokenResponseBody;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AliyunH5PhoneLoginTest {
    private static final String ORIGIN = "https://club.example";
    private static final String PHONE = "13800001234";
    private static final String PROOF = "one-time-authorization";

    @Test void disabledByDefaultAndEnabledOnlyForConfiguredHttpsOrigin() {
        MockEnvironment environment = configuration();
        var club = new ClubConfig(environment);
        assertFalse(new AliyunH5PhoneConfig(environment, club).enabled());

        environment.setProperty("club.aliyun-phone-h5.enabled", "true");
        assertThrows(IllegalStateException.class, () -> new AliyunH5PhoneConfig(environment, club));
        environment.setProperty("club.aliyun-phone-h5.origin", ORIGIN);
        assertThrows(IllegalStateException.class, () -> new AliyunH5PhoneConfig(environment, club));
        environment.setProperty("club.aliyun-phone-h5.scene-code", "FC-test123");
        assertTrue(new AliyunH5PhoneConfig(environment, club).enabled());
        environment.setProperty("club.aliyun-phone-h5.origin", "https://foreign.example");
        assertThrows(IllegalStateException.class, () -> new AliyunH5PhoneConfig(environment, club));
    }

    @Test void treatsOnlyCompleteSuccessfulProviderResponsesAsProof() {
        var tokens = new GetAuthTokenResponseBody.GetAuthTokenResponseBodyTokenInfo()
            .setAccessToken("aliyun-access").setJwtToken("aliyun-jwt");
        var reply = new GetAuthTokenResponseBody().setCode("OK").setTokenInfo(tokens);
        var verified = AliyunH5PhoneProvider.verifiedTokens(reply);
        var wire = new JsonMapper().valueToTree(verified);
        assertEquals("aliyun-access", wire.get("accessToken").asText());
        assertEquals("aliyun-jwt", wire.get("jwtToken").asText());
        assertFalse(verified.toString().contains("aliyun-access"));
        assertFalse(verified.toString().contains("aliyun-jwt"));
        assertStatus(503, () -> AliyunH5PhoneProvider.verifiedTokens(reply.setTokenInfo(tokens.setJwtToken(""))));
        assertStatus(503, () -> AliyunH5PhoneProvider.verifiedTokens(reply.setCode("denied")));

        var data = new GetPhoneWithTokenResponseBody.GetPhoneWithTokenResponseBodyData().setMobile(PHONE);
        var phoneReply = new GetPhoneWithTokenResponseBody().setCode("OK").setData(data);
        assertEquals(PHONE, AliyunH5PhoneProvider.verifiedPhone(phoneReply));
        assertStatus(401, () -> AliyunH5PhoneProvider.verifiedPhone(phoneReply.setCode("rejected")));
        assertStatus(503, () -> AliyunH5PhoneProvider.verifiedPhone(phoneReply.setCode("OK").setData(data.setMobile("138****1234"))));
    }

    @Test void noProviderCallForNonH5ForeignRequestsOrClientSuppliedPhones() {
        var provider = mock(AliyunH5PhoneProvider.class);
        var auth = mock(AuthService.class);
        var controller = controller(provider, auth, mock(AuthController.class), mock(AbuseService.class));
        var foreign = new MockHttpServletRequest();
        foreign.addHeader("X-Client-Type", "h5");
        foreign.addHeader("Origin", "https://foreign.example");
        assertStatus(403, () -> controller.token(Map.of(), foreign));

        var crossSite = h5Request();
        crossSite.addHeader("Sec-Fetch-Site", "cross-site");
        assertStatus(403, () -> controller.token(Map.of(), crossSite));

        var mini = new MockHttpServletRequest();
        mini.addHeader("X-Client-Type", "mini-program");
        mini.addHeader("Origin", ORIGIN);
        assertStatus(400, () -> controller.login(Map.of("spToken", PROOF), mini, new MockHttpServletResponse()));
        assertStatus(400, () -> controller.login(Map.of("spToken", PROOF, "phone", PHONE), h5Request(), new MockHttpServletResponse()));
        assertStatus(400, () -> controller.login(Map.of("spToken", "a".repeat(4_097)), h5Request(), new MockHttpServletResponse()));
        assertStatus(400, () -> controller.login(Map.of("spToken", "abc\ndef"), h5Request(), new MockHttpServletResponse()));
        verifyNoInteractions(provider, auth);
    }

    @Test void issuesTheExistingH5CookieSessionOnlyAfterProviderVerification() {
        var provider = mock(AliyunH5PhoneProvider.class);
        var auth = mock(AuthService.class);
        var cookies = mock(AuthController.class);
        var request = h5Request();
        var response = new MockHttpServletResponse();
        var controller = controller(provider, auth, cookies, mock(AbuseService.class));
        when(provider.exchange(PROOF)).thenThrow(new ApiException(401, "号码授权未通过"));
        assertStatus(401, () -> controller.login(Map.of("spToken", PROOF), request, response));
        verifyNoInteractions(auth, cookies);

        var session = Map.<String,Object>of("userId", "u-verified", "token", "");
        var issued = new AuthService.Login(session, "server-only-session", "csrf", "user", false, 60);
        doReturn(PHONE).when(provider).exchange(PROOF);
        when(auth.verifiedPhoneLogin(PHONE, false)).thenReturn(issued);
        assertEquals(session, controller.login(Map.of("spToken", PROOF), request, response).data());
        verify(cookies).cookies(issued, response);
    }

    private static AliyunH5PhoneController controller(AliyunH5PhoneProvider provider, AuthService auth,
                                                       AuthController cookies, AbuseService abuse) {
        var environment = configuration().withProperty("club.aliyun-phone-h5.enabled", "true")
            .withProperty("club.aliyun-phone-h5.origin", ORIGIN).withProperty("club.aliyun-phone-h5.scene-code", "FC-test123");
        return new AliyunH5PhoneController(new AliyunH5PhoneConfig(environment, new ClubConfig(environment)), provider, auth, cookies, abuse);
    }

    private static MockEnvironment configuration() {
        return new MockEnvironment().withProperty("club.allowed-origins", ORIGIN)
            .withProperty("club.development", "true")
            .withProperty("club.encryption-key", Base64.getEncoder().encodeToString(new byte[32]))
            .withProperty("club.hash-key", Base64.getEncoder().encodeToString(new byte[32]));
    }

    private static MockHttpServletRequest h5Request() {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Client-Type", "h5");
        request.addHeader("Origin", ORIGIN);
        return request;
    }

    private static void assertStatus(int code, Runnable request) {
        assertEquals(code, assertThrows(ApiException.class, request::run).status);
    }
}
