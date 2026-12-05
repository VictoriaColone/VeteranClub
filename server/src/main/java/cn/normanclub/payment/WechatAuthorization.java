package cn.normanclub.payment;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import cn.normanclub.auth.AuthMapper;
import cn.normanclub.auth.UserIdentityService;
import cn.normanclub.business.OrderMapper;
import cn.normanclub.common.*;
import cn.normanclub.security.*;
import static cn.normanclub.common.ApiException.require;
import static cn.normanclub.business.Rows.map;

@Service
public class WechatAuthorization {
    static final String BROWSER_COOKIE="norman-wechat-pay-browser";
    static final long STATE_SECONDS=300;
    record Start(Map<String,Object> data,String browserToken) { }

    private final WechatConfig config;private final WechatIdentityMapper db;private final OrderMapper orders;private final AuthMapper users;private final Crypto crypto;private final Clock clock;private final AbuseService abuse;private final JsonMapper json;private final TransactionTemplate tx;
    private final UserIdentityService identities;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    public WechatAuthorization(WechatConfig config,WechatIdentityMapper db,OrderMapper orders,AuthMapper users,Crypto crypto,Clock clock,AbuseService abuse,JsonMapper json,PlatformTransactionManager manager,UserIdentityService identities){this.identities=identities;this.config=config;this.db=db;this.orders=orders;this.users=users;this.crypto=crypto;this.clock=clock;this.abuse=abuse;this.json=json;tx=new TransactionTemplate(manager);}
    public Start start(Actor actor,Map<String,Object> body){
        actor.user();
        require(!actor.bearer(),400,"请在微信内打开网页付款");
        String unavailable = config.checkoutUnavailableReason();
        require(unavailable == null, 503, unavailable);
        abuse.limit("wechat-authorize",actor.id(),20,STATE_SECONDS*1000);
        String id=Inputs.identifier(new Inputs(body,"orderId").text("orderId",1,48));
        var order=orders.order(id);
        long now=clock.millis();
        require(order!=null&&order.bossId.equals(actor.id())&&order.status.equals("unpaid")&&order.expiresAt>now,409,"订单不可支付");
        identities.requireOrdering(actor);
        if(db.openid(actor.id(),config.appId)!=null)return new Start(map("authorized",true),null);

        String token=Crypto.token(),browserToken=Crypto.token();
        var state=new WechatIdentityMapper.State();
        state.stateHash=stateHash(token,browserToken);
        state.userId=actor.id();
        state.sessionHash=actor.tokenHash();
        state.orderId=id;
        state.expiresAt=now+STATE_SECONDS*1000;
        db.purge(now);
        db.state(state);
        String url="https://open.weixin.qq.com/connect/oauth2/authorize?appid="+config.appId
            +"&redirect_uri="+URLEncoder.encode(config.callback(),StandardCharsets.UTF_8)
            +"&response_type=code&scope=snsapi_base&state="+token+"#wechat_redirect";
        return new Start(map("authorized",false,"url",url),browserToken);
    }

    public String complete(Actor actor,String token,String code,String browserToken){
        require(config.enabled,403,"支付授权不可用");
        require(token!=null&&token.matches("[A-Za-z0-9_-]{43}")&&browserToken!=null
            &&browserToken.matches("[A-Za-z0-9_-]{43}"),403,"支付授权已失效，请返回订单重试");
        String hash=stateHash(token,browserToken);
        var state=db.get(hash);
        require(state!=null,403,"支付授权已失效，请返回订单重试");
        // The user login cookie is Strict and can be absent in this top-level cross-site callback.
        require(actor==null||(!actor.staff()&&!actor.bearer()&&state.userId.equals(actor.id())
            &&Crypto.equal(state.sessionHash,actor.tokenHash())),403,"支付授权会话不匹配");
        String redirect=config.origin+"/mobile/#/pages/account/wechat-pay?orderId="+state.orderId;
        long now=clock.millis();
        if(state.expiresAt<=now||state.consumed||!sessionMatches(state,users.session(state.sessionHash)))return redirect+"&wechatPayAuth=expired";
        if(db.consume(hash,now)!=1)return redirect+"&wechatPayAuth=expired";
        if(code==null||!code.matches("[A-Za-z0-9_-]{1,256}"))return redirect+"&wechatPayAuth=failed";

        String openid;
        try{openid=exchange(code);}catch(ApiException e){return redirect+"&wechatPayAuth=failed";}
        boolean saved=Boolean.TRUE.equals(tx.execute(status->{
            var user=users.lockUser(state.userId);
            if(user==null||user.disabled||!sessionMatches(state,users.lockSession(state.sessionHash)))return false;
            String cipher=crypto.encrypt(openid);
            long at=clock.millis();
            if(db.update(state.userId,config.appId,cipher,at)==0)db.bind(state.userId,config.appId,cipher,at);
            return true;
        }));
        return saved?redirect:redirect+"&wechatPayAuth=expired";
    }

    private boolean sessionMatches(WechatIdentityMapper.State state,AuthMapper.Session session){
        return session!=null&&state.userId.equals(session.accountId)&&"user".equals(session.audience)
            &&!session.bearer&&session.expiresAt>clock.millis();
    }

    private static String stateHash(String token,String browserToken){return Crypto.sha256(token+"."+browserToken);}

    String exchange(String code){
        try{
            var uri=URI.create("https://api.weixin.qq.com/sns/oauth2/access_token?appid="+config.appId
                +"&secret="+config.appSecret+"&code="+code+"&grant_type=authorization_code");
            var response=http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8)).GET().build(),HttpResponse.BodyHandlers.ofString());
            require(response.statusCode()==200&&response.body().length()<16384,502,"微信支付授权暂不可用");
            var data=json.readTree(response.body());
            String openid=data.path("openid").asText("");
            require(!data.has("errcode")&&openid.matches("[A-Za-z0-9_-]{16,128}")
                &&data.path("scope").asText("").contains("snsapi_base"),400,"微信支付授权失败，请重新发起");
            return openid;
        }
        catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"微信支付授权暂不可用");}catch(Exception e){throw new ApiException(503,"微信支付授权暂不可用");}
    }
}
