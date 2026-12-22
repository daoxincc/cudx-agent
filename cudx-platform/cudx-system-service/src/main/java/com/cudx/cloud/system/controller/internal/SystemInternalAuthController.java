package com.cudx.cloud.system.controller.internal;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.system.service.SystemAuthService;
import com.cudx.cloud.system.service.SystemUserService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 内部认证桥接控制器（仅限微服务内网调用，网关已禁止外部访问 {@code /api/v1/system/internal/**}）。
 */
@Hidden
@RestController
@RequestMapping("/system/internal/auth")
public class SystemInternalAuthController {

    private final SystemAuthService authService;
    private final SystemUserService userService;

    /**
     * 构造方法，注入认证服务与用户管理服务。
     *
     * @param authService 系统认证服务
     * @param userService 系统用户服务
     */
    public SystemInternalAuthController(SystemAuthService authService, SystemUserService userService) {
        this.authService = authService;
        this.userService = userService;
    }

    /**
     * 按用户名查询认证凭据与默认主组织权限快照（供 {@code cudx-auth-service} 内部登录调用）。
     *
     * @param username 登录用户名
     * @return 用户认证详情
     */
    @GetMapping("/user/{username}")
    public R<SystemAuthService.UserAuthDetails> loadUserByUsername(@PathVariable("username") String username) {
        return R.ok(authService.loadUserAuthByUsername(username));
    }

    /**
     * 按用户 ID 与指定组织 ID 校验任职并加载该激活组织下的认证与权限快照（供 {@code cudx-auth-service} 切换组织与续期调用）。
     *
     * @param userId 用户主键 ID
     * @param orgId  目标激活组织 ID（可为空，为空时优先恢复上次激活组织，其次回退首个有效组织）
     * @param strict 是否严格校验目标组织存在有效任职（切换组织时为 {@code true} 并持久化上次激活组织）
     * @return 目标组织下的认证详情
     */
    @GetMapping("/user-id/{userId}")
    public R<SystemAuthService.UserAuthDetails> loadUserByIdAndOrg(
            @PathVariable("userId") UUID userId,
            @RequestParam(value = "orgId", required = false) UUID orgId,
            @RequestParam(value = "strict", defaultValue = "false") boolean strict) {
        return R.ok(authService.loadUserAuthByUserIdAndOrg(userId, orgId, strict));
    }

    /**
     * 按用户 ID 与激活组织 ID 查询完整用户画像（供 {@code cudx-auth-service} 登录/切换组织响应组装）。
     *
     * @param userId 用户主键 ID
     * @param orgId  当前激活组织 ID（可为空）
     * @return 用户完整画像
     */
    @GetMapping("/profile/{userId}")
    public R<SystemAuthService.UserProfile> getUserProfile(
            @PathVariable("userId") String userId,
            @RequestParam(value = "orgId", required = false) UUID orgId) {
        return R.ok(authService.getUserProfile(userId, orgId));
    }

    /**
     * 查询指定租户下全部启用状态用户的 ID 列表（供站内信通知中心全员发送展开收件人使用）。
     *
     * @param tenantId 租户 ID（为空时默认 default）
     * @return 活跃用户 ID 字符串列表
     */
    @GetMapping("/active-user-ids")
    public R<List<String>> listActiveUserIds(
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        return R.ok(userService.listActiveUserIds(tenantId));
    }
}
