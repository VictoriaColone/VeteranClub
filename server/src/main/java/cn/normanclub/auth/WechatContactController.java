package cn.normanclub.auth;

import cn.normanclub.common.ApiResponse;
import cn.normanclub.security.Actor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/account/wechat-contact")
class WechatContactController {
    private final WechatLoginService login;

    WechatContactController(WechatLoginService login) {
        this.login=login;
    }

    @GetMapping ApiResponse<?> get(@AuthenticationPrincipal Actor actor,HttpServletRequest request) {
        return ApiResponse.ok(login.contact(actor),request);
    }

    @PostMapping ApiResponse<?> save(@AuthenticationPrincipal Actor actor,@RequestBody Map<String,Object> body,HttpServletRequest request) {
        return ApiResponse.ok(login.saveContact(actor,body),request);
    }
}
