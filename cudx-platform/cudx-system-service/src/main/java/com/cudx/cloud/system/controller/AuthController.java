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

    /**
     * 构造方法，注入 RBAC 业务服务。
     *
     * @param rbacService 系统 RBAC 服务
     */
    public AuthController(SystemRbacService rbacService) {
        this.rbacService = rbacService;
    }

    /**
     * 用户登录请求参数。
     *
     * @param username 登录用户名
     * @param password 登录明文密码
     */
    public record LoginRequest(String username, String password) {}

    /**
     * 修改密码请求参数。
     *
     * @param oldPassword 原密码
     * @param newPassword 新密码
     */
    public record ChangePasswordRequest(String oldPassword, String newPassword) {}

    /**
     * 校验用户名和密码并签发访问令牌。
     *
     * @param req 登录请求体
     * @return 包含 JWT 令牌与当前用户画像的登录结果
     */
    @PostMapping("/login")
    public R<SystemRbacService.LoginResult> login(@RequestBody LoginRequest req) {
        return R.ok(rbacService.login(req.username(), req.password()));
    }

    /**
     * 获取当前登录用户信息并在响应头刷新最新 JWT 令牌。
     *
     * @param userId   网关注入的当前用户 ID 请求头
     * @param response HTTP 响应对象，用于回写 {@code X-Refresh-Token} 响应头
     * @return 当前登录用户最新画像
     */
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

    /**
     * 修改当前登录用户的密码。
     *
     * @param userId 网关注入的当前用户 ID 请求头
     * @param req    修改密码请求体
     * @return 空结果响应
     */
    @PostMapping("/password")
    public R<Void> changePassword(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ID, required = false) String userId,
            @RequestBody ChangePasswordRequest req
    ) {
        rbacService.changePassword(userId, req.oldPassword(), req.newPassword());
        return R.ok(null);
    }
}
