package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.AbuseService;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatCustomerServiceSupportTest {
    @TempDir Path tempDir;

    @Test
    void cachesMiniProgramWxaCodeAndMintsFreshSingleUserUrlLinks() throws Exception {
        HttpClient http = mock(HttpClient.class);
        byte[] jpeg = new byte[128];
        jpeg[0] = (byte) 0xff;
        jpeg[1] = (byte) 0xd8;

        when(http.<byte[]>send(any(HttpRequest.class), any())).thenAnswer(invocation -> {
            HttpRequest req = invocation.getArgument(0);
            return switch (req.uri().getPath()) {
                case "/cgi-bin/stable_token" -> jsonResponse("{\"access_token\":\"mini-tok\",\"expires_in\":7200}");
                case "/wxa/getwxacodeunlimit" -> rawResponse(200, jpeg);
                case "/wxa/generate_urllink" -> jsonResponse("{\"errcode\":0,\"url_link\":\"https://wxaurl.cn/jmHelp01\"}");
                default -> fail("Unexpected WeChat request path: " + req.uri().getPath());
            };
        });

        WechatCustomerServiceSupport support = createSupport(true, http);
        var first = support.info("127.0.0.1");
        assertEquals("君茂竞技", first.get("name"));
        assertFalse(first.containsKey("profileUrl"));
        assertEquals("https://wxaurl.cn/jmHelp01", first.get("miniUrlLink"));
        assertEquals(Boolean.TRUE, first.get("qrCodeAvailable"));

        var qr = support.qrCode("127.0.0.1");
        assertEquals(MediaType.IMAGE_JPEG, qr.contentType());
        assertArrayEquals(jpeg, qr.bytes());

        var second = support.info("127.0.0.1");
        assertEquals("https://wxaurl.cn/jmHelp01", second.get("miniUrlLink"));
        verify(http, times(1)).<byte[]>send(argThat(r -> "/wxa/getwxacodeunlimit".equals(r.uri().getPath())), any());
        verify(http, times(2)).<byte[]>send(argThat(r -> "/wxa/generate_urllink".equals(r.uri().getPath())), any());
    }

    @Test
    void unreleasedOrDisabledMiniProgramDegradesCleanlyWithoutThrowingOnInfo() throws Exception {
        HttpClient http = mock(HttpClient.class);
        var tokenRes = jsonResponse("{\"access_token\":\"mini-tok\",\"expires_in\":7200}");
        var unreleasedRes = jsonResponse("{\"errcode\":85079,\"errmsg\":\"miniprogram has no online release\"}");
        when(http.<byte[]>send(any(HttpRequest.class), any())).thenAnswer(invocation -> {
            HttpRequest req = invocation.getArgument(0);
            return "/cgi-bin/stable_token".equals(req.uri().getPath()) ? tokenRes : unreleasedRes;
        });

        WechatCustomerServiceSupport unreleased = createSupport(true, http);
        var info = unreleased.info("127.0.0.1");
        assertEquals("君茂竞技", info.get("name"));
        assertFalse(info.containsKey("miniUrlLink"));
        assertEquals(Boolean.FALSE, info.get("qrCodeAvailable"));
        assertEquals(404, assertThrows(ApiException.class, () -> unreleased.qrCode("127.0.0.1")).status);

        HttpClient untouched = mock(HttpClient.class);
        WechatCustomerServiceSupport disabled = createSupport(false, untouched);
        var minimal = disabled.info("127.0.0.1");
        assertEquals("君茂竞技", minimal.get("name"));
        assertEquals(Boolean.FALSE, minimal.get("qrCodeAvailable"));
        assertEquals(404, assertThrows(ApiException.class, () -> disabled.qrCode("127.0.0.1")).status);
        verifyNoInteractions(untouched);
    }

    private WechatCustomerServiceSupport createSupport(boolean miniEnabled, HttpClient http) throws Exception {
        Path secret = tempDir.resolve("secret.txt");
        Files.writeString(secret, "a".repeat(32));
        MockEnvironment env = new MockEnvironment()
            .withProperty("club.development", "true")
            .withProperty("club.cookie-secure", "true")
            .withProperty("club.allowed-origins", "https://club.example.com")
            .withProperty("club.encryption-key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            .withProperty("club.hash-key", "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=")
            .withProperty("club.wechat-login.mini-enabled", String.valueOf(miniEnabled))
            .withProperty("club.wechat-login.mini-app-id", "wx1000000000000000")
            .withProperty("club.wechat-login.mini-app-secret-file", secret.toString());
        ClubConfig club = new ClubConfig(env);
        WechatLoginConfig config = new WechatLoginConfig(env, club);
        AbuseService abuse = mock(AbuseService.class);
        return new WechatCustomerServiceSupport(config, abuse, JsonMapper.builder().build(),
            Clock.fixed(Instant.parse("2026-12-07T08:00:00Z"), ZoneOffset.UTC), http);
    }

    private HttpResponse<byte[]> jsonResponse(String body) {
        return rawResponse(200, body.getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<byte[]> rawResponse(int status, byte[] body) {
        HttpResponse<byte[]> res = mock(HttpResponse.class);
        when(res.statusCode()).thenReturn(status);
        when(res.body()).thenReturn(body);
        return res;
    }
}
