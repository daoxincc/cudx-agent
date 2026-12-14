package com.cudx.cloud.auth.security;

import com.cudx.cloud.common.security.OAuth2SessionConstants;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationGrantAuthenticationToken;

import java.io.Serial;
import java.util.Map;
import java.util.Set;

/**
 * 自定义 OAuth2 密码模式（{@code urn:ietf:params:oauth:grant-type:password}）认证令牌。
 */
public class PasswordGrantAuthenticationToken extends OAuth2AuthorizationGrantAuthenticationToken {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 自定义密码模式授权类型常量。 */
    public static final AuthorizationGrantType PASSWORD_GRANT_TYPE =
            new AuthorizationGrantType(OAuth2SessionConstants.GRANT_TYPE_PASSWORD);

    private final String username;
    private final String password;
    private final Set<String> scopes;

    /**
     * 构造密码模式认证令牌。
     *
     * @param clientPrincipal 已认证的 OAuth2 客户端主体
     * @param username        登录用户名
     * @param password        登录明文密码
     * @param scopes          申请的权限范围集合
     */
    public PasswordGrantAuthenticationToken(
            Authentication clientPrincipal,
            String username,
            String password,
            Set<String> scopes
    ) {
        super(PASSWORD_GRANT_TYPE, clientPrincipal, Map.of());
        this.username = username;
        this.password = password;
        this.scopes = scopes != null ? Set.copyOf(scopes) : Set.of();
    }

    /**
     * 获取登录用户名。
     *
     * @return 用户名
     */
    public String getUsername() {
        return username;
    }

    /**
     * 获取登录明文密码。
     *
     * @return 密码
     */
    public String getPassword() {
        return password;
    }

    /**
     * 获取申请的权限范围集合。
     *
     * @return 不可变权限范围集合
     */
    public Set<String> getScopes() {
        return scopes;
    }
}
