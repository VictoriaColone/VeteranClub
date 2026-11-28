package cn.normanclub.payment;

import cn.normanclub.common.ApiResponse;
import cn.normanclub.security.Actor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1")
class WechatVirtualSandboxController {
    private final WechatVirtualSandboxService sandbox;

    WechatVirtualSandboxController(WechatVirtualSandboxService sandbox) {
        this.sandbox = sandbox;
    }

    @GetMapping("/payments/wechat-virtual-sandbox")
    ApiResponse<?> available(@AuthenticationPrincipal Actor actor, HttpServletRequest request) {
        return ApiResponse.ok(Map.of("enabled", sandbox.available(actor)), request);
    }

    @PostMapping("/orders/{id}/wechat-virtual-sandbox")
    ApiResponse<?> prepare(@AuthenticationPrincipal Actor actor, @PathVariable String id,
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return ApiResponse.ok(sandbox.prepare(actor, id, body), request);
    }

    @PostMapping("/orders/{id}/wechat-virtual-sandbox/status")
    ApiResponse<?> status(@AuthenticationPrincipal Actor actor, @PathVariable String id,
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return ApiResponse.ok(sandbox.status(actor, id, body), request);
    }
}
