package com.cudx.cloud.auth.dto;

import java.util.Map;

/**
 * 兼容前端工作台的 OAuth2 登录响应对象。
 *
 * @param accessToken  RS256 OAuth2 访问令牌
 * @param refreshToken OAuth2 刷新令牌（存 Redis）
 * @param tokenType    令牌类型（固定 {@code Bearer}）
 * @param expiresIn    访问令牌有效期（秒）
 * @param user         当前用户画像
 */
public record OAuth2LoginResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn,
        Map<String, Object> user
) {
}
