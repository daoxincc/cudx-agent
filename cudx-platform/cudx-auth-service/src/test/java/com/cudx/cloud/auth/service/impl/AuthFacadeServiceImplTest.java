package com.cudx.cloud.auth.service.impl;

import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.audit.dto.LoginAuditEventRequest;
import com.cudx.cloud.api.audit.enums.LoginAuditEventType;
import com.cudx.cloud.common.audit.AuditStatus;
import org.mockito.ArgumentCaptor;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.auth.dto.OAuth2LoginResponse;
import com.cudx.cloud.auth.dto.OAuth2TokenResponse;
import com.cudx.cloud.auth.security.CudxUserDetails;
import com.cudx.cloud.auth.security.CudxUserDetailsService;
import com.cudx.cloud.auth.security.OAuth2SessionService;
import com.cudx.cloud.auth.security.PasswordGrantAuthenticationToken;
import com.cudx.cloud.auth.security.RotatingAuthorizationService;
import com.cudx.cloud.auth.service.AuthFacadeService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.common.exception.BusinessException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link AuthFacadeServiceImpl} 登录、切换组织、刷新令牌、登出与踢人单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AuthFacadeServiceImplTest {

    @Mock
    private RegisteredClientRepository clientRepository;

    @Mock
    private RotatingAuthorizationService authorizationService;

    @Mock
    private OAuth2TokenGenerator<OAuth2Token> tokenGenerator;

    @Mock
    private CudxUserDetailsService userDetailsService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private SystemAuthClient systemAuthClient;

    @Mock
    private OAuth2SessionService sessionService;

    @Mock
    private AuditReporter auditReporter;

    private AuthFacadeServiceImpl service;

    @BeforeEach
    void setUp() {
        AuthorizationServerSettings settings = AuthorizationServerSettings.builder()
                .issuer("https://auth.cudx.local")
                .build();
        service = new AuthFacadeServiceImpl(
                clientRepository, authorizationService, tokenGenerator,
                userDetailsService, passwordEncoder, systemAuthClient,
                sessionService, settings, auditReporter, "cudx-web"
        );
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Forwarded-For", "10.0.0.1, 10.0.0.2");
        req.addHeader("User-Agent", "JUnit-Agent");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void login_validatesBlankAndProdDemoRestrictions() {
        BusinessException blankEx = assertThrows(BusinessException.class, () -> service.login(" ", "pwd"));
        assertEquals(400, blankEx.getHttpStatus());
        assertEquals(AuthErrorCode.CREDENTIALS_REQUIRED.messageCode(), blankEx.getMessageCode());

        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        service.setEnvironment(prodEnv);

        assertEquals(403,
                assertThrows(BusinessException.class, () -> service.login("dev", "Strong#Pass123")).getHttpStatus());
        assertEquals(403,
                assertThrows(BusinessException.class, () -> service.login("admin", "admin123")).getHttpStatus());
    }

    @Test
    void login_issuesTokensAndReportsAuditOnSuccess_andRejectsWrongPassword() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        CudxUserDetails user = sampleUser(userId, orgId, true);
        RegisteredClient client = webClient();

        when(userDetailsService.loadUserByUsername("alice")).thenReturn(user);
        when(passwordEncoder.matches("wrong", "{bcrypt}hash")).thenReturn(false);
        assertEquals(401,
                assertThrows(BusinessException.class, () -> service.login("alice", "wrong")).getHttpStatus());

        verifyNoInteractions(authorizationService, tokenGenerator, systemAuthClient);
        var failed = ArgumentCaptor.forClass(LoginAuditEventRequest.class);
        verify(auditReporter).recordLoginEvent(failed.capture());
        assertEquals(AuditStatus.FAILED, failed.getValue().status());
        assertNotNull(failed.getValue().failureReason());

        when(passwordEncoder.matches("Strong#123", "{bcrypt}hash")).thenReturn(true);
        when(clientRepository.findByClientId("cudx-web")).thenReturn(client);
        stubTokenGeneration(userId, orgId);
        when(systemAuthClient.getUserProfile(userId.toString(), orgId)).thenReturn(R.ok(Map.of("username", "alice")));

        OAuth2LoginResponse resp = service.login(" alice ", "Strong#123");

        assertEquals("access-jwt-value", resp.accessToken());
        assertEquals("refresh-token-value", resp.refreshToken());
        assertEquals("Bearer", resp.tokenType());
        assertEquals("alice", resp.user().get("username"));
        verify(authorizationService).save(any(OAuth2Authorization.class));
        var events = ArgumentCaptor.forClass(LoginAuditEventRequest.class);
        verify(auditReporter, org.mockito.Mockito.times(2)).recordLoginEvent(events.capture());
        for (var event : events.getAllValues()) {
            assertEquals(LoginAuditEventType.LOGIN, event.eventType());
            assertEquals(user.getTenantId(), event.tenantId());
            assertEquals(orgId, event.orgId());
            assertEquals(userId.toString(), event.userId());
            assertEquals("alice", event.username());
        }
        assertEquals(AuditStatus.SUCCESS, events.getValue().status());
        assertNull(events.getValue().failureReason());
    }

    @Test
    void switchOrg_revokesOldSessionAndIssuesNewTokens() {
        assertEquals(401,
                assertThrows(BusinessException.class, () -> service.switchOrg(null)).getHttpStatus());

        UUID userId = UUID.randomUUID();
        UUID targetOrg = UUID.randomUUID();
        assertEquals(400,
                assertThrows(BusinessException.class,
                        () -> service.switchOrg(new AuthFacadeService.SwitchOrgCommand(userId.toString(), null, null, null)))
                        .getHttpStatus());

        stubSwitchOrg(userId, targetOrg);
        var old = existingSession(webClient());
        when(authorizationService.findByToken("valid-refresh", OAuth2TokenType.REFRESH_TOKEN)).thenReturn(old);
        OAuth2LoginResponse resp = service.switchOrg(new AuthFacadeService.SwitchOrgCommand(
                userId.toString(), targetOrg, null, "valid-refresh"));
        assertEquals("access-jwt-value", resp.accessToken());
        var order = org.mockito.Mockito.inOrder(authorizationService);
        order.verify(authorizationService).save(any(OAuth2Authorization.class));
        order.verify(authorizationService).remove(old);
    }

    /**
     * 模拟目标组织资料加载和令牌签发成功。
     *
     * @param userId 用户标识
     * @param targetOrg 目标组织标识
     */
    private void stubSwitchOrg(UUID userId, UUID targetOrg) {
        CudxUserDetails targetUser = sampleUser(userId, targetOrg, true);
        when(userDetailsService.loadUserByIdAndOrg(userId, targetOrg, true)).thenReturn(targetUser);
        when(clientRepository.findByClientId("cudx-web")).thenReturn(webClient());
        stubTokenGeneration(userId, targetOrg);
        when(systemAuthClient.getUserProfile(userId.toString(), targetOrg)).thenReturn(R.ok(Map.of("activeOrgId", targetOrg.toString())));
    }

    /** 新组织授权未保存时应保留原会话且不记录成功审计。 */
    @Test
    void switchOrgKeepsOldSessionOnSaveFailure() {
        UUID userId = UUID.randomUUID();
        UUID targetOrg = UUID.randomUUID();
        stubSwitchOrg(userId, targetOrg);
        org.mockito.Mockito.doThrow(new IllegalStateException("模拟保存失败"))
                .when(authorizationService).save(any(OAuth2Authorization.class));
        var command = new AuthFacadeService.SwitchOrgCommand(userId.toString(), targetOrg, null, "valid-refresh");

        assertThrows(IllegalStateException.class, () -> service.switchOrg(command));
        verify(authorizationService, org.mockito.Mockito.never()).findByToken(any(), any());
        verify(authorizationService, org.mockito.Mockito.never()).remove(any());
        verifyNoInteractions(sessionService, auditReporter);
    }

    /** 续签保存失败时应向上抛出异常且保留原授权。 */
    @Test
    void refreshKeepsOldSessionOnSaveFailure() {
        var client = webClient();
        var old = existingSession(client);
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        when(authorizationService.findByToken("valid-refresh", OAuth2TokenType.REFRESH_TOKEN)).thenReturn(old);
        when(clientRepository.findById(client.getId())).thenReturn(client);
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(sampleUser(userId, orgId, true));
        stubTokenGeneration(userId, orgId);
        org.mockito.Mockito.doThrow(new IllegalStateException("模拟保存失败"))
                .when(authorizationService).save(any(OAuth2Authorization.class));

        assertThrows(IllegalStateException.class, () -> service.refresh("valid-refresh"));
        verify(authorizationService, org.mockito.Mockito.never()).remove(any());
        verifyNoInteractions(sessionService, auditReporter);
    }

    @Test
    void refresh_renewsTokensPreservingActiveOrg() {
        assertEquals(401,
                assertThrows(BusinessException.class, () -> service.refresh(" ")).getHttpStatus());

        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        RegisteredClient client = webClient();
        Instant now = Instant.now();
        OAuth2AccessToken oldAccess = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER, "old-access", now.minusSeconds(60), now.plusSeconds(600));
        OAuth2RefreshToken oldRefresh = new OAuth2RefreshToken("valid-refresh", now.minusSeconds(60), now.plusSeconds(3600));
        OAuth2Authorization existing = OAuth2Authorization.withRegisteredClient(client)
                .principalName("alice")
                .authorizationGrantType(PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE)
                .token(oldAccess, m -> m.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME,
                        Map.of("sub", userId.toString(), "orgId", orgId.toString())))
                .refreshToken(oldRefresh)
                .build();

        when(authorizationService.findByToken("valid-refresh", OAuth2TokenType.REFRESH_TOKEN)).thenReturn(existing);
        when(clientRepository.findById(client.getId())).thenReturn(client);
        when(userDetailsService.loadUserByIdAndOrg(userId, orgId, false)).thenReturn(sampleUser(userId, orgId, true));
        stubTokenGeneration(userId, orgId);

        when(authorizationService.consumeRefreshToken(org.mockito.Mockito.same(existing), any())).thenReturn(true);
        OAuth2TokenResponse renewed = service.refresh("valid-refresh");

        assertEquals("access-jwt-value", renewed.accessToken());
        assertEquals("refresh-token-value", renewed.refreshToken());
        var order = org.mockito.Mockito.inOrder(authorizationService);
        order.verify(authorizationService).save(any(OAuth2Authorization.class));
        order.verify(authorizationService).consumeRefreshToken(org.mockito.Mockito.same(existing), any());
        order.verify(authorizationService).remove(existing);
    }

    @Test
    void logoutAndKickOutUser_revokeSessionsAndReportAudit() throws Exception {
        // 1) 通过 UserContextHolder 登出 + JWT 兜底撤销 jti
        SignedJWT jwt = new SignedJWT(
                new JWSHeader(JWSAlgorithm.HS256),
                new JWTClaimsSet.Builder()
                        .jwtID("jti-logout-1")
                        .subject(UUID.randomUUID().toString())
                        .claim("username", "alice")
                        .claim("tenantId", "default")
                        .build()
        );
        jwt.sign(new MACSigner("01234567890123456789012345678901"));
        String serialized = jwt.serialize();

        when(authorizationService.findByToken(serialized, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(null);
        service.logout("Bearer " + serialized, null);
        verify(sessionService).revokeSession("jti-logout-1", jwt.getJWTClaimsSet().getSubject());
        var events = ArgumentCaptor.forClass(LoginAuditEventRequest.class);
        verify(auditReporter).recordLoginEvent(events.capture());
        assertEquals(LoginAuditEventType.LOGOUT, events.getValue().eventType());
        assertEquals(jwt.getJWTClaimsSet().getSubject(), events.getValue().userId());
        assertEquals("alice", events.getValue().username());

        // 2) 通过 UserContextHolder 记录登出审计
        UserContextHolder.set(new UserContext(
                UUID.randomUUID().toString(), "bob", "default",
                Set.of("USER"), Set.of(), false, null, null, DataScopeType.SELF, Set.of()));
        service.logout(null, null);
        verify(auditReporter, org.mockito.Mockito.times(2)).recordLoginEvent(events.capture());
        assertEquals(LoginAuditEventType.LOGOUT, events.getValue().eventType());
        assertEquals(UserContextHolder.get().userId(), events.getValue().userId());
        assertEquals("bob", events.getValue().username());
        assertEquals(AuditStatus.SUCCESS, events.getValue().status());

        // 3) 强制踢人
        when(sessionService.revokeAllUserSessions("u-1")).thenReturn(3L);
        assertEquals(3L, service.kickOutUser("u-1"));
        verify(sessionService).revokeAllUserSessions("u-1");
    }

    private void stubTokenGeneration(UUID userId, UUID orgId) {
        Instant now = Instant.now();
        Jwt jwt = new Jwt("access-jwt-value", now, now.plusSeconds(7200),
                Map.of("alg", "RS256"), Map.of("sub", userId.toString(), "orgId", orgId.toString()));
        OAuth2RefreshToken refresh = new OAuth2RefreshToken("refresh-token-value", now, now.plusSeconds(86400));
        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenAnswer(inv -> {
            OAuth2TokenContext ctx = inv.getArgument(0);
            if (OAuth2TokenType.REFRESH_TOKEN.equals(ctx.getTokenType())) {
                return refresh;
            }
            return jwt;
        });
    }

    private RegisteredClient webClient() {
        return RegisteredClient.withId(UUID.randomUUID().toString())
                .clientId("cudx-web")
                .authorizationGrantType(PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .scope("openid")
                .build();
    }

    private CudxUserDetails sampleUser(UUID userId, UUID orgId, boolean enabled) {
        return new CudxUserDetails(new CudxUserDetails.InitSpec(
                userId.toString(), "default", "alice", "爱丽丝", "{bcrypt}hash",
                enabled, true, orgId.toString(), "ORG_ROOT", "总部",
                "ALL", List.of(orgId.toString()), List.of("ADMIN"), List.of("sys:user:list")
        ));
    }

    /** 登录读取用户资料失败时不应留下孤立授权或成功审计。 */
    @Test
    void loginRejectsMissingProfileBeforeIssuingTokens() {
        UUID id = UUID.randomUUID();
        UUID org = UUID.randomUUID();
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(sampleUser(id, org, true));
        when(passwordEncoder.matches("Strong#123", "{bcrypt}hash")).thenReturn(true);
        when(systemAuthClient.getUserProfile(id.toString(), org))
                .thenReturn(null).thenReturn(R.ok(null)).thenReturn(R.ok(Map.of()))
                .thenReturn(R.fail(503, "unavailable"));
        for (int i = 0; i < 4; i++) {
            assertEquals(503, assertThrows(BusinessException.class, () -> service.login("alice", "Strong#123"))
                    .getHttpStatus());
        }
        verifyNoInteractions(authorizationService, tokenGenerator, auditReporter);
    }

    /** 组织资料返回失败时不得创建新授权或撤销原会话。 */
    @Test
    void switchOrgRejectsFailedProfileBeforeReplacingSession() {
        UUID id = UUID.randomUUID();
        UUID org = UUID.randomUUID();
        when(userDetailsService.loadUserByIdAndOrg(id, org, true)).thenReturn(sampleUser(id, org, true));
        when(systemAuthClient.getUserProfile(id.toString(), org)).thenReturn(R.fail(503, "unavailable"));
        var command = new AuthFacadeService.SwitchOrgCommand(id.toString(), org, "old", "refresh");
        assertEquals(503, assertThrows(BusinessException.class, () -> service.switchOrg(command)).getHttpStatus());
        verifyNoInteractions(authorizationService, tokenGenerator, sessionService, auditReporter);
    }

    /** 客户端停用密码授权后，网页登录也必须遵循当前客户端配置。 */
    @Test
    void loginRequiresConfiguredPasswordGrant() {
        UUID id = UUID.randomUUID();
        UUID org = UUID.randomUUID();
        var client = RegisteredClient.from(webClient()).authorizationGrantTypes(
                grants -> grants.remove(PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE)).build();
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(sampleUser(id, org, true));
        when(passwordEncoder.matches("Strong#123", "{bcrypt}hash")).thenReturn(true);
        when(systemAuthClient.getUserProfile(id.toString(), org)).thenReturn(R.ok(Map.of("username", "alice")));
        when(clientRepository.findByClientId("cudx-web")).thenReturn(client);
        assertEquals(403, assertThrows(BusinessException.class, () -> service.login("alice", "Strong#123"))
                .getHttpStatus());
        verifyNoInteractions(authorizationService, tokenGenerator);
    }

    /** 原令牌仍有效时，停用刷新授权也应阻止续签。 */
    @Test
    void refreshRequiresCurrentlyEnabledGrant() {
        var client = webClient();
        var current = RegisteredClient.from(client).authorizationGrantTypes(
                grants -> grants.remove(AuthorizationGrantType.REFRESH_TOKEN)).build();
        var existing = existingSession(client);
        when(authorizationService.findByToken("valid-refresh", OAuth2TokenType.REFRESH_TOKEN)).thenReturn(existing);
        when(clientRepository.findById(client.getId())).thenReturn(current);
        assertEquals(403, assertThrows(BusinessException.class, () -> service.refresh("valid-refresh")).getHttpStatus());
        verifyNoInteractions(userDetailsService, tokenGenerator);
    }

    /**
     * 创建具有有效刷新令牌的旧会话。
     *
     * @param client 原注册客户端
     * @return 已保存的授权
     */
    private OAuth2Authorization existingSession(RegisteredClient client) {
        Instant now = Instant.now();
        return OAuth2Authorization.withRegisteredClient(client)
                .principalName("alice")
                .authorizationGrantType(PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE)
                .refreshToken(new OAuth2RefreshToken("valid-refresh", now, now.plusSeconds(3600)))
                .build();
    }

    /** 续签未获得新刷新令牌时不能保存半成品授权或移除旧会话。 */
    @Test
    void refreshPreservesSessionWhenRefreshGenerationFails() {
        var client = webClient();
        var existing = existingSession(client);
        when(authorizationService.findByToken("valid-refresh", OAuth2TokenType.REFRESH_TOKEN)).thenReturn(existing);
        when(clientRepository.findById(client.getId())).thenReturn(client);
        when(userDetailsService.loadUserByUsername("alice"))
                .thenReturn(sampleUser(UUID.randomUUID(), UUID.randomUUID(), true));
        Instant now = Instant.now();
        var access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "new-access", now, now.plusSeconds(60));
        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenReturn(access).thenReturn(null);

        assertEquals(500, assertThrows(BusinessException.class, () -> service.refresh("valid-refresh")).getHttpStatus());
        verify(authorizationService, org.mockito.Mockito.never()).save(any());
        verify(authorizationService, org.mockito.Mockito.never()).remove(any());
    }
}
