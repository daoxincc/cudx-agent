package com.cudx.cloud.system.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.system.service.SystemRbacService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证与当前用户会话接口。
 */
@Tag(name = "认证管理", description = "登录认证、当前用户信息与修改密码")
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final SystemRbacService rbacService;

    public AuthController(SystemRbacService rbacService) {
        this.rbacService = rbacService;
    }

    public record LoginRequest(String username, String password) {}
    public record ChangePasswordRequest(String oldPassword, String newPassword) {}

    @PostMapping("/login")
    public R<SystemRbacService.LoginResult> login(@RequestBody LoginRequest req) {
        return R.ok(rbacService.login(req.username(), req.password()));
    }

    @GetMapping("/me")
    public R<SystemRbacService.UserProfile> me(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ID, required = false) String userId,
            jakarta.servlet.http.HttpServletResponse response
    ) {
        SystemRbacService.LoginResult refreshed = rbacService.refreshSession(userId);
        // 通过响应头自动同步包含最新角色与权限的 JWT，避免权限变更后刷新页面仍携带旧 Token 触发 403
        response.setHeader("X-Refresh-Token", refreshed.accessToken());
        return R.ok(refreshed.user());
    }

    @PostMapping("/password")
    public R<Void> changePassword(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ID, required = false) String userId,
            @RequestBody ChangePasswordRequest req
    ) {
        rbacService.changePassword(userId, req.oldPassword(), req.newPassword());
        return R.ok(null);
    }
}
