package cn.normanclub.auth;

import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import cn.normanclub.common.ApiResponse;
import cn.normanclub.security.Actor;

@RestController
@RequestMapping("/v1/account/profile")
public class AccountProfileController {
    private final AccountProfileService profiles;

    public AccountProfileController(AccountProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping ApiResponse<?> get(@AuthenticationPrincipal Actor actor, HttpServletRequest request) {
        return ApiResponse.ok(profiles.get(actor),request);
    }

    @PatchMapping ApiResponse<?> update(@AuthenticationPrincipal Actor actor,
            @RequestBody Map<String,Object> fields, HttpServletRequest request) {
        return ApiResponse.ok(profiles.update(actor,fields),request);
    }
}
