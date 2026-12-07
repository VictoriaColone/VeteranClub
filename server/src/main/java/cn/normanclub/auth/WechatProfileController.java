package cn.normanclub.auth;

import cn.normanclub.common.ApiResponse;
import cn.normanclub.security.Actor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Nickname and avatar of the WeChat account bound to the current mini-program user. */
@RestController
@RequestMapping("/v1/account/wechat-profile")
class WechatProfileController {
    private final WechatLoginService login;

    WechatProfileController(WechatLoginService login) {
        this.login=login;
    }

    @GetMapping ApiResponse<?> get(@AuthenticationPrincipal Actor actor,HttpServletRequest request) {
        return ApiResponse.ok(login.profile(actor),request);
    }

    @PostMapping ApiResponse<?> save(@AuthenticationPrincipal Actor actor,@RequestBody Map<String,Object> body,HttpServletRequest request) {
        return ApiResponse.ok(login.saveProfile(actor,body),request);
    }
}
