package cn.normanclub.payment;

import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import cn.normanclub.security.Actor;
import cn.normanclub.common.ApiResponse;

@RestController
@RequestMapping("/v1")
public class PaymentController {
    private final PaymentService payments;private final WechatAuthorization wechat;public PaymentController(PaymentService payments,WechatAuthorization wechat){this.payments=payments;this.wechat=wechat;}
    @PostMapping("/payments/wechat/authorize") ApiResponse<?> authorize(@AuthenticationPrincipal Actor actor,
            @RequestBody Map<String,Object> body,HttpServletRequest request,HttpServletResponse response){
        var start=wechat.start(actor,body);
        if(start.browserToken()!=null){
            response.addHeader(HttpHeaders.SET_COOKIE,paymentFlowCookie(start.browserToken(),WechatAuthorization.STATE_SECONDS));
        }
        return ApiResponse.ok(start.data(),request);
    }
    @GetMapping("/payments/wechat/oauth/callback") ResponseEntity<?> callback(@AuthenticationPrincipal Actor actor,
            @RequestParam(required=false) String state,@RequestParam(required=false) String code,
            @CookieValue(value=WechatAuthorization.BROWSER_COOKIE,required=false) String browserToken){
        String location=wechat.complete(actor,state,code,browserToken);
        return ResponseEntity.status(303).header(HttpHeaders.LOCATION,location).header("Referrer-Policy","no-referrer")
            .header(HttpHeaders.SET_COOKIE,paymentFlowCookie("",0)).build();
    }
    private String paymentFlowCookie(String value,long seconds){
        return ResponseCookie.from(WechatAuthorization.BROWSER_COOKIE,value).httpOnly(true).secure(true).sameSite("Lax")
            .path("/api/v1/payments/wechat/oauth/callback").maxAge(seconds).build().toString();
    }
    @GetMapping("/payments/channels") ApiResponse<?> channels(HttpServletRequest r){return ApiResponse.ok(payments.channels(),r);}
    @GetMapping("/orders/{id}/payment-attempts") ApiResponse<?> attempts(@AuthenticationPrincipal Actor a,@PathVariable String id,HttpServletRequest r){return ApiResponse.ok(payments.attempts(a,id),r);}
    @PostMapping("/orders/{id}/payment-attempts") ApiResponse<?> create(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody Map<String,Object> body,@RequestHeader(value="Idempotency-Key",required=false)String key,HttpServletRequest r){return ApiResponse.ok(payments.create(a,id,body,key,(String)r.getAttribute("verifiedClientIp")),r);}
    @PostMapping("/payments/{id}/close") ApiResponse<?> close(@AuthenticationPrincipal Actor actor,@PathVariable String id,HttpServletRequest request){return ApiResponse.ok(payments.closeAttempt(actor,id),request);}
    @GetMapping("/payments/{id}") ApiResponse<?> get(@AuthenticationPrincipal Actor a,@PathVariable String id,HttpServletRequest r){return ApiResponse.ok(payments.get(a,id),r);}
    @PostMapping("/payments/notify/{channel}") ResponseEntity<?> notify(@PathVariable String channel,@RequestHeader Map<String,String> headers,@RequestBody byte[] body){
        payments.notify(channel,headers,body);
        return channel.equals("alipay")?ResponseEntity.ok("success"):ResponseEntity.ok(Map.of("code","SUCCESS","message","成功"));
    }
}
