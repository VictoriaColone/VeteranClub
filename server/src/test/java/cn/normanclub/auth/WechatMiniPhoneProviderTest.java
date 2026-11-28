package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatMiniPhoneProviderTest {
    private static final String APP_ID = "wx1000000000000000";
    private static final String PHONE = "13600000001";

    @Test
    void onlyReturnsTheProviderVerifiedMainlandNumberForThisApp() throws Exception {
        HttpClient http = mock(HttpClient.class);
        var token = response("{\"access_token\":\"fixture-token\",\"expires_in\":7200}");
        var verified = response(payload(APP_ID, "86", PHONE));
        var otherApp = response(payload("wx2000000000000000", "86", PHONE));
        var nonMainland = response(payload(APP_ID, "852", "12345678"));
        var invalidNumber = response(payload(APP_ID, "86", "00000000000"));
        var expiredCode = response("{\"errcode\":40029}");
        when(http.<byte[]>send(any(HttpRequest.class), any())).thenReturn(token, verified, otherApp, nonMainland, invalidNumber, expiredCode);

        var provider = provider(true, http);
        assertEquals(PHONE, provider.verifiedPhone("unused-provider-code"));
        assertEquals(401, assertThrows(ApiException.class, () -> provider.verifiedPhone("other-app-code")).status);
        assertEquals(400, assertThrows(ApiException.class, () -> provider.verifiedPhone("non-mainland-code")).status);
        assertEquals(400, assertThrows(ApiException.class, () -> provider.verifiedPhone("bad-number-code")).status);
        assertEquals(401, assertThrows(ApiException.class, () -> provider.verifiedPhone("unused-provider-code")).status);

        ArgumentCaptor<HttpRequest> requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(6)).<byte[]>send(requests.capture(), any());
        assertEquals("/cgi-bin/stable_token", requests.getAllValues().getFirst().uri().getPath());
        for (HttpRequest request : requests.getAllValues().subList(1, 6)) {
            assertEquals("api.weixin.qq.com", request.uri().getHost());
            assertEquals("POST", request.method());
            assertEquals("/wxa/business/getuserphonenumber", request.uri().getPath());
            assertEquals("access_token=fixture-token", request.uri().getQuery());
        }
    }

    @Test
    void disabledProviderAndMalformedCodeSkipWechatNetworkCalls() {
        HttpClient http = mock(HttpClient.class);
        assertEquals(503, assertThrows(ApiException.class, () -> provider(false,http).verifiedPhone("code")).status);
        assertEquals(400, assertThrows(ApiException.class, () -> provider(true,http).verifiedPhone("code&phone=13600000001")).status);
        verifyNoInteractions(http);
    }

    private WechatMiniPhoneProvider provider(boolean enabled, HttpClient http) {
        return new WechatMiniPhoneProvider(new WechatLoginConfig.App(enabled, APP_ID, "a".repeat(32)),
            JsonMapper.builder().build(), Clock.fixed(Instant.ofEpochSecond(1_800_000_000), ZoneOffset.UTC), http);
    }

    private String payload(String appId, String country, String number) {
        return """
            {"errcode":0,"phone_info":{"countryCode":"%s","purePhoneNumber":"%s",
            "watermark":{"appid":"%s","timestamp":1800000000}}}
            """.formatted(country, number, appId);
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<byte[]> response(String body) {
        HttpResponse<byte[]> result = mock(HttpResponse.class);
        when(result.statusCode()).thenReturn(200);
        when(result.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        return result;
    }
}
