package com.cudx.cloud.auth.controller;

import com.cudx.cloud.auth.service.AuthSessionPolicyService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登录会话与令牌有效期策略管理控制器。
 */
@Tag(name = "认证会话策略")
@RestController
@RequestMapping("/auth/sessions/policy")
public class AuthSessionPolicyController {

    private final AuthSessionPolicyService sessionPolicyService;

    /**
     * 构造认证会话策略控制器。
     *
     * @param sessionPolicyService 会话策略服务
     */
    public AuthSessionPolicyController(AuthSessionPolicyService sessionPolicyService) {
        this.sessionPolicyService = sessionPolicyService;
    }

    /**
     * 查询当前生效的访问令牌与刷新令牌有效期配置。
     *
     * @return 会话令牌有效期策略
     */
    @Operation(summary = "查询登录会话令牌有效期策略")
    @RequirePermission("menu:audit:login-logs")
    @GetMapping
    public R<AuthSessionPolicyService.SessionPolicySnapshot> getSessionPolicy() {
        return R.ok(sessionPolicyService.getPolicy());
    }

    /**
     * 更新访问令牌与刷新令牌有效期配置（对后续新签发与刷新令牌即时生效）。
     *
     * @param request 有效期更新请求体
     * @return 更新后的会话令牌有效期策略
     */
    @Operation(summary = "更新登录会话令牌有效期策略")
    @RequirePermission("sys:user:edit")
    @PutMapping
    public R<AuthSessionPolicyService.SessionPolicySnapshot> updateSessionPolicy(
            @RequestBody AuthSessionPolicyService.UpdateSessionPolicyCommand request) {
        return R.ok(sessionPolicyService.updatePolicy(request));
    }
}
