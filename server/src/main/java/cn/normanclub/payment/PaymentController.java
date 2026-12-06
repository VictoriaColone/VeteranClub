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
import cn.normanclub.common.Inputs;
import static cn.normanclub.common.ApiException.require;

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
    @PostMapping("/orders/{id}/payment-attempts") ApiResponse<?> create(@AuthenticationPrincipal Actor a,@PathVariable String id,@RequestBody Map<String,Object> body,@RequestHeader(value="Idempotency-Key",required=false)String key,HttpServletRequest r){
        String channel = new Inputs(body,"channel","code").text("channel",1,24);
        require(!WechatVirtualPaymentGateway.CHANNEL.equals(channel) || "mini-program".equals(r.getHeader("X-Client-Type")),
            400, "请在微信小程序内付款");
        return ApiResponse.ok(payments.create(a,id,body,key,(String)r.getAttribute("verifiedClientIp")),r);
    }
    @PostMapping("/payments/{id}/close") ApiResponse<?> close(@AuthenticationPrincipal Actor actor,@PathVariable String id,HttpServletRequest request){return ApiResponse.ok(payments.closeAttempt(actor,id),request);}
    @PostMapping("/payments/{id}/wechat-virtual/debit") ApiResponse<?> debitVirtual(@AuthenticationPrincipal Actor actor,
            @PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest request) {
        require("mini-program".equals(request.getHeader("X-Client-Type")),400,"请在微信小程序内付款");
        return ApiResponse.ok(payments.debitVirtual(actor,id,body,(String)request.getAttribute("verifiedClientIp")),request);
    }
    @PostMapping("/payments/{id}/wechat-virtual/refund") ApiResponse<?> refundVirtual(@AuthenticationPrincipal Actor actor,
            @PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest request) {
        require("mini-program".equals(request.getHeader("X-Client-Type")),400,"请在微信小程序内办理金币退款");
        return ApiResponse.ok(payments.refundVirtual(actor,id,body,(String)request.getAttribute("verifiedClientIp")),request);
    }
    @GetMapping("/payments/wechat-virtual/refund-session") ApiResponse<?> refundSession(@AuthenticationPrincipal Actor actor,HttpServletRequest request){
        require("mini-program".equals(request.getHeader("X-Client-Type")),400,"请在微信小程序内办理金币退款");
        return ApiResponse.ok(payments.virtualRefundSession(actor),request);
    }
    @PostMapping("/payments/wechat-virtual/refund-session") ApiResponse<?> refreshRefundSession(@AuthenticationPrincipal Actor actor,
            @RequestBody Map<String,Object> body,HttpServletRequest request){
        require("mini-program".equals(request.getHeader("X-Client-Type")),400,"请在微信小程序内办理金币退款");
        return ApiResponse.ok(payments.refreshVirtualRefundSession(actor,body,(String)request.getAttribute("verifiedClientIp")),request);
    }
    @GetMapping("/payments/{id}") ApiResponse<?> get(@AuthenticationPrincipal Actor a,@PathVariable String id,HttpServletRequest r){return ApiResponse.ok(payments.get(a,id),r);}
    @PostMapping("/payments/notify/{channel}") ResponseEntity<?> notify(@PathVariable String channel,@RequestHeader Map<String,String> headers,@RequestBody byte[] body){
        payments.notify(channel,headers,body);
        return channel.equals("alipay")?ResponseEntity.ok("success"):ResponseEntity.ok(Map.of("code","SUCCESS","message","成功"));
    }
}
