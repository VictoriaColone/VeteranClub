package cn.normanclub.payment;

import java.net.HttpCookie;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;
import cn.normanclub.auth.UserIdentityService;
import cn.normanclub.auth.AuthMapper;
import cn.normanclub.business.OrderMapper;
import cn.normanclub.business.Rows;
import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.AbuseService;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatAuthorizationTest {
    @TempDir Path directory;
    private final Clock clock=Clock.fixed(Instant.parse("2026-11-30T01:00:00Z"),ZoneOffset.UTC);
    private final WechatIdentityMapper payments=mock(WechatIdentityMapper.class);
    private final OrderMapper orders=mock(OrderMapper.class);
    private final AuthMapper users=mock(AuthMapper.class);
    private final UserIdentityService identities=mock(UserIdentityService.class);
    private final Crypto crypto=mock(Crypto.class);
    private final Actor actor=new Actor("buyer","测试用户","user",null,"login-hash","user",false);
    private WechatAuthorization authorization;
    private PaymentController controller;

    @BeforeEach void setup() throws Exception {
        String apiKey=Files.writeString(directory.resolve("api-key"),"fixture".repeat(4)+"1234").toString();
        String appSecret=Files.writeString(directory.resolve("app-secret"),"fixtureAppSecret12345").toString();
        // OAuth tests never load RSA keys; WechatGatewayTest uses actual fixture key pairs.
        String readableFile=Files.writeString(directory.resolve("readable"),"fixture").toString();
        var env=new MockEnvironment()
            .withProperty("club.encryption-key","AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            .withProperty("club.hash-key","AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=")
            .withProperty("club.allowed-origins","https://payments.example")
            .withProperty("club.wechat.enabled","true")
            .withProperty("club.wechat.origin","https://payments.example")
            .withProperty("club.wechat.app-id","wx1234567890123456")
            .withProperty("club.wechat.native-app-id","wx9876543210987654")
            .withProperty("club.wechat.merchant-id","1234567890")
            .withProperty("club.wechat.serial","A".repeat(40))
            .withProperty("club.wechat.public-key-id","PUB_KEY_ID_0001")
            .withProperty("club.wechat.private-key-path",readableFile)
            .withProperty("club.wechat.public-key-path",readableFile)
            .withProperty("club.wechat.api-key-file",apiKey)
            .withProperty("club.wechat.app-secret-file",appSecret);
        var config=new WechatConfig(env,new ClubConfig(env));
        Rows.Order order=new Rows.Order();
        order.id="order_1";order.bossId=actor.id();order.status="unpaid";order.expiresAt=clock.millis()+600_000;
        when(orders.order(order.id)).thenReturn(order);

        var manager=mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        authorization=spy(new WechatAuthorization(config,payments,orders,users,crypto,clock,
            mock(AbuseService.class),JsonMapper.builder().build(),manager,identities));
        controller=new PaymentController(null,authorization);
    }

    private record Flow(String state,String cookie,WechatIdentityMapper.State saved) { }

    private Flow start() {
        var response=new MockHttpServletResponse();
        var result=controller.authorize(actor,Map.of("orderId","order_1"),new MockHttpServletRequest(),response);
        var url=URI.create((String)((Map<?,?>)result.data()).get("url"));
        assertTrue(url.getRawQuery().contains("appid=wx1234567890123456&"));
        String state=url.getRawQuery().split("&state=",2)[1];
        String header=response.getHeader(HttpHeaders.SET_COOKIE);
        assertNotNull(header);
        assertTrue(header.contains("SameSite=Lax"));
        var cookie=HttpCookie.parse(header).getFirst();
        assertTrue(cookie.isHttpOnly()&&cookie.getSecure());
        assertEquals("/api/v1/payments/wechat/oauth/callback",cookie.getPath());
        assertEquals(300,cookie.getMaxAge());
        var capture=ArgumentCaptor.forClass(WechatIdentityMapper.State.class);
        verify(payments).state(capture.capture());
        var saved=capture.getValue();
        assertEquals(Crypto.sha256(state+"."+cookie.getValue()),saved.stateHash);
        return new Flow(state,cookie.getValue(),saved);
    }

    private AuthMapper.Session session() {
        var session=new AuthMapper.Session();
        session.accountId=actor.id();session.audience="user";session.expiresAt=clock.millis()+300_000;
        return session;
    }

    @Test void ineligibleBuyerCannotStartPaymentAuthorizationForAnExistingOrder() {
        doThrow(new ApiException(403,"未达到下单年龄")).when(identities).requireOrdering(actor);
        assertEquals(403,assertThrows(ApiException.class,()->authorization.start(actor,Map.of("orderId","order_1"))).status);
        verifyNoInteractions(payments);
    }

    @Test void crossSiteReturnUsesBrowserProofAndBoundSessionWithoutStrictLoginCookie() {
        var flow=start();
        when(payments.get(flow.saved.stateHash)).thenReturn(flow.saved);
        when(payments.consume(flow.saved.stateHash,clock.millis())).thenReturn(1);
        var session=session();
        when(users.session(actor.tokenHash())).thenReturn(session);
        when(users.lockSession(actor.tokenHash())).thenReturn(session);
        when(users.lockUser(actor.id())).thenReturn(new AuthMapper.User());
        doReturn("wechat_fixture_openid").when(authorization).exchange("wx-code");
        when(crypto.encrypt("wechat_fixture_openid")).thenReturn("encrypted");

        var result=controller.callback(null,flow.state,"wx-code",flow.cookie);
        assertEquals(303,result.getStatusCode().value());
        assertEquals("https://payments.example/mobile/#/pages/account/wechat-pay?orderId=order_1",
            result.getHeaders().getFirst(HttpHeaders.LOCATION));
        assertTrue(result.getHeaders().getFirst(HttpHeaders.SET_COOKIE).contains("Max-Age=0"));
        verify(payments).bind(actor.id(),"wx1234567890123456","encrypted",clock.millis());
    }

    @Test void absentOrMismatchedBrowserProofCannotExchangeCode() {
        var flow=start();
        assertEquals(403,assertThrows(ApiException.class,()->authorization.complete(null,flow.state,"wx-code",null)).status);
        assertEquals(403,assertThrows(ApiException.class,()->authorization.complete(null,flow.state,"wx-code",Crypto.token())).status);
        verify(authorization,never()).exchange(anyString());
        verify(payments,never()).consume(anyString(),anyLong());
    }

    @Test void rejectsRevokedSessionAndCannotReuseState() {
        var flow=start();
        when(payments.get(flow.saved.stateHash)).thenReturn(flow.saved);
        assertTrue(authorization.complete(null,flow.state,"wx-code",flow.cookie).endsWith("wechatPayAuth=expired"));
        when(users.session(actor.tokenHash())).thenReturn(session());
        flow.saved.consumed=true;
        assertTrue(authorization.complete(null,flow.state,"wx-code",flow.cookie).endsWith("wechatPayAuth=expired"));
        verify(authorization,never()).exchange(anyString());
        verify(payments,never()).consume(anyString(),anyLong());
    }

    @Test void sessionRevokedDuringExchangeCannotBindOpenId() {
        var flow=start();
        when(payments.get(flow.saved.stateHash)).thenReturn(flow.saved);
        when(payments.consume(flow.saved.stateHash,clock.millis())).thenReturn(1);
        when(users.session(actor.tokenHash())).thenReturn(session());
        when(users.lockUser(actor.id())).thenReturn(new AuthMapper.User());
        doReturn("wechat_fixture_openid").when(authorization).exchange("wx-code");

        assertTrue(authorization.complete(null,flow.state,"wx-code",flow.cookie).endsWith("wechatPayAuth=expired"));
        verify(payments,never()).bind(anyString(),anyString(),anyString(),anyLong());
    }

    @Test void deniedAuthorizationReturnsToPayPageWithoutQueryCredentials() {
        var flow=start();
        when(payments.get(flow.saved.stateHash)).thenReturn(flow.saved);
        when(payments.consume(flow.saved.stateHash,clock.millis())).thenReturn(1);
        when(users.session(actor.tokenHash())).thenReturn(session());

        var result=controller.callback(null,flow.state,null,flow.cookie);
        assertEquals(303,result.getStatusCode().value());
        assertEquals("https://payments.example/mobile/#/pages/account/wechat-pay?orderId=order_1&wechatPayAuth=failed",
            result.getHeaders().getFirst(HttpHeaders.LOCATION));
        verify(authorization,never()).exchange(anyString());
    }
}
