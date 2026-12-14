package com.cudx.cloud.auth.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 从 {@code POST /oauth2/token} 请求中解析自定义密码模式参数的转换器。
 */
public class PasswordGrantAuthenticationConverter implements AuthenticationConverter {

    /**
     * 当 {@code grant_type} 为 {@code urn:ietf:params:oauth:grant-type:password} 时，构造密码模式认证令牌。
     *
     * @param request HTTP 请求
     * @return 密码模式认证令牌；非本模式请求返回 {@code null}
     */
    @Override
    public Authentication convert(HttpServletRequest request) {
        String grantType = request.getParameter(OAuth2ParameterNames.GRANT_TYPE);
        if (!PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE.getValue().equals(grantType)) {
            return null;
        }
        Authentication clientPrincipal = SecurityContextHolder.getContext().getAuthentication();
        String username = request.getParameter("username");
        String password = request.getParameter("password");
        if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_REQUEST);
        }
        String scopeParam = request.getParameter(OAuth2ParameterNames.SCOPE);
        Set<String> scopes = StringUtils.hasText(scopeParam)
                ? Arrays.stream(scopeParam.trim().split("\\s+")).collect(Collectors.toSet())
                : Set.of();
        return new PasswordGrantAuthenticationToken(clientPrincipal, username.trim(), password, scopes);
    }
}
