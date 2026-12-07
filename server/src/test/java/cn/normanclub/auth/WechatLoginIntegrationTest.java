package cn.normanclub.auth;

import cn.normanclub.common.ApiException;
import cn.normanclub.security.AbuseService;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "spring.datasource.url=jdbc:h2:mem:wechat_login;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=", "club.development=true",
    "club.cookie-secure=true", "club.jobs-enabled=false", "club.allowed-origins=https://club.example.com", "club.sms-provider=outbox",
    "club.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "club.hash-key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
    "club.wechat-login.mini-enabled=true", "club.wechat-login.mini-app-id=wx1000000000000000",
    "club.wechat-login.h5-enabled=true", "club.wechat-login.h5-app-id=wx2000000000000000",
    "club.wechat-login.h5-origin=https://club.example.com",
    "logging.file.name=target/wechat-login-integration.log"})
@Import(WechatLoginIntegrationTest.Fixtures.class)
class WechatLoginIntegrationTest {
    private static final String ORIGIN = "https://club.example.com";
    private static final String ROOT = "/v1/auth";
    private static final String WECHAT = ROOT + "/wechat";
    private static final String COOKIE_NAME = "__Host-norman-wechat-login";
    private static final String OPEN_ID = "fixture_openid_first";
    private static final String OVERLAPPING_OPEN_ID = "fixture_local_h5_overlap";
    private static final String SESSION_KEY = "AAAAAAAAAAAAAAAAAAAAAA==";
    private static final Map<String, String> MINI_HEADERS = Map.of("X-Client-Type", "mini-program");
    private static final Map<String, String> H5_HEADERS = Map.of("Origin", ORIGIN, "X-Client-Type", "h5",
        "User-Agent", "MicroMessenger/8.0");
    private static final AtomicInteger USERS = new AtomicInteger();
    private static Path secretFile;

    @DynamicPropertySource
    static void secretFiles(DynamicPropertyRegistry properties) throws Exception {
        secretFile = Files.createTempFile("wechat-login-fixture-", ".txt");
        Files.writeString(secretFile, "a".repeat(32));
        properties.add("club.wechat-login.mini-app-secret-file", secretFile::toString);
        properties.add("club.wechat-login.h5-app-secret-file", secretFile::toString);
    }

    @AfterAll static void removeSecretFile() throws Exception { Files.deleteIfExists(secretFile); }

    @TestConfiguration
    static class Fixtures {
        @Bean @Primary TestClock changingClock() { return new TestClock(); }
        @Bean @Primary FakeSms recordingSms() { return new FakeSms(); }
        @Bean @Primary WechatCustomerServiceSupport stubCustomerService(
                WechatLoginConfig config, AbuseService abuse, JsonMapper json, Clock clock) throws Exception {
            HttpClient http = mock(HttpClient.class);
            byte[] png = new byte[96];
            png[0] = (byte) 0x89; png[1] = 0x50; png[2] = 0x4e; png[3] = 0x47;
            when(http.<byte[]>send(any(HttpRequest.class), any())).thenAnswer(invocation -> {
                HttpRequest req = invocation.getArgument(0);
                @SuppressWarnings("unchecked") HttpResponse<byte[]> res = mock(HttpResponse.class);
                when(res.statusCode()).thenReturn(200);
                byte[] body = switch (req.uri().getPath()) {
                    case "/cgi-bin/stable_token" -> "{\"access_token\":\"fixture-cs-token\",\"expires_in\":7200}".getBytes(StandardCharsets.UTF_8);
                    case "/cgi-bin/freepublish/batchget" ->
                        "{\"errcode\":0,\"item\":[{\"content\":{\"news_item\":[{\"url\":\"https://mp.weixin.qq.com/s?__biz=MzAxMjM0NTY3OA==&mid=1\"}]}}]}".getBytes(StandardCharsets.UTF_8);
                    case "/cgi-bin/qrcode/create" -> "{\"errcode\":0,\"ticket\":\"fixture-qr-ticket\"}".getBytes(StandardCharsets.UTF_8);
                    case "/cgi-bin/showqrcode" -> png;
                    case "/wxa/generate_urllink" -> "{\"errcode\":0,\"url_link\":\"https://wxaurl.cn/fixtureHelp\"}".getBytes(StandardCharsets.UTF_8);
                    default -> "{\"errcode\":40001}".getBytes(StandardCharsets.UTF_8);
                };
                when(res.body()).thenReturn(body);
                return res;
            });
            return new WechatCustomerServiceSupport(config, abuse, json, clock, http);
        }
    }

    static class TestClock extends Clock {
        private final AtomicLong time = new AtomicLong(Instant.parse("2026-11-26T00:00:00Z").toEpochMilli());
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(time.get()); }
        void advance(long millis) { time.addAndGet(millis); }
    }

    static class FakeSms implements SmsSender {
        final Map<String, String> codes = new ConcurrentHashMap<>();
        @Override public void send(String phone, String code, String purpose) { codes.put(phone, code); }
    }

    private record User(String phone, AuthService.Login login) {}
    private record Flow(String state, String cookie) {}
    @LocalServerPort int port;
    @Autowired AuthService auth;
    @Autowired WechatLoginService login;
    @Autowired JdbcTemplate db;
    @Autowired JsonMapper json;
    @Autowired TestClock clock;
    @Autowired FakeSms sms;
    @MockitoBean WechatLoginProvider provider;
    @MockitoBean WechatMiniPhoneProvider miniPhone;

    @Test
    void smsAndWechatPhoneLoginShareOneAccountAndRejectUnverifiedRequests() throws Exception {
        when(miniPhone.enabled()).thenReturn(true);
        var channels = data(request("GET", ROOT + "/phone/channels", null, Map.of()));
        assertTrue(channels.path("wechatMini").asBoolean());
        assertTrue(channels.path("sms").asBoolean());

        var cs = data(request("GET", WECHAT + "/customer-service", null, Map.of()));
        assertEquals("君茂竞技", cs.path("name").asText());
        assertEquals("gh_6f722840e5c5", cs.path("originalId").asText());
        assertEquals("https://mp.weixin.qq.com/mp/profile_ext?action=home&__biz=MzAxMjM0NTY3OA==#wechat_redirect", cs.path("profileUrl").asText());
        assertEquals("https://wxaurl.cn/fixtureHelp", cs.path("miniUrlLink").asText());
        assertTrue(cs.path("qrCodeAvailable").asBoolean());
        var qrRes = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + WECHAT + "/customer-service/qrcode")).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, qrRes.statusCode());
        assertEquals("image/png", qrRes.headers().firstValue("content-type").orElse(""));
        assertTrue(qrRes.body().length >= 64);

        String phone = nextPhone();
        int before = db.queryForObject("SELECT COUNT(*) FROM club_user", Integer.class);
        assertEquals(403, request("POST", ROOT + "/phone/sms", Map.of("phone", phone, "code", "123456"),
            Map.of("X-Client-Type", "h5")).statusCode());
        assertEquals(400, request("POST", ROOT + "/phone/wechat-mini", Map.of("code", "irrelevant"), H5_HEADERS).statusCode());
        assertEquals(400, request("POST", ROOT + "/phone/wechat-mini", Map.of("code", "irrelevant", "phone", phone), MINI_HEADERS).statusCode());
        verify(miniPhone, never()).verifiedPhone(anyString());

        assertEquals(200, request("POST", ROOT + "/sms/send", Map.of("phone", phone, "purpose", "login"), H5_HEADERS).statusCode());
        String code = sms.codes.get(phone);
        assertNotNull(code);
        String incorrect = code.equals("000000") ? "000001" : "000000";
        assertEquals(401, request("POST", ROOT + "/phone/sms", Map.of("phone", phone, "code", incorrect), H5_HEADERS).statusCode());
        assertEquals(before, db.queryForObject("SELECT COUNT(*) FROM club_user", Integer.class));
        var signedIn = request("POST", ROOT + "/phone/sms", Map.of("phone", phone, "code", code), H5_HEADERS);
        JsonNode session = data(signedIn);
        assertEquals("", session.path("token").asText());
        String id = session.path("userId").asText();
        assertFalse(id.isBlank());
        assertTrue(cookie(signedIn, "norman-user-session").contains("HttpOnly"));
        assertEquals(401, request("POST", ROOT + "/phone/sms", Map.of("phone", phone, "code", code), H5_HEADERS).statusCode());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM login_identity WHERE user_id=? AND provider='phone'", Integer.class, id));

        when(miniPhone.verifiedPhone("wechat-verified")).thenReturn(phone);
        var nativeLogin = request("POST", ROOT + "/phone/wechat-mini", Map.of("code", "wechat-verified"), MINI_HEADERS);
        assertTrue(nativeLogin.headers().allValues("set-cookie").isEmpty());
        assertEquals(id, data(nativeLogin).path("userId").asText());
        assertFalse(data(nativeLogin).path("token").asText().isBlank());
        assertEquals(session.path("playerId").asText(), data(nativeLogin).path("playerId").asText());
        assertEquals(before + 1, db.queryForObject("SELECT COUNT(*) FROM club_user", Integer.class));
    }

    @Test
    void concurrentPhoneVerificationProvisionsOnlyOneAccountAndRespectsDisable() throws Exception {
        String phone = nextPhone();
        int before = db.queryForObject("SELECT COUNT(*) FROM club_user", Integer.class);
        var pool = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        try {
            var h5 = pool.submit(() -> {
                ready.countDown();
                release.await();
                return auth.verifiedPhoneLogin(phone, false);
            });
            var mini = pool.submit(() -> {
                ready.countDown();
                release.await();
                return auth.verifiedPhoneLogin(phone, true);
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            release.countDown();
            String id = (String) h5.get(8, TimeUnit.SECONDS).session().get("userId");
            assertEquals(id, mini.get(8, TimeUnit.SECONDS).session().get("userId"));
            assertEquals(before + 1, db.queryForObject("SELECT COUNT(*) FROM club_user", Integer.class));
            db.update("UPDATE club_user SET disabled=TRUE WHERE id=?", id);
            assertEquals(403, assertThrows(ApiException.class, () -> auth.verifiedPhoneLogin(phone, true)).status);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void miniProgramBindsOnlyTheVerifiedExistingUserAndIssuesBearerSession() throws Exception {
        User owner = register(true);
        User other = register(true);
        var declared = data(request("GET", WECHAT + "/channels", null, Map.of()));
        assertTrue(declared.path("miniProgram").asBoolean());
        assertTrue(declared.path("h5").asBoolean());
        var unbound = data(request("GET", WECHAT + "/bindings", null, headers(owner)));
        assertFalse(unbound.path("miniProgram").asBoolean());

        int accounts = db.queryForObject("SELECT COUNT(*) FROM club_user", Integer.class);
        when(provider.miniProgram("unbound")).thenReturn(new WechatLoginProvider.MiniSession(OPEN_ID, SESSION_KEY));
        assertEquals(409, request("POST", WECHAT + "/mini-program", Map.of("code", "unbound"), MINI_HEADERS).statusCode());
        assertEquals(accounts, db.queryForObject("SELECT COUNT(*) FROM club_user", Integer.class));
        assertEquals(401, request("POST", WECHAT + "/mini-program/bind",
            Map.of("code", "unbound", "smsCode", "123456"), MINI_HEADERS).statusCode());
        assertEquals(401, request("POST", ROOT + "/sms/send", Map.of("phone", owner.phone, "purpose", "bind-wechat"), MINI_HEADERS).statusCode());
        assertEquals(403, request("POST", ROOT + "/sms/send", Map.of("phone", other.phone, "purpose", "bind-wechat"), headers(owner)).statusCode());

        when(provider.miniProgram("bind-code")).thenReturn(new WechatLoginProvider.MiniSession(OPEN_ID, SESSION_KEY));
        String smsCode=bindCode(owner);
        assertEquals(400, request("POST", WECHAT + "/mini-program/bind",
            Map.of("code","bind-code","smsCode",smsCode,"contactWechat","Fixture_SMS"), headers(owner)).statusCode());
        assertEquals(400, request("POST", WECHAT + "/mini-program/bind",
            Map.of("code","bind-code","smsCode",smsCode,"nickname","  "), headers(owner)).statusCode());
        assertEquals(200, request("POST", WECHAT + "/mini-program/bind",
            Map.of("code","bind-code","smsCode",smsCode,"nickname","测试微信"), headers(owner)).statusCode());
        assertTrue(data(request("GET", WECHAT + "/bindings", null, headers(owner))).path("miniProgram").asBoolean());
        var boundProfile=data(request("GET","/v1/account/wechat-profile",null,headers(owner)));
        assertEquals("测试微信",boundProfile.path("nickname").asText());
        assertEquals("",boundProfile.path("avatar").asText());
        String cipher = db.queryForObject("SELECT subject_cipher FROM login_identity WHERE provider='wechat-mini' AND user_id=?",
            String.class, owner.login.session().get("userId"));
        assertNotNull(cipher);
        assertFalse(cipher.contains(OPEN_ID));

        when(provider.miniProgram("login-code")).thenReturn(new WechatLoginProvider.MiniSession(OPEN_ID, SESSION_KEY));
        var response = request("POST", WECHAT + "/mini-program", Map.of("code", "login-code"), MINI_HEADERS);
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().allValues("set-cookie").isEmpty());
        assertFalse(response.body().contains(OPEN_ID));
        assertFalse(response.body().contains(SESSION_KEY));
        assertEquals(owner.login.session().get("userId"), data(response).path("userId").asText());
        String token = data(response).path("token").asText();
        assertFalse(token.isBlank());
        assertEquals(200, request("GET", ROOT + "/session", null, Map.of("Authorization", "Bearer " + token)).statusCode());

        var actor = auth.authenticate(token, "user", true);
        assertEquals(OPEN_ID, login.miniOpenId(actor));
        var verified = login.verifyMiniPaymentCode(actor, "login-code");
        assertEquals(SESSION_KEY, verified.sessionKey());
        assertFalse(verified.toString().contains(SESSION_KEY));
        when(provider.miniProgram("wrong-wechat")).thenReturn(new WechatLoginProvider.MiniSession("fixture_different_openid", SESSION_KEY));
        assertEquals(403, assertThrows(ApiException.class, () -> login.verifyMiniPaymentCode(actor,"wrong-wechat")).status);
        when(provider.miniProgram("other-bind")).thenReturn(new WechatLoginProvider.MiniSession(OPEN_ID, SESSION_KEY));
        assertEquals(409, request("POST", WECHAT + "/mini-program/bind",
            Map.of("code", "other-bind", "smsCode", bindCode(other)), headers(other)).statusCode());
        assertFalse(data(request("GET", WECHAT + "/bindings", null, headers(other))).path("miniProgram").asBoolean());
    }

    @Test
    void h5CallbackRequiresTheOriginatingBrowserAndUsesStateOnce() throws Exception {
        assertEquals(400, request("POST", WECHAT + "/h5/authorize", Map.of(), Map.of("Origin", ORIGIN, "X-Client-Type","h5")).statusCode());
        Flow flow = flow(request("POST", WECHAT + "/h5/authorize", Map.of(), H5_HEADERS));
        var wrongBrowser = callback(flow.state, COOKIE_NAME + "=wrong", "browser-login");
        assertEquals(303, wrongBrowser.statusCode());
        assertEquals(ORIGIN + "/mobile/?wechatLogin=error#/", location(wrongBrowser));
        assertTrue(wrongBrowser.headers().allValues("set-cookie").isEmpty());
        verifyNoInteractions(provider);

        when(provider.h5("browser-login")).thenReturn("fixture_unbound_h5_openid");
        var unbound = callback(flow.state, flow.cookie, "browser-login");
        assertEquals(303, unbound.statusCode());
        assertEquals(ORIGIN + "/mobile/?wechatLogin=unbound#/", location(unbound));
        assertEquals("no-referrer", unbound.headers().firstValue("referrer-policy").orElseThrow());
        assertEquals(1, unbound.headers().allValues("set-cookie").size());
        assertTrue(cookie(unbound, COOKIE_NAME).contains("Max-Age=0"));

        assertEquals(ORIGIN + "/mobile/?wechatLogin=error#/", location(callback(flow.state, flow.cookie, "browser-login")));
        verify(provider, times(1)).h5("browser-login");
        Flow expired = flow(request("POST", WECHAT + "/h5/authorize", Map.of(), H5_HEADERS));
        clock.advance(301_000);
        assertEquals(ORIGIN + "/mobile/?wechatLogin=error#/", location(callback(expired.state, expired.cookie, "expired")));
        verifyNoMoreInteractions(provider);
    }

    @Test
    void miniBindingWithWechatPhoneGrantSavesProfileOnlyForTheRegisteredPhone() throws Exception {
        var owner=register(true);
        String bindPath=WECHAT+"/mini-program/bind";
        String profilePath="/v1/account/wechat-profile";
        String nickname="授权昵称";
        String avatar=jpeg();
        String openId="fixture_phone_grant_openid";
        Map<String,Object> grant=Map.of("code","phone-grant-bind","phoneCode","phone-grant","nickname"," "+nickname+" ","avatar",avatar);
        var twoProofs=new HashMap<>(grant);
        twoProofs.put("smsCode","123456");
        assertEquals(400,request("POST",bindPath,twoProofs,headers(owner)).statusCode());
        assertEquals(503,request("POST",bindPath,grant,headers(owner)).statusCode());
        verifyNoInteractions(provider);
        when(miniPhone.enabled()).thenReturn(true);
        when(miniPhone.verifiedPhone("phone-grant")).thenReturn(nextPhone(),owner.phone);
        when(provider.miniProgram("phone-grant-bind")).thenReturn(new WechatLoginProvider.MiniSession(openId,SESSION_KEY));
        assertEquals(403,request("POST",bindPath,grant,headers(owner)).statusCode());
        assertEquals(409,request("GET",profilePath,null,headers(owner)).statusCode());
        var bound=request("POST",bindPath,grant,headers(owner));
        assertEquals(200,bound.statusCode());
        assertFalse(bound.body().contains(openId));
        var profile=data(request("GET",profilePath,null,headers(owner)));
        assertEquals(nickname,profile.path("nickname").asText());
        assertTrue(profile.path("avatar").asText().startsWith("data:image/jpeg;base64,"));
        var platform=data(request("GET","/v1/account/profile",null,headers(owner)));
        assertEquals(nickname,platform.path("nickname").asText());
        assertTrue(platform.path("avatar").asText().startsWith("data:image/jpeg;base64,"));
        assertEquals(nickname,data(request("GET",ROOT+"/session",null,headers(owner))).path("name").asText());
        var status=login.miniBindingStatus((String)owner.login.session().get("userId"));
        assertTrue(status.bound());
        assertEquals(nickname,status.nickname());
        String ciphertext=db.queryForObject("SELECT wechat_nickname_cipher FROM login_identity WHERE provider='wechat-mini' AND user_id=?",
            String.class,owner.login.session().get("userId"));
        assertNotNull(ciphertext);
        assertNotEquals(nickname,ciphertext);
    }

    @Test
    void h5BindingChecksTheOriginalSessionAndKeepsMiniOpenIdsSeparate() throws Exception {
        User owner = register(false);
        User mini = register(true);
        when(provider.miniProgram("mini-before-h5")).thenReturn(new WechatLoginProvider.MiniSession(OVERLAPPING_OPEN_ID, SESSION_KEY));
        assertEquals(200, request("POST", WECHAT + "/mini-program/bind",
            Map.of("code", "mini-before-h5", "smsCode", bindCode(mini)), headers(mini)).statusCode());
        assertEquals(403, request("POST", WECHAT + "/h5/bind", Map.of("smsCode","123456"),
            Map.of("Cookie", "norman-user-session=" + owner.login.token(), "Origin", ORIGIN, "X-Client-Type", "h5", "User-Agent", "MicroMessenger")).statusCode());
        Flow binding = flow(request("POST", WECHAT + "/h5/bind",
            Map.of("smsCode", bindCode(owner)), headers(owner)), "snsapi_userinfo");
        when(provider.h5Bind("browser-bind")).thenReturn(new WechatLoginProvider.H5User(OVERLAPPING_OPEN_ID, "网页微信昵称", jpegBytes()));
        assertEquals(ORIGIN + "/mobile/?wechatBind=success#/", location(callback(binding.state, binding.cookie, "browser-bind")));

        var bindings = data(request("GET", WECHAT + "/bindings", null, headers(owner)));
        assertTrue(bindings.path("h5").asBoolean());
        assertFalse(bindings.path("miniProgram").asBoolean());
        var h5Profile = data(request("GET", "/v1/account/profile", null, headers(owner)));
        assertEquals("网页微信昵称", h5Profile.path("nickname").asText());
        assertTrue(h5Profile.path("avatar").asText().startsWith("data:image/jpeg;base64,"));
        Flow loginFlow = flow(request("POST", WECHAT + "/h5/authorize", Map.of(), H5_HEADERS));
        when(provider.h5("browser-login")).thenReturn(OVERLAPPING_OPEN_ID);
        var authenticated = callback(loginFlow.state, loginFlow.cookie, "browser-login");
        assertEquals(ORIGIN + "/mobile/?wechatLogin=success#/", location(authenticated));
        String browserCookie = cookie(authenticated, "norman-user-session");
        assertTrue(browserCookie.contains("Secure") && browserCookie.contains("HttpOnly") && browserCookie.contains("SameSite=Strict"));
        assertTrue(cookie(authenticated, "norman-user-csrf").contains("SameSite=Strict"));
        var user = data(request("GET", ROOT + "/session", null, Map.of("Cookie", browserCookie.split(";", 2)[0])));
        assertEquals(owner.login.session().get("userId"), user.path("userId").asText());

        User revoked = register(false);
        Flow orphaned = flow(request("POST", WECHAT + "/h5/bind",
            Map.of("smsCode", bindCode(revoked)), headers(revoked)), "snsapi_userinfo");
        assertEquals(200, request("POST", ROOT + "/logout", Map.of(), headers(revoked)).statusCode());
        when(provider.h5Bind("revoked-bind")).thenReturn(new WechatLoginProvider.H5User("fixture_revoked_openid", "已退出昵称", null));
        assertEquals(ORIGIN + "/mobile/?wechatBind=error#/", location(callback(orphaned.state, orphaned.cookie, "revoked-bind")));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM login_identity WHERE provider='wechat-h5' AND user_id=?",
            Integer.class, revoked.login.session().get("userId")));
    }

    @Test void boundWechatProfileCanBeRefreshedAndOrdersTakeAnOptionalContact() throws Exception {
        String profilePath="/v1/account/wechat-profile";
        var owner=register(true);var other=register(true);var mobileWeb=register(false);
        assertEquals(401,request("GET",profilePath,null,Map.of()).statusCode());
        assertEquals(403,request("GET",profilePath,null,headers(mobileWeb)).statusCode());
        assertEquals(409,request("GET",profilePath,null,headers(owner)).statusCode());
        var identity=Map.of("name","虚构测试","idNumber","999999199001010016","consent",true,
            "consentVersion",UserIdentityService.CONSENT_VERSION);
        assertEquals(200,request("POST","/v1/account/identity",identity,headers(owner)).statusCode());
        var order=new HashMap<String,Object>(Map.of("productId","club-escort-delta","serviceType","escort","gameId","delta","region","国服",
            "contactPhone","13800000000","quantity",1));
        var nativeOrderHeaders=new HashMap<>(headers(owner));
        nativeOrderHeaders.remove("X-Client-Type");
        nativeOrderHeaders.put("Idempotency-Key","wechat-profile-order-no-contact");
        var withoutContact=request("POST","/v1/orders",order,nativeOrderHeaders);
        assertEquals(200,withoutContact.statusCode());
        assertTrue(data(withoutContact).path("contactWechat").isMissingNode()||data(withoutContact).path("contactWechat").isNull());

        String openId="fixture_profile_owner_openid";
        when(provider.miniProgram("profile-bind")).thenReturn(new WechatLoginProvider.MiniSession(openId,SESSION_KEY));
        assertEquals(200,request("POST",WECHAT+"/mini-program/bind",
            Map.of("code","profile-bind","smsCode",bindCode(owner)),headers(owner)).statusCode());
        var empty=data(request("GET",profilePath,null,headers(owner)));
        assertTrue(empty.path("nickname").isMissingNode()||empty.path("nickname").isNull());
        assertEquals(400,request("POST",profilePath,Map.of("nickname",""),headers(owner)).statusCode());
        assertEquals(400,request("POST",profilePath,Map.of("nickname","昵称","avatar","data:image/png;base64,AAAA"),headers(owner)).statusCode());
        assertEquals(400,request("POST",profilePath,Map.of("contactWechat","Fixture_Contact"),headers(owner)).statusCode());
        assertEquals(409,request("POST",profilePath,Map.of("nickname","别人"),headers(other)).statusCode());
        assertEquals(403,request("POST",profilePath,Map.of("nickname","网页"),headers(mobileWeb)).statusCode());
        var saved=request("POST",profilePath,Map.of("nickname","新昵称","avatar",jpeg()),headers(owner));
        assertEquals(200,saved.statusCode());
        assertEquals("新昵称",data(saved).path("nickname").asText());
        assertFalse(saved.body().contains(openId));
        var kept=data(request("POST",profilePath,Map.of("nickname","只改昵称"),headers(owner)));
        assertEquals("只改昵称",kept.path("nickname").asText());
        assertTrue(kept.path("avatar").asText().startsWith("data:image/jpeg;base64,"));
        var synced=data(request("GET","/v1/account/profile",null,headers(owner)));
        assertEquals("只改昵称",synced.path("nickname").asText());
        assertTrue(synced.path("avatar").asText().startsWith("data:image/jpeg;base64,"));
        var avatarOnly=data(request("POST",profilePath,Map.of("avatar",jpeg()),headers(owner)));
        assertEquals("只改昵称",avatarOnly.path("nickname").asText());

        // Default contact WeChat on account profile is encrypted, returned to owner, and used as order default.
        String ownerId=(String)owner.login.session().get("userId");
        var setDefault=request("PATCH","/v1/account/profile",
            Map.of("expectedUserId",ownerId,"defaultWechat","Default_Wechat_01"),headers(owner));
        assertEquals(200,setDefault.statusCode(),setDefault.body());
        assertEquals("Default_Wechat_01",data(setDefault).path("defaultWechat").asText());
        String defaultCipher=db.queryForObject("SELECT default_wechat_cipher FROM club_user WHERE id=?",String.class,ownerId);
        assertNotNull(defaultCipher);
        assertNotEquals("Default_Wechat_01",defaultCipher);
        nativeOrderHeaders.put("Idempotency-Key","wechat-profile-order-default-contact");
        var defaulted=request("POST","/v1/orders",order,nativeOrderHeaders);
        assertEquals(200,defaulted.statusCode());
        assertEquals("Default_Wechat_01",data(defaulted).path("contactWechat").asText());

        order.put("contactWechat","Typed_Contact");
        nativeOrderHeaders.put("Idempotency-Key","wechat-profile-order-typed-contact");
        var placed=request("POST","/v1/orders",order,nativeOrderHeaders);
        assertEquals(200,placed.statusCode());
        assertEquals("Typed_Contact",data(placed).path("contactWechat").asText());

        // Clearing defaultWechat removes it.
        var cleared=request("PATCH","/v1/account/profile",
            Map.of("expectedUserId",ownerId,"defaultWechat",""),headers(owner));
        assertEquals(200,cleared.statusCode());
        assertEquals("",data(cleared).path("defaultWechat").asText());
        assertNull(db.queryForObject("SELECT default_wechat_cipher FROM club_user WHERE id=?",String.class,ownerId));
    }

    private static byte[] jpegBytes() throws Exception {
        var image=new java.awt.image.BufferedImage(16,16,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image,"jpg",bytes);
        return bytes.toByteArray();
    }

    private static String jpeg() throws Exception {
        return "data:image/jpeg;base64,"+java.util.Base64.getEncoder().encodeToString(jpegBytes());
    }

    private User register(boolean bearer) {
        String phone = nextPhone();
        auth.sendCode(phone, "192.0.2.1", "register");
        User user = new User(phone, auth.smsRegister(phone, sms.codes.get(phone), "TestPassword_42", "192.0.2.1", bearer));
        clock.advance(60_001);
        return user;
    }

    private String nextPhone() {
        return "136%08d".formatted(USERS.incrementAndGet());
    }

    private String bindCode(User user) throws Exception {
        var response = request("POST", ROOT + "/sms/send",
            Map.of("phone", user.phone, "purpose", "bind-wechat"), headers(user));
        assertEquals(200, response.statusCode());
        return sms.codes.get(user.phone);
    }

    private Map<String, String> headers(User user) {
        if (user.login.bearer()) return Map.of("Authorization", "Bearer " + user.login.token(), "X-Client-Type", "mini-program");
        var headers = new HashMap<>(H5_HEADERS);
        headers.put("Cookie", "norman-user-session=" + user.login.token());
        headers.put("X-CSRF-Token", user.login.csrf());
        return headers;
    }

    private Flow flow(HttpResponse<String> response) {
        return flow(response, "snsapi_base");
    }

    private Flow flow(HttpResponse<String> response, String expectedScope) {
        assertEquals(200, response.statusCode(), response.body());
        URI url = URI.create(data(response).path("url").asText());
        assertEquals("https", url.getScheme());
        assertEquals("open.weixin.qq.com", url.getHost());
        assertEquals("/connect/oauth2/authorize", url.getPath());
        Map<String, String> query = new HashMap<>();
        for (String entry : url.getRawQuery().split("&")) {
            String[] pair = entry.split("=", 2);
            query.put(pair[0], URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
        }
        assertEquals(ORIGIN + "/api" + WECHAT + "/h5/callback", query.get("redirect_uri"));
        assertEquals(expectedScope, query.get("scope"));
        assertEquals("code", query.get("response_type"));
        assertEquals(43, query.get("state").length());
        String cookie = cookie(response, COOKIE_NAME);
        assertTrue(cookie.contains("SameSite=Lax") && cookie.contains("HttpOnly") && cookie.contains("Secure"));
        return new Flow(query.get("state"), cookie.split(";",2)[0]);
    }

    private HttpResponse<String> callback(String state,String cookie,String code) throws Exception {
        return request("GET", WECHAT + "/h5/callback?state=" + state + "&code=" + code, null,
            Map.of("Cookie", cookie, "Sec-Fetch-Site", "cross-site", "Sec-Fetch-Mode", "navigate", "Sec-Fetch-Dest", "document"));
    }

    private String cookie(HttpResponse<String> response, String name) {
        return response.headers().allValues("set-cookie").stream().filter(value -> value.startsWith(name + "=")).findFirst().orElseThrow();
    }

    private String location(HttpResponse<String> response) {
        assertEquals(303, response.statusCode(), response.body());
        return response.headers().firstValue("location").orElseThrow();
    }

    private HttpResponse<String> request(String method,String path,Map<String,?> body,Map<String,String> headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
        headers.forEach(request::header);
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body()).path("data");
    }
}
