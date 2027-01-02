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
    default OAuth2LoginResponse login(String username, String password) {
        return login(username, password, null);
    }

    /**
     * 校验人机验证票据与用户名密码并签发标准 RS256 OAuth2 访问令牌与刷新令牌。
     *
     * @param username     登录用户名
     * @param password     登录明文密码
     * @param captchaToken 一次性人机验证票据（按当前人机验证策略决定是否必填）
     * @return 包含双令牌与用户画像的登录结果
     */
    OAuth2LoginResponse login(String username, String password, String captchaToken);

    /**
     * 使用 Refresh Token 换取最新的 RS256 访问令牌与轮换后的刷新令牌（同步刷新最新角色权限）。
     *
     * @param refreshToken 刷新令牌
     * @return 新签发的双令牌结果
     */
    OAuth2TokenResponse refresh(String refreshToken);

    /**
     * 切换当前用户的激活组织身份：校验目标组织任职后，撤销旧会话并换签新 RS256 双令牌与目标组织画像。
     *
     * @param cmd 切换组织命令
     * @return 新激活组织下的双令牌与用户画像
     */
    OAuth2LoginResponse switchOrg(SwitchOrgCommand cmd);

    /**
     * 切换激活组织命令参数。
     *
     * @param userId       当前用户主键 ID
     * @param targetOrgId  目标组织主键 ID
     * @param accessToken  当前访问令牌（用于立即撤销旧会话）
     * @param refreshToken 当前刷新令牌（可选）
     */
    record SwitchOrgCommand(
            String userId,
            java.util.UUID targetOrgId,
            String accessToken,
            String refreshToken
    ) {
    }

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
