package com.cudx.cloud.auth.security;

import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;

/** 支持跨实例单次消费刷新令牌的授权仓库。 */
public interface RotatingAuthorizationService extends OAuth2AuthorizationService {

    /**
     * 在新授权保存后尝试独占消费原刷新令牌，未成功时调用方须撤回新授权。
     *
     * @param existing 原授权
     * @param renewed 已保存的新授权
     * @return 当前请求是否取得续签资格
     */
    boolean consumeRefreshToken(OAuth2Authorization existing, OAuth2Authorization renewed);
}
