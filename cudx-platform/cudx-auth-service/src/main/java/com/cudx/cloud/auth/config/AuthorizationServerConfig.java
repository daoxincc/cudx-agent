package com.cudx.cloud.auth.config;

import com.cudx.cloud.auth.security.CudxUserDetails;
import com.cudx.cloud.auth.security.CudxUserDetailsService;
import com.cudx.cloud.auth.security.PasswordGrantAuthenticationConverter;
import com.cudx.cloud.auth.security.PasswordGrantAuthenticationProvider;
import com.cudx.cloud.auth.security.RsaKeyManager;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.util.UuidV7Util;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2TokenEndpointConfigurer;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2RefreshTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;

import java.util.List;

/**
 * Spring Security 7 标准 OAuth2 / OIDC 授权服务器安全配置。
 * <p>
 * 提供标准 {@code /oauth2/authorize}（PKCE）、{@code /oauth2/token}（支持 authorization_code / refresh_token /
 * client_credentials / 自定义 password）、{@code /oauth2/revoke}、{@code /oauth2/introspect}、{@code /oauth2/jwks}
 * 以及 {@code /.well-known/openid-configuration} 端点。
 */
@Slf4j
@Configuration
public class AuthorizationServerConfig {

    /**
     * 为令牌端点配置自定义 OAuth2 密码模式。
     *
     * @param authorizationService Redis OAuth2 授权存储服务
     * @param tokenGenerator       OAuth2 令牌生成器
     * @param userDetailsService   用户认证详情服务
     * @param passwordEncoder      密码编码器
     * @return 令牌端点定制器
     */
    @Bean
    public Customizer<OAuth2TokenEndpointConfigurer> passwordGrantCustomizer(
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            CudxUserDetailsService userDetailsService,
            PasswordEncoder passwordEncoder
    ) {
        // 提供器仅注册到令牌端点，避免全局认证管理器在认证失败后再次执行相同的用户查询。
        var provider = new PasswordGrantAuthenticationProvider(
                authorizationService, tokenGenerator, userDetailsService, passwordEncoder);
        return endpoint -> endpoint.accessTokenRequestConverter(new PasswordGrantAuthenticationConverter())
                .authenticationProvider(provider);
    }

    /**
     * 授权服务器核心安全过滤链（优先级 1）。
     *
     * @param http             HTTP 安全构建器
     * @param passwordGrantCustomizer 密码模式端点定制器
     * @return OAuth2 协议端点安全过滤链
     * @throws Exception 配置异常
     */
    @Bean
    @Order(1)
    public SecurityFilterChain authorizationServerSecurityFilterChain(
            HttpSecurity http,
            Customizer<OAuth2TokenEndpointConfigurer> passwordGrantCustomizer
    ) throws Exception {
        OAuth2AuthorizationServerConfigurer authorizationServerConfigurer = new OAuth2AuthorizationServerConfigurer();

        http.securityMatcher(authorizationServerConfigurer.getEndpointsMatcher())
                .with(authorizationServerConfigurer, authorizationServer -> authorizationServer
                        .oidc(Customizer.withDefaults())
                        .tokenEndpoint(passwordGrantCustomizer))
                .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
                .exceptionHandling(exceptions -> exceptions.defaultAuthenticationEntryPointFor(
                        new LoginUrlAuthenticationEntryPoint("/login"),
                        new MediaTypeRequestMatcher(MediaType.TEXT_HTML)));

        return http.build();
    }

    /**
     * 默认应用安全过滤链（优先级 2）：放行兼容登录/刷新/登出/文档接口，并为浏览器授权码模式提供 {@code /login} 表单登录。
     *
     * @param http HTTP 安全构建器
     * @return 默认安全过滤链
     * @throws Exception 配置异常
     */
    @Bean
    @Order(2)
    @SuppressWarnings("java:S4502") // /api/v1/auth/** 为无状态 JSON/Bearer 认证端点，有状态浏览器 /login 表单登录完整保留 CSRF 防护
    public SecurityFilterChain defaultSecurityFilterChain(HttpSecurity http) throws Exception {
        http.csrf(csrf -> csrf.ignoringRequestMatchers("/api/v1/auth/**"))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(
                                "/api/v1/auth/login",
                                "/api/v1/auth/captcha/**",
                                "/api/v1/auth/refresh",
                                "/api/v1/auth/logout",
                                "/api/v1/auth/switch-org",
                                "/api/v1/auth/sessions/**",
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/actuator/health",
                                "/error"
                        ).permitAll()
                        .anyRequest().authenticated())
                .formLogin(Customizer.withDefaults());
        return http.build();
    }

    /**
     * 注册 RS256 JWK 公私钥源（由 {@link RsaKeyManager} 在 Redis 中持久化共享）。
     *
     * @param rsaKeyManager RSA 密钥管理器
     * @return JWK 密钥源
     */
    @Bean
    public JWKSource<SecurityContext> jwkSource(RsaKeyManager rsaKeyManager) {
        return new ImmutableJWKSet<>(new JWKSet(rsaKeyManager.getRsaKey()));
    }

    /**
     * 注册 Nimbus RS256 JWT 编码器。
     *
     * @param jwkSource JWK 密钥源
     * @return JWT 编码器
     */
    @Bean
    public JwtEncoder jwtEncoder(JWKSource<SecurityContext> jwkSource) {
        return new NimbusJwtEncoder(jwkSource);
    }

    /**
     * 自定义 JWT 声明：注入唯一 {@code jti}（供 Redis 实时撤销）与 CUDX 用户身份/租户/角色/权限声明。
     * <p>
     * 当用户允许访问的组织数超过内联阈值（{@link AuthHeaderConstants#MAX_INLINE_ALLOWED_ORG_IDS}）时，
     * 不再将全量 UUID 写入 JWT 载荷，而是仅写入 24 位内容寻址引用 {@code allowedOrgRef} 并将完整集合存入 Redis，
     * 彻底避免集团大组织树导致客户端 {@code Authorization} 请求头触发 HTTP 431。
     *
     * @param redisTemplateProvider 可选 Redis 模板提供者（用于兜底落盘大组织集合引用）
     * @return JWT 声明定制器
     */
    @Bean
    public OAuth2TokenCustomizer<JwtEncodingContext> jwtTokenCustomizer(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider
    ) {
        return context -> {
            if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
                return;
            }
            String jti = UuidV7Util.nextId().toString();
            context.getClaims().id(jti);

            Authentication principal = context.getPrincipal();
            if (principal != null && principal.getPrincipal() instanceof CudxUserDetails user) {
                List<String> allowedOrgs = user.getAllowedOrgIds() != null ? user.getAllowedOrgIds() : List.of();
                String allowedOrgIdsClaim;
                String allowedOrgRefClaim;
                // 当允许访问组织数超过 JWT 内联上限时，改用内容寻址引用并写入 Redis，避免请求头过长触发 HTTP 431
                if (allowedOrgs.size() > AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS) {
                    allowedOrgIdsClaim = "";
                    allowedOrgRefClaim = storeLargeOrgSetFallback(
                            redisTemplateProvider.getIfAvailable(), user.getTenantId(), allowedOrgs);
                } else {
                    allowedOrgIdsClaim = String.join(",", allowedOrgs);
                    allowedOrgRefClaim = "";
                }
                context.getClaims()
                        .subject(user.getUserId())
                        .claim("username", user.getUsername())
                        .claim("nickname", user.getNickname())
                        .claim("tenantId", user.getTenantId())
                        .claim("orgId", user.getActiveOrgId())
                        .claim("orgCode", user.getActiveOrgCode())
                        .claim("dataScope", user.getDataScope())
                        .claim("allowedOrgIds", allowedOrgIdsClaim)
                        .claim("allowedOrgRef", allowedOrgRefClaim)
                        .claim("roles", String.join(",", user.getRoles()))
                        .claim("perms", String.join(",", user.getPermissions()))
                        .claim("admin", user.isAdmin());
            } else if (context.getRegisteredClient() != null) {
                // client_credentials 机密客户端模式
                String clientId = context.getRegisteredClient().getClientId();
                List<String> scopes = List.copyOf(context.getAuthorizedScopes());
                context.getClaims()
                        .subject(clientId)
                        .claim("username", clientId)
                        .claim("nickname", context.getRegisteredClient().getClientName())
                        .claim("tenantId", TenantConstants.DEFAULT_TENANT)
                        .claim("roles", BuiltInRoleConstants.ROLE_SERVICE_CLIENT)
                        .claim("perms", String.join(",", scopes))
                        .claim("admin", false);
            }
        };
    }

    /**
     * 计算大组织集合内容寻址引用并兜底写入 Redis，保障令牌签发后网关与下游微服务均可立即展开。
     *
     * @param redisTemplate Redis 模板（可为空）
     * @param tenantId      租户标识
     * @param allowedOrgs   允许访问的组织 ID 列表
     * @return 24 位内容寻址引用 ID
     */
    private String storeLargeOrgSetFallback(
            StringRedisTemplate redisTemplate,
            String tenantId,
            List<String> allowedOrgs
    ) {
        List<String> normalized = allowedOrgs.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .sorted()
                .toList();
        String refId = AuthScopeCacheConstants.computeOrgSetRef(normalized);
        if (redisTemplate != null && !refId.isBlank()) {
            String key = AuthScopeCacheConstants.orgSetKey(tenantId, refId);
            try {
                redisTemplate.opsForValue().set(key, String.join(",", normalized), AuthScopeCacheConstants.ORG_SET_TTL);
            } catch (Exception ex) {
                log.warn("签发令牌时兜底回写大组织集合至缓存失败: key={}, reason={}",
                        key, ex.getMessage());
            }
        }
        return refId;
    }

    /**
     * 注册组合 OAuth2 令牌生成器（支持 RS256 JWT Access Token 与标准 Refresh Token）。
     *
     * @param jwtEncoder         JWT 编码器
     * @param jwtTokenCustomizer JWT 声明定制器
     * @return 组合令牌生成器
     */
    @Bean
    public OAuth2TokenGenerator<OAuth2Token> tokenGenerator(
            JwtEncoder jwtEncoder,
            OAuth2TokenCustomizer<JwtEncodingContext> jwtTokenCustomizer
    ) {
        JwtGenerator jwtGenerator = new JwtGenerator(jwtEncoder);
        jwtGenerator.setJwtCustomizer(jwtTokenCustomizer);
        OAuth2AccessTokenGenerator accessTokenGenerator = new OAuth2AccessTokenGenerator();
        OAuth2RefreshTokenGenerator refreshTokenGenerator = new OAuth2RefreshTokenGenerator();
        return new DelegatingOAuth2TokenGenerator(jwtGenerator, accessTokenGenerator, refreshTokenGenerator);
    }

    /**
     * 配置标准 OAuth2 授权服务器元信息与签发者地址（{@code issuer}）。
     *
     * @param issuer 对外暴露的签发者 URL（默认为网关地址 {@code http://localhost:8090}）
     * @return 授权服务器配置对象
     */
    @Bean
    public AuthorizationServerSettings authorizationServerSettings(
            @Value("${cudx.oauth2.issuer:http://localhost:8090}") String issuer
    ) {
        return AuthorizationServerSettings.builder()
                .issuer(issuer)
                .build();
    }
}
