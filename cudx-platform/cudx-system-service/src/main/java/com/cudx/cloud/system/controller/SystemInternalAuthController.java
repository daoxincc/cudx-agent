package com.cudx.cloud.system.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.system.service.SystemRbacService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部认证桥接控制器（仅限微服务内网调用，网关已禁止外部访问 {@code /api/v1/system/internal/**}）。
 */
@Hidden
@RestController
@RequestMapping("/api/v1/system/internal/auth")
public class SystemInternalAuthController {

    private final SystemRbacService rbacService;

    /**
     * 构造方法，注入 RBAC 业务服务。
     *
     * @param rbacService 系统 RBAC 服务
     */
    public SystemInternalAuthController(SystemRbacService rbacService) {
        this.rbacService = rbacService;
    }

    /**
     * 按用户名查询认证凭据与权限快照（供 {@code cudx-auth-service} 内部调用）。
     *
     * @param username 登录用户名
     * @return 用户认证详情
     */
    @GetMapping("/user/{username}")
    public R<SystemRbacService.UserAuthDetails> loadUserByUsername(@PathVariable("username") String username) {
        return R.ok(rbacService.loadUserAuthByUsername(username));
    }

    /**
     * 按用户 ID 查询完整用户画像（供 {@code cudx-auth-service} 登录响应组装）。
     *
     * @param userId 用户主键 ID
     * @return 用户完整画像
     */
    @GetMapping("/profile/{userId}")
    public R<SystemRbacService.UserProfile> getUserProfile(@PathVariable("userId") String userId) {
        return R.ok(rbacService.getUserProfile(userId));
    }
}
