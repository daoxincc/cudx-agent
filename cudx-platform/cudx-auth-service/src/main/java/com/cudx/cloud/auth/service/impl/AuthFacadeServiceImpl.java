package com.cudx.cloud.auth.service.impl;

import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.audit.dto.LoginAuditEventRequest;
import com.cudx.cloud.api.audit.enums.LoginAuditEventType;
import com.cudx.cloud.api.audit.enums.LoginAuditMethod;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.auth.captcha.LoginCaptchaService;
import com.cudx.cloud.auth.dto.OAuth2LoginResponse;
import com.cudx.cloud.auth.dto.OAuth2TokenResponse;
import com.cudx.cloud.auth.security.CudxUserDetails;
import com.cudx.cloud.auth.security.CudxUserDetailsService;
import com.cudx.cloud.auth.security.OAuth2SessionService;
import com.cudx.cloud.auth.security.PasswordGrantAuthenticationToken;
import com.cudx.cloud.auth.security.RotatingAuthorizationService;
import com.cudx.cloud.auth.service.AuthFacadeService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.SecurityBaselineValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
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
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.common.exception.BusinessException;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 面向前端工作台的 OAuth2 认证门面服务实现。
 * <p>
 * 复用标准 {@link RegisteredClientRepository}、{@link OAuth2TokenGenerator} 与 {@link RotatingAuthorizationService}，
 * 确保通过门面接口签发的令牌与 {@code /oauth2/token} 端点完全同源、共享 RS256 JWKS 与 Redis 活跃会话体系。
 */
@Slf4j
@Service
public class AuthFacadeServiceImpl implements AuthFacadeService {

    private final RegisteredClientRepository clientRepository;
    private final RotatingAuthorizationService authorizationService;
    private final OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator;
    private final CudxUserDetailsService userDetailsService;
    private final PasswordEncoder passwordEncoder;
    private final SystemAuthClient systemAuthClient;
    private final OAuth2SessionService sessionService;
    private final AuthorizationServerSettings serverSettings;
    private final AuditReporter auditReporter;
    private final String defaultWebClientId;
    private Environment environment;
    private LoginCaptchaService loginCaptchaService;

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
            RotatingAuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            AuthorizationServerSettings serverSettings
    ) {
    }

    /**
     * 构造方法，注入 OAuth2 令牌签发组件、用户服务与审计异步上报器。
     *
     * @param clientRepository     注册客户端仓库
     * @param authorizationService Redis OAuth2 授权存储服务
     * @param tokenGenerator       OAuth2 令牌生成器
     * @param userDetailsService   用户详情服务
     * @param passwordEncoder      密码编码器
     * @param systemAuthClient     系统内部认证客户端
     * @param sessionService       活跃会话管理服务
     * @param serverSettings       授权服务器配置
     * @param auditReporter        审计异步上报器
     * @param defaultWebClientId   默认 Web 客户端 ID
     */
    @SuppressWarnings("java:S107")
    public AuthFacadeServiceImpl(
            RegisteredClientRepository clientRepository,
            RotatingAuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            CudxUserDetailsService userDetailsService,
            PasswordEncoder passwordEncoder,
            SystemAuthClient systemAuthClient,
            OAuth2SessionService sessionService,
            AuthorizationServerSettings serverSettings,
            AuditReporter auditReporter,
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
        this.auditReporter = auditReporter;
        this.defaultWebClientId = defaultWebClientId;
    }

    /**
     * 可选注入 Spring 运行环境，用于生产环境前置阻断演示账号与默认弱密码登录。
     *
     * @param environment Spring 运行环境
     */
    @Autowired(required = false)
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    /**
     * 可选注入登录人机验证服务，用于在账号密码校验前强制核验一次性人机验证票据。
     *
     * @param loginCaptchaService 登录人机验证服务
     */
    @Autowired(required = false)
    public void setLoginCaptchaService(LoginCaptchaService loginCaptchaService) {
        this.loginCaptchaService = loginCaptchaService;
    }

    /**
     * 校验人机验证票据、用户名密码并签发标准 RS256 OAuth2 双令牌。
     *
     * @param username     登录用户名
     * @param password     登录明文密码
     * @param captchaToken 一次性人机验证票据
     * @return 登录响应（含双令牌与用户画像）
     */
    @Override
    public OAuth2LoginResponse login(String username, String password, String captchaToken) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            // 请输入用户名和密码
            throw BusinessException.of(AuthErrorCode.CREDENTIALS_REQUIRED);
        }
        String trimmedUsername = username.trim();
        String clientIp = extractClientIp(currentHttpRequest());
        if (loginCaptchaService != null) {
            try {
                loginCaptchaService.requireAndConsumeTokenIfNeeded(trimmedUsername, captchaToken, clientIp);
            } catch (BusinessException ex) {
                reportLoginEvent(new LoginAuditPayload(
                        TenantConstants.DEFAULT_TENANT, null, null, trimmedUsername,
                        LoginAuditEventType.LOGIN, AuditStatus.FAILED, ex.getMessage()
                ));
                throw ex;
            }
        }
        if (SecurityBaselineValidator.isProdEnvironment(environment)) {
            if (SecurityBaselineValidator.DEMO_USERNAMES.contains(trimmedUsername.toLowerCase(java.util.Locale.ROOT))) {
                reportLoginEvent(new LoginAuditPayload(
                        TenantConstants.DEFAULT_TENANT, null, null, trimmedUsername,
                        LoginAuditEventType.LOGIN, AuditStatus.FAILED, "生产环境已禁止演示账号登录"
                ));
                // 生产环境已禁止使用内置演示账号登录，请使用正式分配账号
                throw BusinessException.of(AuthErrorCode.DEMO_ACCOUNT_FORBIDDEN_IN_PROD);
            }
            if (SecurityBaselineValidator.DEMO_DEFAULT_PASSWORDS.contains(password)) {
                reportLoginEvent(new LoginAuditPayload(
                        TenantConstants.DEFAULT_TENANT, null, null, trimmedUsername,
                        LoginAuditEventType.LOGIN, AuditStatus.FAILED, "生产环境禁止使用默认演示密码"
                ));
                // 生产环境禁止使用默认演示密码登录，请先重置为高强度密码
                throw BusinessException.of(AuthErrorCode.DEMO_PASSWORD_FORBIDDEN_IN_PROD);
            }
        }
        CudxUserDetails user;
        try {
            user = loadActiveUser(trimmedUsername);
        } catch (BusinessException ex) {
            if (loginCaptchaService != null) {
                loginCaptchaService.recordLoginFailure(trimmedUsername, clientIp);
            }
            reportLoginEvent(new LoginAuditPayload(
                    TenantConstants.DEFAULT_TENANT, null, null, trimmedUsername,
                    LoginAuditEventType.LOGIN, AuditStatus.FAILED, ex.getMessage()
            ));
            throw ex;
        }
        UUID activeOrgUuid = parseUuidOrNull(user.getActiveOrgId());
        if (!passwordEncoder.matches(password, user.getPassword())) {
            if (loginCaptchaService != null) {
                loginCaptchaService.recordLoginFailure(trimmedUsername, clientIp);
            }
            reportLoginEvent(new LoginAuditPayload(
                    user.getTenantId(), activeOrgUuid, user.getUserId(), user.getUsername(),
                    LoginAuditEventType.LOGIN, AuditStatus.FAILED, "用户名或密码错误"
            ));
            // 用户名或密码错误
            throw BusinessException.of(AuthErrorCode.INVALID_CREDENTIALS);
        }
        // 用户资料是登录响应的一部分，读取失败时不能留下新授权或成功审计。
        Map<String, Object> profile = loadRequiredProfile(user.getUserId(), activeOrgUuid);
        RegisteredClient client = loadDefaultWebClient();
        OAuth2Authorization authorization = issueAuthorization(client, user, PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE);
        authorizationService.save(authorization);

        if (loginCaptchaService != null) {
            loginCaptchaService.clearLoginFailures(trimmedUsername, clientIp);
        }

        reportLoginEvent(new LoginAuditPayload(
                user.getTenantId(), activeOrgUuid, user.getUserId(), user.getUsername(),
                LoginAuditEventType.LOGIN, AuditStatus.SUCCESS, null
        ));

        OAuth2AccessToken accessToken = authorization.getAccessToken().getToken();
        String refreshValue = authorization.getRefreshToken() != null
                ? authorization.getRefreshToken().getToken().getTokenValue() : null;
        long expiresIn = resolveExpiresIn(accessToken);
        return new OAuth2LoginResponse(accessToken.getTokenValue(), refreshValue, "Bearer", expiresIn, profile);
    }

    /**
     * 切换当前激活组织：校验目标组织任职，立即撤销旧会话并签发绑定新组织上下文的 RS256 双令牌与用户画像。
     *
     * @param cmd 切换组织命令
     * @return 新激活组织下的双令牌与用户画像
     */
    @Override
    public OAuth2LoginResponse switchOrg(SwitchOrgCommand cmd) {
        if (cmd == null || cmd.userId() == null || cmd.userId().isBlank()) {
            // 未登录
            throw BusinessException.of(AuthErrorCode.NOT_LOGGED_IN);
        }
        if (cmd.targetOrgId() == null) {
            // 目标组织不能为空
            throw BusinessException.of(AuthErrorCode.TARGET_ORG_REQUIRED);
        }
        UUID userId = parseUuidOrNull(cmd.userId());
        if (userId == null) {
            // 无效的用户身份
            throw BusinessException.of(AuthErrorCode.INVALID_USER_IDENTITY);
        }

        CudxUserDetails targetUser = userDetailsService.loadUserByIdAndOrg(userId, cmd.targetOrgId(), true);
        if (!targetUser.isEnabled()) {
            // 该账号已被禁用，请联系管理员
            throw BusinessException.of(AuthErrorCode.ACCOUNT_DISABLED);
        }

        // 先远程校验并拉取目标组织用户画像，成功后再保存新授权并撤销旧会话，避免画像查询失败导致产生孤立新授权或旧会话失活
        Map<String, Object> profile = loadRequiredProfile(targetUser.getUserId(), cmd.targetOrgId());

        RegisteredClient client = loadDefaultWebClient();
        OAuth2Authorization authorization = issueAuthorization(client, targetUser, PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE);
        authorizationService.save(authorization);

        // 撤销旧会话与旧刷新令牌（内部撤销不重复记 LOGOUT，由后续 SWITCH_ORG 统一记录）
        try {
            revokeSessionTokens(cmd.accessToken(), cmd.refreshToken());
        } catch (Exception ex) {
            log.warn("切换组织后撤销旧会话令牌失败: userId={}, err={}",
                    targetUser.getUserId(), ex.getMessage());
        }

        reportLoginEvent(new LoginAuditPayload(
                targetUser.getTenantId(), cmd.targetOrgId(), targetUser.getUserId(), targetUser.getUsername(),
                LoginAuditEventType.SWITCH_ORG, AuditStatus.SUCCESS, null
        ));

        OAuth2AccessToken accessToken = authorization.getAccessToken().getToken();
        String refreshValue = authorization.getRefreshToken() != null
                ? authorization.getRefreshToken().getToken().getTokenValue() : null;
        long expiresIn = resolveExpiresIn(accessToken);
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
            // 缺少刷新令牌
            throw BusinessException.of(AuthErrorCode.REFRESH_TOKEN_MISSING);
        }
        OAuth2Authorization existing = authorizationService.findByToken(refreshToken.trim(), OAuth2TokenType.REFRESH_TOKEN);
        if (existing == null || existing.getRefreshToken() == null || !existing.getRefreshToken().isActive()) {
            // 刷新令牌无效或已过期，请重新登录
            throw BusinessException.of(AuthErrorCode.REFRESH_TOKEN_INVALID);
        }
        RegisteredClient client = clientRepository.findById(existing.getRegisteredClientId());
        if (client == null) {
            // 认证客户端不存在或已禁用
            throw BusinessException.of(AuthErrorCode.CLIENT_NOT_FOUND_OR_DISABLED);
        }
        // 旧会话存续期间客户端可能已停用刷新授权。
        requireGrant(client, AuthorizationGrantType.REFRESH_TOKEN);

        // 保留当前会话的激活组织 ID，并从系统服务重新拉取该组织的最新角色/功能权限/数据权限
        CudxUserDetails latestUser = reloadUserPreservingActiveOrg(existing);

        // 先签发并保存新授权，成功后才移除旧授权，避免签发失败导致原会话提前失效
        OAuth2Authorization renewed = issueAuthorization(client, latestUser, AuthorizationGrantType.REFRESH_TOKEN);
        authorizationService.save(renewed);
        boolean consumed = false;
        try {
            consumed = authorizationService.consumeRefreshToken(existing, renewed);
            if (!consumed) {
                // 刷新令牌无效或已过期，请重新登录
                throw BusinessException.of(AuthErrorCode.REFRESH_TOKEN_INVALID);
            }
        } finally {
            // 竞争失败或存储异常时仅撤回本次签发的授权和活跃会话。
            if (!consumed) {
                authorizationService.remove(renewed);
            }
        }
        try {
            authorizationService.remove(existing);
        } catch (Exception ex) {
            log.warn("令牌刷新后移除旧 OAuth2 授权记录失败: authId={}, err={}",
                    existing.getId(), ex.getMessage());
        }

        OAuth2AccessToken accessToken = renewed.getAccessToken().getToken();
        String newRefresh = renewed.getRefreshToken() != null
                ? renewed.getRefreshToken().getToken().getTokenValue() : null;
        return new OAuth2TokenResponse(accessToken.getTokenValue(), newRefresh, "Bearer", resolveExpiresIn(accessToken));
    }

    /**
     * 注销当前登录会话并立即撤销 Redis 中的授权与活跃 {@code jti}，同时异步上报登出审计日志。
     *
     * @param accessToken  访问令牌（可选）
     * @param refreshToken 刷新令牌（可选）
     */
    @Override
    public void logout(String accessToken, String refreshToken) {
        LoginAuditPayload logoutAudit = extractLogoutAuditPayload(accessToken);
        revokeSessionTokens(accessToken, refreshToken);
        if (logoutAudit != null) {
            reportLoginEvent(logoutAudit);
        }
    }

    /**
     * 内部会话撤销逻辑（不触发 LOGOUT 审计上报，供登出与切换组织复用）。
     *
     * @param accessToken  访问令牌（可为空）
     * @param refreshToken 刷新令牌（可为空）
     */
    private void revokeSessionTokens(String accessToken, String refreshToken) {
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
     * 登录审计事件内部封装载体（遵循单方法参数不超过 4 个规范）。
     */
    private record LoginAuditPayload(
            String tenantId,
            UUID orgId,
            String userId,
            String username,
            LoginAuditEventType eventType,
            AuditStatus status,
            String failureReason
    ) {
    }

    /**
     * 从当前请求上下文或 Access Token 解析主动登出的操作人信息。
     *
     * @param accessToken 访问令牌（可为空）
     * @return 登录审计载荷，无法解析操作人时返回 {@code null}
     */
    private LoginAuditPayload extractLogoutAuditPayload(String accessToken) {
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.isAuthenticated()) {
            return new LoginAuditPayload(
                    ctx.tenantId(),
                    parseUuidOrNull(ctx.activeOrgId()),
                    ctx.userId(),
                    ctx.username(),
                    LoginAuditEventType.LOGOUT,
                    AuditStatus.SUCCESS,
                    null
            );
        }
        if (accessToken != null && !accessToken.isBlank()) {
            try {
                SignedJWT jwt = SignedJWT.parse(stripBearer(accessToken));
                var claims = jwt.getJWTClaimsSet();
                String sub = claims.getSubject();
                String username = claims.getStringClaim("username");
                String tenantId = claims.getStringClaim("tenantId");
                UUID orgId = parseUuidOrNull(claims.getStringClaim("orgId"));
                if (username != null && !username.isBlank()) {
                    return new LoginAuditPayload(
                            tenantId != null && !tenantId.isBlank() ? tenantId : TenantConstants.DEFAULT_TENANT,
                            orgId,
                            sub,
                            username,
                            LoginAuditEventType.LOGOUT,
                            AuditStatus.SUCCESS,
                            null
                    );
                }
            } catch (Exception ex) {
                log.debug("登出审计提取时解析 JWT 声明失败，已忽略: {}", ex.getMessage());
            }
        }
        return null;
    }

    /**
     * 异步上报登录/登出/切换组织审计日志，异常仅记录警告日志绝不阻断认证流程。
     *
     * @param payload 登录审计事件载荷
     */
    private void reportLoginEvent(LoginAuditPayload payload) {
        if (auditReporter == null || payload == null) {
            return;
        }
        try {
            HttpServletRequest req = currentHttpRequest();
            String clientIp = extractClientIp(req);
            String userAgent = req != null ? req.getHeader("User-Agent") : null;
            auditReporter.recordLoginEvent(new LoginAuditEventRequest(
                    payload.tenantId(),
                    payload.orgId(),
                    payload.userId(),
                    payload.username(),
                    payload.eventType(),
                    LoginAuditMethod.PASSWORD,
                    defaultWebClientId,
                    payload.status(),
                    payload.failureReason(),
                    clientIp,
                    userAgent,
                    null
            ));
        } catch (Exception ex) {
            log.warn("入队登录审计事件失败: username={}, reason={}", payload.username(), ex.getMessage());
        }
    }

    /**
     * 获取当前线程绑定的 Servlet HTTP 请求对象。
     *
     * @return 当前 HTTP 请求，非 Web 上下文时返回 {@code null}
     */
    private HttpServletRequest currentHttpRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest();
        }
        return null;
    }

    /**
     * 从反向代理头（{@code X-Real-IP} / {@code X-Forwarded-For}）或远端地址提取客户端真实 IP。
     *
     * @param req HTTP 请求对象
     * @return 客户端 IP，请求为空时返回 {@code null}
     */
    private String extractClientIp(HttpServletRequest req) {
        if (req == null) {
            return null;
        }
        String realIp = req.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        String forwarded = req.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return req.getRemoteAddr();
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
     * 刷新令牌时从旧授权的 JWT 声明中提取用户与激活组织 ID，并向系统服务重拉该组织下最新权限快照。
     *
     * @param existing 旧 OAuth2 授权记录
     * @return 保留激活组织上下文的最新用户认证详情
     */
    private CudxUserDetails reloadUserPreservingActiveOrg(OAuth2Authorization existing) {
        UUID preservedUserId = null;
        UUID preservedOrgId = null;
        if (existing.getAccessToken() != null && existing.getAccessToken().getClaims() != null) {
            Map<String, Object> claims = existing.getAccessToken().getClaims();
            preservedUserId = parseUuidOrNull(claims.get("sub") != null ? claims.get("sub").toString() : null);
            preservedOrgId = parseUuidOrNull(claims.get("orgId") != null ? claims.get("orgId").toString() : null);
        }
        if (preservedUserId != null) {
            CudxUserDetails user = userDetailsService.loadUserByIdAndOrg(preservedUserId, preservedOrgId, false);
            if (!user.isEnabled()) {
                // 该账号已被禁用，请联系管理员
                throw BusinessException.of(AuthErrorCode.ACCOUNT_DISABLED);
            }
            return user;
        }
        return loadActiveUser(existing.getPrincipalName());
    }

    /**
     * 安全解析 UUID 字符串，为空或格式非法时返回 {@code null}。
     *
     * @param raw 原始 UUID 文本
     * @return UUID 实例或 {@code null}
     */
    private UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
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
            // 用户名或密码错误
            throw BusinessException.of(AuthErrorCode.INVALID_CREDENTIALS);
        }
        if (!user.isEnabled()) {
            // 该账号已被禁用，请联系管理员
            throw BusinessException.of(AuthErrorCode.ACCOUNT_DISABLED);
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
            // 默认认证客户端未配置: {0}
            throw BusinessException.of(AuthErrorCode.DEFAULT_CLIENT_NOT_CONFIGURED, defaultWebClientId);
        }
        requireGrant(client, PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE);
        return client;
    }

    /**
     * 按客户端当前配置校验本次请求的授权模式。
     *
     * @param client 注册客户端
     * @param grantType 请求的授权模式
     */
    private void requireGrant(RegisteredClient client, AuthorizationGrantType grantType) {
        if (!client.getAuthorizationGrantTypes().contains(grantType)) {
            // 当前客户端未启用此授权方式
            throw BusinessException.of(AuthErrorCode.GRANT_NOT_ALLOWED);
        }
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
            // 访问令牌签发失败
            throw BusinessException.of(AuthErrorCode.ACCESS_TOKEN_ISSUE_FAILED);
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
            // 续签成功后会移除旧授权，必须先确认新令牌完整。
            if (!(generatedRefresh instanceof OAuth2RefreshToken refreshToken)) {
                // 刷新令牌签发失败
                throw BusinessException.of(AuthErrorCode.REFRESH_TOKEN_ISSUE_FAILED);
            }
            authBuilder.refreshToken(refreshToken);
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
            log.debug("登出撤销时忽略格式无效的 JWT 令牌: {}", ex.getMessage());
        }
    }

    /**
     * 在写入授权前确认当前组织的用户资料可用。
     *
     * @param userId 用户编号
     * @param orgId 当前组织编号
     * @return 用户资料
     */
    private Map<String, Object> loadRequiredProfile(String userId, UUID orgId) {
        R<Map<String, Object>> response = systemAuthClient.getUserProfile(userId, orgId);
        if (response == null || response.code() != 0 || response.data() == null || response.data().isEmpty()) {
            // 暂时无法获取用户资料，请稍后重试
            throw BusinessException.of(AuthErrorCode.PROFILE_UNAVAILABLE);
        }
        return response.data();
    }
}
