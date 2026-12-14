package com.cudx.cloud.auth.dto;

/**
 * OAuth2 令牌刷新响应对象。
 *
 * @param accessToken  新的 RS256 访问令牌
 * @param refreshToken 新的刷新令牌
 * @param tokenType    令牌类型（固定 {@code Bearer}）
 * @param expiresIn    新访问令牌有效期（秒）
 */
public record OAuth2TokenResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn
) {
}
