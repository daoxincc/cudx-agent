package com.cudx.cloud.auth.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link PasswordGrantAuthenticationProvider} OAuth2 密码模式认证与令牌签发单元测试。
 */
@ExtendWith(MockitoExtension.class)
class PasswordGrantAuthenticationProviderTest {

    @Mock
    private OAuth2AuthorizationService authorizationService;

    @Mock
    private OAuth2TokenGenerator<OAuth2Token> tokenGenerator;

    @Mock
    private CudxUserDetailsService userDetailsService;

    @Mock
    private PasswordEncoder passwordEncoder;

    private PasswordGrantAuthenticationProvider provider;

    @BeforeEach
    void setUp() {
        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return "http://cudx-auth-service";
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return AuthorizationServerSettings.builder().build();
            }
        });
        provider = new PasswordGrantAuthenticationProvider(
                authorizationService, tokenGenerator, userDetailsService, passwordEncoder);
    }

    @AfterEach
    void tearDown() {
        AuthorizationServerContextHolder.resetContext();
    }

    @Test
    @DisplayName("客户端未授权 password grant 时抛出 UNAUTHORIZED_CLIENT")
    void authenticate_rejectsUnauthorizedClient() {
        RegisteredClient client = RegisteredClient.withId("c-1")
                .clientId("readonly-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("read")
                .build();
        OAuth2ClientAuthenticationToken clientAuth = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "secret");
        PasswordGrantAuthenticationToken token = new PasswordGrantAuthenticationToken(
                clientAuth, "alice", "Pass@123", Set.of("read"));

        OAuth2AuthenticationException ex = assertThrows(OAuth2AuthenticationException.class,
                () -> provider.authenticate(token));
        assertEquals(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT, ex.getError().getErrorCode());
    }

    @Test
    @DisplayName("用户不存在、被禁用或密码错误时拒绝签发并抛出 INVALID_GRANT")
    void authenticate_rejectsInvalidUserOrPassword() {
        OAuth2ClientAuthenticationToken clientAuth = validClientAuth();

        when(userDetailsService.loadUserByUsername("ghost"))
                .thenThrow(new UsernameNotFoundException("not found"));
        OAuth2AuthenticationException notFoundEx = assertThrows(OAuth2AuthenticationException.class,
                () -> provider.authenticate(new PasswordGrantAuthenticationToken(
                        clientAuth, "ghost", "123456", Set.of())));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, notFoundEx.getError().getErrorCode());

        UserDetails disabledUser = User.withUsername("disabled")
                .password("pbkdf2$hash")
                .disabled(true)
                .authorities("ROLE_USER")
                .build();
        when(userDetailsService.loadUserByUsername("disabled")).thenReturn(disabledUser);
        OAuth2AuthenticationException disabledEx = assertThrows(OAuth2AuthenticationException.class,
                () -> provider.authenticate(new PasswordGrantAuthenticationToken(
                        clientAuth, "disabled", "123456", Set.of())));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, disabledEx.getError().getErrorCode());
        assertTrue(disabledEx.getError().getDescription().contains("禁用"));

        UserDetails activeUser = User.withUsername("alice")
                .password("pbkdf2$hash")
                .authorities("ROLE_USER")
                .build();
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(activeUser);
        when(passwordEncoder.matches("wrong", "pbkdf2$hash")).thenReturn(false);
        OAuth2AuthenticationException badPwdEx = assertThrows(OAuth2AuthenticationException.class,
                () -> provider.authenticate(new PasswordGrantAuthenticationToken(
                        clientAuth, "alice", "wrong", Set.of())));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, badPwdEx.getError().getErrorCode());
        verify(authorizationService, never()).save(any());
    }

    @Test
    @DisplayName("凭据校验通过后签发 AccessToken 与 RefreshToken 并持久化 OAuth2Authorization")
    void authenticate_issuesTokensAndSavesAuthorization() {
        OAuth2ClientAuthenticationToken clientAuth = validClientAuth();
        UserDetails activeUser = User.withUsername("alice")
                .password("pbkdf2$hash")
                .authorities("ROLE_ADMIN")
                .build();
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(activeUser);
        when(passwordEncoder.matches("Pass@2026", "pbkdf2$hash")).thenReturn(true);

        Instant now = Instant.now();
        OAuth2AccessToken generatedAccess = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER, "access-token-value", now, now.plusSeconds(3600), Set.of("openid", "api"));
        OAuth2RefreshToken generatedRefresh = new OAuth2RefreshToken(
                "refresh-token-value", now, now.plusSeconds(86400));

        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenAnswer(inv -> {
            OAuth2TokenContext ctx = inv.getArgument(0);
            if (OAuth2TokenType.ACCESS_TOKEN.equals(ctx.getTokenType())) {
                return generatedAccess;
            }
            if (OAuth2TokenType.REFRESH_TOKEN.equals(ctx.getTokenType())) {
                return generatedRefresh;
            }
            return null;
        });

        Authentication result = provider.authenticate(
                new PasswordGrantAuthenticationToken(clientAuth, "alice", "Pass@2026", Set.of()));

        assertTrue(result instanceof OAuth2AccessTokenAuthenticationToken);
        OAuth2AccessTokenAuthenticationToken tokenResult = (OAuth2AccessTokenAuthenticationToken) result;
        assertEquals("access-token-value", tokenResult.getAccessToken().getTokenValue());
        assertNotNull(tokenResult.getRefreshToken());
        assertEquals("refresh-token-value", tokenResult.getRefreshToken().getTokenValue());

        ArgumentCaptor<OAuth2Authorization> authCaptor = ArgumentCaptor.forClass(OAuth2Authorization.class);
        verify(authorizationService).save(authCaptor.capture());
        assertEquals("alice", authCaptor.getValue().getPrincipalName());
        assertEquals(Set.of("openid", "api"), authCaptor.getValue().getAuthorizedScopes());
    }

    private OAuth2ClientAuthenticationToken validClientAuth() {
        RegisteredClient client = RegisteredClient.withId("c-web")
                .clientId("cudx-web")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .scope("openid")
                .scope("api")
                .build();
        return new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "web-secret");
    }

    /** 已启用刷新授权时，签发失败不得静默保存只有访问令牌的授权。 */
    @Test
    void rejectsIncompleteTokenPair() {
        var user = User.withUsername("alice").password("pbkdf2$hash").authorities("ROLE_ADMIN").build();
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(user);
        when(passwordEncoder.matches("Pass@2026", "pbkdf2$hash")).thenReturn(true);
        Instant now = Instant.now();
        var access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "new-access", now, now.plusSeconds(60));
        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenReturn(access).thenReturn(null);
        var request = new PasswordGrantAuthenticationToken(validClientAuth(), "alice", "Pass@2026", Set.of());
        var error = assertThrows(OAuth2AuthenticationException.class, () -> provider.authenticate(request));
        assertEquals(OAuth2ErrorCodes.SERVER_ERROR, error.getError().getErrorCode());
        verify(authorizationService, never()).save(any());
    }

    /** 请求范围中只要包含未登记项，就不能继续验证用户或签发部分授权。 */
    @Test
    void rejectsUnregisteredScopesBeforeLoadingUser() {
        for (var scopes : List.of(Set.of("unregistered"), Set.of("api", "unregistered"))) {
            var request = new PasswordGrantAuthenticationToken(validClientAuth(), "alice", "Pass@2026", scopes);
            var error = assertThrows(OAuth2AuthenticationException.class, () -> provider.authenticate(request));
            assertEquals(OAuth2ErrorCodes.INVALID_SCOPE, error.getError().getErrorCode());
        }
        verifyNoInteractions(userDetailsService, passwordEncoder, authorizationService, tokenGenerator);
    }
}
