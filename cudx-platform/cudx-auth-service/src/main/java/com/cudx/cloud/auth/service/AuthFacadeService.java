package com.cudx.cloud.auth.service;

import com.cudx.cloud.auth.dto.OAuth2LoginResponse;
import com.cudx.cloud.auth.dto.OAuth2TokenResponse;

/**
 * 面向前端工作台的 OAuth2 认证门面服务接口（登录签发、令牌刷新、登出撤销、强制踢人）。
 */
public interface AuthFacadeService {

    /**
     * 校验用户名密码并签发标准 RS256 OAuth2 访问令牌与刷新令牌。
     *
     * @param username 登录用户名
     * @param password 登录明文密码
     * @return 包含双令牌与用户画像的登录结果
     */
    OAuth2LoginResponse login(String username, String password);

    /**
     * 使用 Refresh Token 换取最新的 RS256 访问令牌与轮换后的刷新令牌（同步刷新最新角色权限）。
     *
     * @param refreshToken 刷新令牌
     * @return 新签发的双令牌结果
     */
    OAuth2TokenResponse refresh(String refreshToken);

    /**
     * 注销当前会话：立即撤销 Redis 中的访问令牌会话与授权记录。
     *
     * @param accessToken  当前访问令牌（可选）
     * @param refreshToken 当前刷新令牌（可选）
     */
    void logout(String accessToken, String refreshToken);

    /**
     * 管理员强制下线指定用户的全部活跃会话。
     *
     * @param userId 目标用户主键 ID
     * @return 被撤销的活跃会话数量
     */
    long kickOutUser(String userId);
}
