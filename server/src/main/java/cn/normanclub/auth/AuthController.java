package cn.normanclub.auth;

import java.time.Duration;
import java.util.Map;
import java.util.Locale;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import cn.normanclub.common.*;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.*;
import static cn.normanclub.common.ApiException.require;

@RestController
@RequestMapping("/v1/auth")
public class AuthController {
    private final AuthService auth;private final AbuseService abuse;private final ClubConfig config;private final AccountClosureService closure;
    private final WechatLoginService wechat;
    private final WechatMiniPhoneProvider miniPhone;
    private final ObjectProvider<H5PhoneLoginAvailability> h5Phone;
    private final WechatCustomerServiceSupport customerService;
    public AuthController(AuthService auth,AbuseService abuse,ClubConfig config,AccountClosureService closure,WechatLoginService wechat,
            WechatMiniPhoneProvider miniPhone,ObjectProvider<H5PhoneLoginAvailability> h5Phone,
            WechatCustomerServiceSupport customerService){
        this.auth=auth;this.abuse=abuse;this.config=config;this.closure=closure;this.wechat=wechat;this.miniPhone=miniPhone;this.h5Phone=h5Phone;
        this.customerService=customerService;
    }
    @PostMapping("/sms/send") ApiResponse<?> send(@AuthenticationPrincipal Actor actor,@RequestBody Map<String,Object> body,HttpServletRequest r){
        Inputs in=new Inputs(body,"phone","purpose");String phone=in.text("phone",11,11),purpose=in.has("purpose")?in.text("purpose",1,16):"login",ip=abuse.ip(r);
        if(AuthService.WECHAT_BIND_PURPOSE.equals(purpose)){
            require(wechat.enabled(),503,"微信登录尚未开放");
            return ApiResponse.ok(auth.sendWechatBindCode(actor,phone,ip),r);
        }
        return ApiResponse.ok(auth.sendCode(phone,ip,purpose),r);
    }
    @PostMapping("/sms/login") ApiResponse<?> login(@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){
        Inputs in=new Inputs(body,"phone","code");var login=auth.smsLogin(in.text("phone",11,11),in.text("code",6,6),abuse.ip(r),"mini-program".equals(r.getHeader("X-Client-Type")));cookies(login,response);return ApiResponse.ok(login.session(),r);
    }
    @PostMapping("/sms/register") ApiResponse<?> register(@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){Inputs in=new Inputs(body,"phone","code","password");var login=auth.smsRegister(in.text("phone",11,11),in.text("code",6,6),in.secret("password",8,72),abuse.ip(r),"mini-program".equals(r.getHeader("X-Client-Type")));cookies(login,response);return ApiResponse.ok(login.session(),r);}
    @PostMapping("/password/login") ApiResponse<?> password(@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){Inputs in=new Inputs(body,"phone","password");var login=auth.passwordLogin(in.text("phone",11,11),in.secret("password",1,72),abuse.ip(r),"mini-program".equals(r.getHeader("X-Client-Type")));cookies(login,response);return ApiResponse.ok(login.session(),r);}
    @PostMapping("/password/reset") ApiResponse<?> reset(@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){Inputs in=new Inputs(body,"phone","code","password");auth.resetPassword(in.text("phone",11,11),in.text("code",6,6),in.secret("password",8,72),abuse.ip(r));clearUserCookies(response);return ApiResponse.ok(null,r);}
    @PostMapping("/account/close") ApiResponse<?> close(@AuthenticationPrincipal Actor actor,@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){closure.close(actor,body,abuse.ip(r));clearUserCookies(response);return ApiResponse.ok(null,r);}
    @PostMapping("/staff/login") ApiResponse<?> staff(@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){Inputs in=new Inputs(body,"username","password");var login=auth.staffLogin(in.text("username",3,64),in.secret("password",1,72),abuse.ip(r));cookies(login,response);return ApiResponse.ok(login.session(),r);}
    @GetMapping("/session") ApiResponse<?> session(@AuthenticationPrincipal Actor actor,HttpServletRequest r){return ApiResponse.ok(auth.current(actor),r);}
    @GetMapping("/contact") ApiResponse<?> contact(@AuthenticationPrincipal Actor actor,HttpServletRequest r){return ApiResponse.ok(auth.registrationContact(actor),r);}
    @GetMapping("/phone/channels") ApiResponse<?> phoneChannels(HttpServletRequest r){
        H5PhoneLoginAvailability h5=h5Phone.getIfAvailable();
        return ApiResponse.ok(Map.of("wechatMini",miniPhone.enabled(),"h5",h5!=null&&h5.enabled(),"sms",auth.phoneLoginSmsEnabled()),r);
    }
    @PostMapping("/phone/wechat-mini") ApiResponse<?> phoneWechatMini(@RequestBody Map<String,Object> body,HttpServletRequest r){
        require("mini-program".equals(r.getHeader("X-Client-Type")),400,"请在微信小程序中登录");
        require(miniPhone.enabled(),503,"小程序手机号登录尚未开放");
        String code=new Inputs(body,"code").text("code",1,256);
        abuse.limit("phone-wechat-mini-ip",abuse.ip(r),20,60_000);
        var login=auth.verifiedPhoneLogin(miniPhone.verifiedPhone(code),true);
        return ApiResponse.ok(login.session(),r);
    }
    @PostMapping("/phone/sms") ApiResponse<?> phoneSms(@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){
        String client=r.getHeader("X-Client-Type");
        require("mini-program".equals(client)||"h5".equals(client),400,"登录客户端类型不受支持");
        require(auth.phoneLoginSmsEnabled(),503,"短信登录尚未开放");
        Inputs in=new Inputs(body,"phone","code");
        String phone=auth.verifyPhoneLoginSms(in.text("phone",11,11),in.text("code",6,6),abuse.ip(r));
        var login=auth.verifiedPhoneLogin(phone,"mini-program".equals(client));cookies(login,response);
        return ApiResponse.ok(login.session(),r);
    }
    @GetMapping("/wechat/channels") ApiResponse<?> wechatChannels(HttpServletRequest r){return ApiResponse.ok(wechat.channels(),r);}
    @GetMapping("/wechat/customer-service") ApiResponse<?> wechatCustomerService(HttpServletRequest r){
        return ApiResponse.ok(customerService.info(abuse.ip(r)),r);
    }
    @GetMapping("/wechat/customer-service/qrcode") ResponseEntity<byte[]> wechatCustomerServiceQr(HttpServletRequest r){
        var qr=customerService.qrCode(abuse.ip(r));
        return ResponseEntity.ok()
            .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
            .contentType(qr.contentType())
            .body(qr.bytes());
    }
    @GetMapping("/wechat/bindings") ApiResponse<?> wechatBindings(@AuthenticationPrincipal Actor actor,HttpServletRequest r){return ApiResponse.ok(wechat.bindings(actor),r);}
    @PostMapping("/wechat/mini-program") ApiResponse<?> wechatMiniLogin(@RequestBody Map<String,Object> body,HttpServletRequest r){
        require("mini-program".equals(r.getHeader("X-Client-Type")),400,"请在微信小程序中登录");
        String code=new Inputs(body,"code").text("code",1,256);
        return ApiResponse.ok(wechat.miniLogin(code,abuse.ip(r)).session(),r);
    }
    @PostMapping("/wechat/mini-program/bind") ApiResponse<?> wechatMiniBind(@AuthenticationPrincipal Actor actor,@RequestBody Map<String,Object> body,HttpServletRequest r){
        require("mini-program".equals(r.getHeader("X-Client-Type")),400,"请在微信小程序中绑定");
        Inputs in=new Inputs(body,"code","smsCode","phoneCode","nickname","avatar");
        require(in.has("smsCode")!=in.has("phoneCode"),400,"请选择一种手机号验证方式");
        wechat.miniBind(actor,in.text("code",1,256),
            in.has("smsCode")?in.text("smsCode",6,6):null,
            in.has("phoneCode")?in.text("phoneCode",1,256):null,
            (in.has("nickname")||in.has("avatar"))?WechatLoginService.profileFrom(in):null,abuse.ip(r));
        return ApiResponse.ok(null,r);
    }
    @PostMapping("/wechat/h5/authorize") ApiResponse<?> wechatH5Authorize(@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){
        new Inputs(body);
        requireWechatBrowser(r);
        return beginWechatH5(null,null,r,response);
    }
    @PostMapping("/wechat/h5/bind") ApiResponse<?> wechatH5Bind(@AuthenticationPrincipal Actor actor,@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){
        requireWechatBrowser(r);
        return beginWechatH5(actor,new Inputs(body,"smsCode").text("smsCode",6,6),r,response);
    }
    @GetMapping("/wechat/h5/callback") ResponseEntity<Void> wechatH5Callback(@RequestParam(required=false)String state,@RequestParam(required=false)String code,
            @CookieValue(name=WechatLoginService.BROWSER_COOKIE,required=false)String browser,HttpServletRequest r,HttpServletResponse response){
        var result=wechat.h5Callback(state,browser,code,abuse.ip(r));
        if(result.consumed())wechatFlowCookie("",0,response);
        if(result.login()!=null)cookies(result.login(),response);
        return ResponseEntity.status(HttpStatus.SEE_OTHER).header(HttpHeaders.LOCATION,result.location()).header("Referrer-Policy","no-referrer").build();
    }

    private ApiResponse<?> beginWechatH5(Actor actor,String smsCode,HttpServletRequest r,HttpServletResponse response){
        var authorization=wechat.h5Authorize(actor,smsCode,abuse.ip(r),r.getHeader(HttpHeaders.ORIGIN));
        wechatFlowCookie(authorization.browserToken(),WechatLoginService.STATE_SECONDS,response);
        return ApiResponse.ok(Map.of("url",authorization.url()),r);
    }
    private void requireWechatBrowser(HttpServletRequest r){
        String userAgent=r.getHeader(HttpHeaders.USER_AGENT);
        require("h5".equals(r.getHeader("X-Client-Type"))&&userAgent!=null&&userAgent.toLowerCase(Locale.ROOT).contains("micromessenger"),400,"请在微信内打开用户平台");
    }
    private void wechatFlowCookie(String value,long seconds,HttpServletResponse response){
        response.addHeader(HttpHeaders.SET_COOKIE,ResponseCookie.from(WechatLoginService.BROWSER_COOKIE,value)
            .httpOnly(true).secure(true).sameSite("Lax").path("/").maxAge(seconds).build().toString());
    }
    @PostMapping("/logout") ApiResponse<?> logout(@AuthenticationPrincipal Actor actor,HttpServletRequest r,HttpServletResponse response){auth.logout(actor);cookie("norman-"+actor.audience()+"-session","",true,0,response);cookie("norman-"+actor.audience()+"-csrf","",false,0,response);return ApiResponse.ok(null,r);}
    void cookies(AuthService.Login login,HttpServletResponse response){if(!login.bearer()){cookie("norman-"+login.audience()+"-session",login.token(),true,login.seconds(),response);cookie("norman-"+login.audience()+"-csrf",login.csrf(),false,login.seconds(),response);}}
    void clearUserCookies(HttpServletResponse response){cookie("norman-user-session","",true,0,response);cookie("norman-user-csrf","",false,0,response);}
    private void cookie(String name,String value,boolean httpOnly,long seconds,HttpServletResponse response){response.addHeader(HttpHeaders.SET_COOKIE,ResponseCookie.from(name,value).httpOnly(httpOnly).secure(config.cookieSecure).sameSite("Strict").path("/").maxAge(seconds).build().toString());}
}
