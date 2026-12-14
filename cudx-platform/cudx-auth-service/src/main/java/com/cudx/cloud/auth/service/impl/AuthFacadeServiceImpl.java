package com.cudx.cloud.auth.service.impl;

import com.cudx.cloud.auth.client.SystemAuthClient;
import com.cudx.cloud.auth.dto.OAuth2LoginResponse;
import com.cudx.cloud.auth.dto.OAuth2TokenResponse;
import com.cudx.cloud.auth.security.CudxUserDetails;
import com.cudx.cloud.auth.security.CudxUserDetailsService;
import com.cudx.cloud.auth.security.OAuth2SessionService;
import com.cudx.cloud.auth.security.PasswordGrantAuthenticationToken;
import com.cudx.cloud.auth.service.AuthFacadeService;
import com.cudx.cloud.common.api.R;
import com.nimbusds.jwt.SignedJWT;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * 面向前端工作台的 OAuth2 认证门面服务实现。
 * <p>
 * 复用标准 {@link RegisteredClientRepository}、{@link OAuth2TokenGenerator} 与 {@link OAuth2AuthorizationService}，
 * 确保通过门面接口签发的令牌与 {@code /oauth2/token} 端点完全同源、共享 RS256 JWKS 与 Redis 活跃会话体系。
 */
@Slf4j
@Service
public class AuthFacadeServiceImpl implements AuthFacadeService {

    private final RegisteredClientRepository clientRepository;
    private final OAuth2AuthorizationService authorizationService;
    private final OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator;
    private final CudxUserDetailsService userDetailsService;
    private final PasswordEncoder passwordEncoder;
    private final SystemAuthClient systemAuthClient;
    private final OAuth2SessionService sessionService;
    private final AuthorizationServerSettings serverSettings;
    private final String defaultWebClientId;

    /**
     * 依赖聚合配置载体（遵循单方法参数不超过 4 个规范）。
     *
     * @param clientRepository     注册客户端仓库
     * @param authorizationService OAuth2 授权存储服务
     * @param tokenGenerator       OAuth2 令牌生成器
     * @param serverSettings       授权服务器配置
     */
    private record OAuth2Core(
            RegisteredClientRepository clientRepository,
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            AuthorizationServerSettings serverSettings
    ) {
    }

    /**
     * 构造方法，注入 OAuth2 令牌签发组件与用户服务。
     *
     * @param clientRepository     注册客户端仓库
     * @param authorizationService Redis OAuth2 授权存储服务
     * @param tokenGenerator       OAuth2 令牌生成器
     * @param userDetailsService   用户详情服务
     * @param passwordEncoder      密码编码器
     * @param systemAuthClient     系统内部认证客户端
     * @param sessionService       活跃会话管理服务
     * @param serverSettings       授权服务器配置
     * @param defaultWebClientId   默认 Web 客户端 ID
     */
    @SuppressWarnings("java:S107")
    public AuthFacadeServiceImpl(
            RegisteredClientRepository clientRepository,
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            CudxUserDetailsService userDetailsService,
            PasswordEncoder passwordEncoder,
            SystemAuthClient systemAuthClient,
            OAuth2SessionService sessionService,
            AuthorizationServerSettings serverSettings,
            @Value("${cudx.oauth2.default-web-client-id:cudx-web}") String defaultWebClientId
    ) {
        this.clientRepository = clientRepository;
        this.authorizationService = authorizationService;
        this.tokenGenerator = tokenGenerator;
        this.userDetailsService = userDetailsService;
        this.passwordEncoder = passwordEncoder;
        this.systemAuthClient = systemAuthClient;
        this.sessionService = sessionService;
        this.serverSettings = serverSettings;
        this.defaultWebClientId = defaultWebClientId;
    }

    /**
     * 校验用户名密码并签发标准 RS256 OAuth2 双令牌。
     *
     * @param username 登录用户名
     * @param password 登录明文密码
     * @return 登录响应（含双令牌与用户画像）
     */
    @Override
    public OAuth2LoginResponse login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入用户名和密码");
        }
        CudxUserDetails user = loadActiveUser(username.trim());
        if (!passwordEncoder.matches(password, user.getPassword())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }
        RegisteredClient client = loadDefaultWebClient();
        OAuth2Authorization authorization = issueAuthorization(client, user, PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE);
        authorizationService.save(authorization);

        OAuth2AccessToken accessToken = authorization.getAccessToken().getToken();
        String refreshValue = authorization.getRefreshToken() != null
                ? authorization.getRefreshToken().getToken().getTokenValue() : null;
        long expiresIn = resolveExpiresIn(accessToken);
        R<Map<String, Object>> profileRes = systemAuthClient.getUserProfile(user.getUserId());
        Map<String, Object> profile = profileRes != null ? profileRes.data() : Map.of();
        return new OAuth2LoginResponse(accessToken.getTokenValue(), refreshValue, "Bearer", expiresIn, profile);
    }

    /**
     * 使用 Refresh Token 换取最新 RS256 双令牌并刷新数据库最新角色权限。
     *
     * @param refreshToken 刷新令牌
     * @return 新签发的双令牌结果
     */
    @Override
    public OAuth2TokenResponse refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "缺少刷新令牌");
        }
        OAuth2Authorization existing = authorizationService.findByToken(refreshToken.trim(), OAuth2TokenType.REFRESH_TOKEN);
        if (existing == null || existing.getRefreshToken() == null || !existing.getRefreshToken().isActive()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "刷新令牌无效或已过期，请重新登录");
        }
        RegisteredClient client = clientRepository.findById(existing.getRegisteredClientId());
        if (client == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "OAuth2 客户端不存在或已禁用");
        }

        // 重新从系统服务加载最新角色与权限，确保权限变更后刷新即生效
        CudxUserDetails latestUser = loadActiveUser(existing.getPrincipalName());
        authorizationService.remove(existing);

        OAuth2Authorization renewed = issueAuthorization(client, latestUser, AuthorizationGrantType.REFRESH_TOKEN);
        authorizationService.save(renewed);

        OAuth2AccessToken accessToken = renewed.getAccessToken().getToken();
        String newRefresh = renewed.getRefreshToken() != null
                ? renewed.getRefreshToken().getToken().getTokenValue() : null;
        return new OAuth2TokenResponse(accessToken.getTokenValue(), newRefresh, "Bearer", resolveExpiresIn(accessToken));
    }

    /**
     * 注销当前登录会话并立即撤销 Redis 中的授权与活跃 {@code jti}。
     *
     * @param accessToken  访问令牌（可选）
     * @param refreshToken 刷新令牌（可选）
     */
    @Override
    public void logout(String accessToken, String refreshToken) {
        if (accessToken != null && !accessToken.isBlank()) {
            String raw = stripBearer(accessToken);
            OAuth2Authorization byAccess = authorizationService.findByToken(raw, OAuth2TokenType.ACCESS_TOKEN);
            if (byAccess != null) {
                authorizationService.remove(byAccess);
            } else {
                revokeJtiFromRawJwt(raw);
            }
        }
        if (refreshToken != null && !refreshToken.isBlank()) {
            OAuth2Authorization byRefresh = authorizationService.findByToken(refreshToken.trim(), OAuth2TokenType.REFRESH_TOKEN);
            if (byRefresh != null) {
                authorizationService.remove(byRefresh);
            }
        }
    }

    /**
     * 强制撤销指定用户的全部活跃会话。
     *
     * @param userId 目标用户主键 ID
     * @return 被撤销的会话数
     */
    @Override
    public long kickOutUser(String userId) {
        return sessionService.revokeAllUserSessions(userId);
    }

    /**
     * 加载并校验启用状态的用户认证详情。
     *
     * @param username 登录用户名
     * @return 启用状态的用户详情
     */
    private CudxUserDetails loadActiveUser(String username) {
        CudxUserDetails user;
        try {
            user = (CudxUserDetails) userDetailsService.loadUserByUsername(username);
        } catch (UsernameNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }
        if (!user.isEnabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该账号已被禁用，请联系管理员");
        }
        return user;
    }

    /**
     * 加载默认 Web 工作台注册客户端。
     *
     * @return 注册客户端对象
     */
    private RegisteredClient loadDefaultWebClient() {
        RegisteredClient client = clientRepository.findByClientId(defaultWebClientId);
        if (client == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "默认 OAuth2 客户端未配置: " + defaultWebClientId);
        }
        return client;
    }

    /**
     * 使用标准 {@link OAuth2TokenGenerator} 签发 RS256 Access Token 与 Refresh Token 并组装 {@link OAuth2Authorization}。
     *
     * @param client    注册客户端
     * @param user      已认证用户
     * @param grantType 授权模式
     * @return 新生成的授权对象
     */
    private OAuth2Authorization issueAuthorization(
            RegisteredClient client,
            CudxUserDetails user,
            AuthorizationGrantType grantType
    ) {
        Authentication userPrincipal = UsernamePasswordAuthenticationToken.authenticated(
                user, null, user.getAuthorities());
        Set<String> scopes = client.getScopes();
        AuthorizationServerContext serverContext = new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return serverSettings.getIssuer();
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return serverSettings;
            }
        };

        DefaultOAuth2TokenContext.Builder ctxBuilder = DefaultOAuth2TokenContext.builder()
                .registeredClient(client)
                .principal(userPrincipal)
                .authorizationServerContext(serverContext)
                .authorizedScopes(scopes)
                .authorizationGrantType(grantType);

        OAuth2TokenContext accessCtx = ctxBuilder.tokenType(OAuth2TokenType.ACCESS_TOKEN).build();
        OAuth2Token generatedAccess = tokenGenerator.generate(accessCtx);
        if (generatedAccess == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "OAuth2 访问令牌签发失败");
        }

        OAuth2AccessToken accessToken = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                generatedAccess.getTokenValue(),
                generatedAccess.getIssuedAt(),
                generatedAccess.getExpiresAt(),
                scopes
        );

        OAuth2Authorization.Builder authBuilder = OAuth2Authorization.withRegisteredClient(client)
                .principalName(user.getUsername())
                .authorizationGrantType(grantType)
                .authorizedScopes(scopes)
                .attribute(Principal.class.getName(), userPrincipal);

        if (generatedAccess instanceof ClaimAccessor claimAccessor) {
            authBuilder.token(accessToken, metadata ->
                    metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claimAccessor.getClaims()));
        } else {
            authBuilder.accessToken(accessToken);
        }

        if (client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN)) {
            OAuth2Token generatedRefresh = tokenGenerator.generate(
                    ctxBuilder.tokenType(OAuth2TokenType.REFRESH_TOKEN).build());
            if (generatedRefresh instanceof OAuth2RefreshToken refreshToken) {
                authBuilder.refreshToken(refreshToken);
            }
        }
        return authBuilder.build();
    }

    /**
     * 计算访问令牌剩余有效期（秒）。
     *
     * @param accessToken 访问令牌
     * @return 剩余有效秒数
     */
    private long resolveExpiresIn(OAuth2AccessToken accessToken) {
        if (accessToken.getExpiresAt() == null) {
            return 7200L;
        }
        return Math.max(0L, Duration.between(Instant.now(), accessToken.getExpiresAt()).getSeconds());
    }

    /**
     * 剥离 {@code Bearer } 前缀。
     *
     * @param raw 原始请求头或令牌字符串
     * @return 纯令牌字符串
     */
    private String stripBearer(String raw) {
        String trimmed = raw.trim();
        return trimmed.regionMatches(true, 0, "Bearer ", 0, 7) ? trimmed.substring(7).trim() : trimmed;
    }

    /**
     * 兜底从 JWT 载荷中解析 {@code jti} 并撤销 Redis 活跃会话。
     *
     * @param rawJwt JWT 字符串
     */
    private void revokeJtiFromRawJwt(String rawJwt) {
        try {
            SignedJWT jwt = SignedJWT.parse(rawJwt);
            String jti = jwt.getJWTClaimsSet().getJWTID();
            String sub = jwt.getJWTClaimsSet().getSubject();
            sessionService.revokeSession(jti, sub);
        } catch (Exception ex) {
            log.debug("Ignored invalid JWT during logout revocation: {}", ex.getMessage());
        }
    }
}
