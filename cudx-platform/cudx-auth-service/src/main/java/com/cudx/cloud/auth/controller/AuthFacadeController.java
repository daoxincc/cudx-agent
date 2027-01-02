package com.cudx.cloud.auth.controller;

import com.cudx.cloud.auth.dto.OAuth2LoginResponse;
import com.cudx.cloud.auth.dto.OAuth2TokenResponse;
import com.cudx.cloud.auth.service.AuthFacadeService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * OAuth2 认证门面控制器（提供前端工作台登录、刷新、登出撤销与管理员强制踢人接口）。
 */
@Tag(name = "OAuth2 认证中心", description = "标准 OAuth2 令牌签发、刷新、注销与在线会话管理")
@RestController
@RequestMapping("/auth")
public class AuthFacadeController {

    private final AuthFacadeService authFacadeService;

    /**
     * 构造方法，注入 OAuth2 认证门面服务。
     *
     * @param authFacadeService OAuth2 认证门面服务
     */
    public AuthFacadeController(AuthFacadeService authFacadeService) {
        this.authFacadeService = authFacadeService;
    }

    /**
     * 用户名密码登录请求体。
     *
     * @param username     登录用户名
     * @param password     登录明文密码
     * @param captchaToken 一次性人机验证票据（可选，取决于当前人机验证策略）
     */
    public record LoginRequest(String username, String password, String captchaToken) {
    }

    /**
     * 刷新令牌请求体。
     *
     * @param refreshToken OAuth2 刷新令牌
     */
    public record RefreshRequest(String refreshToken) {
    }

    /**
     * 登出请求体。
     *
     * @param refreshToken 可选刷新令牌
     */
    public record LogoutRequest(String refreshToken) {
    }

    /**
     * 切换激活组织请求体。
     *
     * @param targetOrgId  目标组织主键 ID
     * @param refreshToken 当前刷新令牌（可选，用于一并撤销旧刷新令牌）
     */
    public record SwitchOrgRequest(UUID targetOrgId, String refreshToken) {
    }

    /**
     * 校验账号密码并签发标准 RS256 OAuth2 双令牌与用户画像。
     *
     * @param req 登录请求体
     * @return 包含 RS256 访问令牌、刷新令牌与用户画像的登录结果
     */
    @Operation(summary = "账号密码登录（签发 OAuth2 RS256 双令牌）")
    @PostMapping("/login")
    public R<OAuth2LoginResponse> login(@RequestBody LoginRequest req) {
        return R.ok(authFacadeService.login(req.username(), req.password(), req.captchaToken()));
    }

    /**
     * 使用 OAuth2 刷新令牌换取新访问令牌并同步最新角色权限。
     *
     * @param req 刷新令牌请求体
     * @return 新签发的双令牌结果
     */
    @Operation(summary = "刷新 OAuth2 访问令牌")
    @PostMapping("/refresh")
    public R<OAuth2TokenResponse> refresh(@RequestBody RefreshRequest req) {
        return R.ok(authFacadeService.refresh(req.refreshToken()));
    }

    /**
     * 切换当前登录用户的激活组织身份，撤销旧会话并换签新 RS256 双令牌与目标组织完整画像。
     *
     * @param userId        网关注入的当前用户 ID
     * @param authorization 当前 Bearer 访问令牌
     * @param req           切换组织请求体
     * @return 新激活组织下的双令牌与用户画像
     */
    @Operation(summary = "切换当前激活组织身份（换签 OAuth2 令牌）")
    @PostMapping("/switch-org")
    public R<OAuth2LoginResponse> switchOrg(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ID, required = false) String userId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody SwitchOrgRequest req
    ) {
        return R.ok(authFacadeService.switchOrg(new AuthFacadeService.SwitchOrgCommand(
                userId,
                req != null ? req.targetOrgId() : null,
                authorization,
                req != null ? req.refreshToken() : null
        )));
    }

    /**
     * 主动登出并立即撤销 Redis 中的活跃会话与刷新令牌。
     *
     * @param authorization 请求头中的 Bearer 访问令牌
     * @param req           可选请求体（携带 refreshToken）
     * @return 空成功响应
     */
    @Operation(summary = "退出登录并撤销 Redis 会话")
    @PostMapping("/logout")
    public R<Void> logout(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) LogoutRequest req
    ) {
        authFacadeService.logout(authorization, req != null ? req.refreshToken() : null);
        return R.ok(null);
    }

    /**
     * 管理员强制下线指定用户的全部活跃会话。
     *
     * @param userId 目标用户主键 ID
     * @return 已撤销会话统计
     */
    @Operation(summary = "强制下线指定用户的全部活跃会话")
    @RequirePermission("sys:user:edit")
    @DeleteMapping("/sessions/{userId}")
    public R<Map<String, Object>> kickOutUser(@PathVariable("userId") String userId) {
        long revoked = authFacadeService.kickOutUser(userId);
        return R.ok(Map.of("userId", userId, "revokedSessions", revoked));
    }
}
