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
    void discoversBizCachesQrAndMintsFreshSingleUserMiniUrlLinks() throws Exception {
        HttpClient http = mock(HttpClient.class);
        byte[] jpeg = new byte[128];
        jpeg[0] = (byte) 0xff;
        jpeg[1] = (byte) 0xd8;

        when(http.<byte[]>send(any(HttpRequest.class), any())).thenAnswer(invocation -> {
            HttpRequest req = invocation.getArgument(0);
            String path = req.uri().getPath();
            return switch (path) {
                case "/cgi-bin/stable_token" -> jsonResponse("{\"access_token\":\"tok-" + req.hashCode() + "\",\"expires_in\":7200}");
                case "/cgi-bin/freepublish/batchget" -> jsonResponse("{\"errcode\":0,\"item\":[]}");
                case "/cgi-bin/draft/batchget" -> jsonResponse(
                    "{\"errcode\":0,\"item\":[{\"content\":{\"news_item\":[{\"url\":\"http://mp.weixin.qq.com/s?__biz=MzAxMjM0NTY3OA%3D%3D&mid=1\"}]}}]}");
                case "/cgi-bin/qrcode/create" -> jsonResponse("{\"errcode\":0,\"ticket\":\"ticket-junmao-cs\"}");
                case "/cgi-bin/showqrcode" -> rawResponse(200, jpeg);
                case "/wxa/generate_urllink" -> jsonResponse("{\"errcode\":0,\"url_link\":\"https://wxaurl.cn/jmLink01\"}");
                default -> fail("Unexpected WeChat request path: " + path);
            };
        });

        WechatCustomerServiceSupport support = createSupport(true, true, "", http);
        var first = support.info("127.0.0.1");
        assertEquals("君茂竞技", first.get("name"));
        assertEquals("gh_6f722840e5c5", first.get("originalId"));
        assertEquals("https://mp.weixin.qq.com/mp/profile_ext?action=home&__biz=MzAxMjM0NTY3OA==#wechat_redirect", first.get("profileUrl"));
        assertEquals("https://wxaurl.cn/jmLink01", first.get("miniUrlLink"));
        assertEquals(Boolean.TRUE, first.get("qrCodeAvailable"));

        var qr = support.qrCode("127.0.0.1");
        assertEquals(MediaType.IMAGE_JPEG, qr.contentType());
        assertArrayEquals(jpeg, qr.bytes());

        // Second info call reuses cached account assets/tokens and only mints a fresh single-user URL Link.
        var second = support.info("127.0.0.1");
        assertEquals("https://wxaurl.cn/jmLink01", second.get("miniUrlLink"));
        verify(http, times(1)).<byte[]>send(argThat(r -> "/cgi-bin/qrcode/create".equals(r.uri().getPath())), any());
        verify(http, times(2)).<byte[]>send(argThat(r -> "/wxa/generate_urllink".equals(r.uri().getPath())), any());
    }

    @Test
    void fallsBackToPublicOriginalIdQrWhenStableTokenIpWhitelistBlocksApi() throws Exception {
        HttpClient http = mock(HttpClient.class);
        byte[] jpeg = new byte[96];
        jpeg[0] = (byte) 0xff;
        jpeg[1] = (byte) 0xd8;
        var whitelistBlocked = jsonResponse("{\"errcode\":40164}");
        var publicQr = rawResponse(200, jpeg);
        when(http.<byte[]>send(any(HttpRequest.class), any())).thenAnswer(invocation -> {
            HttpRequest req = invocation.getArgument(0);
            if ("open.weixin.qq.com".equals(req.uri().getHost()) && "/qr/code".equals(req.uri().getPath())) {
                assertEquals("username=gh_6f722840e5c5", req.uri().getQuery());
                return publicQr;
            }
            return whitelistBlocked;
        });

        WechatCustomerServiceSupport support = createSupport(true, false, "", http);
        var info = support.info("127.0.0.1");
        assertEquals(Boolean.TRUE, info.get("qrCodeAvailable"));
        assertArrayEquals(jpeg, support.qrCode("127.0.0.1").bytes());
    }

    @Test
    void configuredBizSkipsArticleDiscoveryAndDisabledChannelsReturnBaseIdentityAnd404Qr() throws Exception {
        HttpClient http = mock(HttpClient.class);
        var errResponse = jsonResponse("{\"errcode\":40001}");
        when(http.<byte[]>send(any(HttpRequest.class), any())).thenReturn(errResponse);

        WechatCustomerServiceSupport configured = createSupport(true, false, "MzI5ODc2NTQzMg==", http);
        var info = configured.info("127.0.0.1");
        assertEquals("君茂竞技", info.get("name"));
        assertEquals("gh_6f722840e5c5", info.get("originalId"));
        assertEquals("https://mp.weixin.qq.com/mp/profile_ext?action=home&__biz=MzI5ODc2NTQzMg==#wechat_redirect", info.get("profileUrl"));
        assertFalse(info.containsKey("miniUrlLink"));
        assertEquals(Boolean.FALSE, info.get("qrCodeAvailable"));
        assertEquals(404, assertThrows(ApiException.class, () -> configured.qrCode("127.0.0.1")).status);

        HttpClient untouched = mock(HttpClient.class);
        WechatCustomerServiceSupport disabled = createSupport(false, false, "", untouched);
        var minimal = disabled.info("127.0.0.1");
        assertEquals("君茂竞技", minimal.get("name"));
        assertEquals("gh_6f722840e5c5", minimal.get("originalId"));
        assertEquals(Boolean.FALSE, minimal.get("qrCodeAvailable"));
        assertEquals(404, assertThrows(ApiException.class, () -> disabled.qrCode("127.0.0.1")).status);
        verifyNoInteractions(untouched);
    }

    private WechatCustomerServiceSupport createSupport(boolean h5Enabled, boolean miniEnabled, String h5Biz, HttpClient http) throws Exception {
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
            .withProperty("club.wechat-login.mini-app-secret-file", secret.toString())
            .withProperty("club.wechat-login.h5-enabled", String.valueOf(h5Enabled))
            .withProperty("club.wechat-login.h5-app-id", "wx2000000000000000")
            .withProperty("club.wechat-login.h5-app-secret-file", secret.toString())
            .withProperty("club.wechat-login.h5-origin", "https://club.example.com")
            .withProperty("club.wechat-login.h5-biz", h5Biz);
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
