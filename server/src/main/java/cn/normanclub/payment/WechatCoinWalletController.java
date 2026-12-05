package cn.normanclub.payment;

import cn.normanclub.common.ApiResponse;
import cn.normanclub.common.Inputs;
import cn.normanclub.security.Actor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import static cn.normanclub.common.ApiException.require;

@RestController
@RequestMapping("/v1/wallet/wechat-coins")
class WechatCoinWalletController {
    private final WechatCoinWalletService wallet;
    WechatCoinWalletController(WechatCoinWalletService wallet) { this.wallet=wallet; }

    @GetMapping("/capability") ApiResponse<?> capability(@AuthenticationPrincipal Actor actor,HttpServletRequest request) {
        mini(actor,request); return ApiResponse.ok(Map.of("enabled",wallet.enabled()),request);
    }
    @PostMapping("/balance") ApiResponse<?> balance(@AuthenticationPrincipal Actor actor,@RequestBody Map<String,Object> body,HttpServletRequest request) {
        mini(actor,request); var input=new Inputs(body,"loginCode");
        return ApiResponse.ok(Map.of("balanceCoins",wallet.balance(actor,input.text("loginCode",1,256),(String)request.getAttribute("verifiedClientIp"))),request);
    }
    @PostMapping("/recharges") ApiResponse<?> create(@AuthenticationPrincipal Actor actor,@RequestBody Map<String,Object> body,
            @RequestHeader(value="Idempotency-Key",required=false) String key,HttpServletRequest request) {
        mini(actor,request); var input=new Inputs(body,"coins","loginCode");
        return ApiResponse.ok(wallet.create(actor,input.integer("coins",1,1000),input.text("loginCode",1,256),key),request);
    }
    @GetMapping("/recharges") ApiResponse<?> recent(@AuthenticationPrincipal Actor actor,HttpServletRequest request) {
        mini(actor,request); return ApiResponse.ok(wallet.recent(actor),request);
    }
    @GetMapping("/recharges/{id}") ApiResponse<?> detail(@AuthenticationPrincipal Actor actor,@PathVariable String id,HttpServletRequest request) {
        mini(actor,request); return ApiResponse.ok(wallet.detail(actor,id),request);
    }
    private void mini(Actor actor,HttpServletRequest request) {
        actor.user(); require(actor.bearer() && "user".equals(actor.audience()) && request.getHeader("Origin")==null
            && "user".equals(request.getHeader("X-Session-Audience")) && "mini-program".equals(request.getHeader("X-Client-Type")),
            403,"请从微信小程序使用本人账号操作");
    }
}
