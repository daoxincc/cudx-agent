package com.cudx.cloud.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.auth.entity.OAuth2RegisteredClientEntity;
import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.auth.enums.LoginCaptchaMode;
import com.cudx.cloud.auth.mapper.OAuth2RegisteredClientMapper;
import com.cudx.cloud.common.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;

/**
 * 登录会话与 OAuth2 令牌有效期动态策略服务。
 * <p>
 * 直接读写持久化 {@code oauth2_registered_client} 中默认 Web 客户端的 {@link TokenSettings}，
 * 更新后对新签发与刷新的访问令牌及会话即时生效。
 */
@Service
public class AuthSessionPolicyService {

    private static final long MIN_ACCESS_TTL_SECONDS = 300L;
    private static final long MAX_ACCESS_TTL_SECONDS = 86_400L;
    private static final long MIN_REFRESH_TTL_SECONDS = 3_600L;
    private static final long MAX_REFRESH_TTL_SECONDS = 2_592_000L;
    private static final long DEFAULT_ACCESS_TTL_SECONDS = 7_200L;
    private static final long DEFAULT_REFRESH_TTL_SECONDS = 43_200L;
    private static final int MIN_CAPTCHA_FAIL_THRESHOLD = 1;
    private static final int MAX_CAPTCHA_FAIL_THRESHOLD = 20;
    private static final int DEFAULT_CAPTCHA_FAIL_THRESHOLD = 3;

    /**
     * 会话令牌有效期与登录人机验证策略快照。
     *
     * @param clientId                  生效客户端标识
     * @param accessTokenTtlSeconds     访问令牌有效期（秒）
     * @param refreshTokenTtlSeconds    刷新令牌 / 会话留存有效期（秒）
     * @param loginCaptchaMode          登录人机验证模式（ALWAYS / ADAPTIVE / DISABLED）
     * @param loginCaptchaFailThreshold 自适应人机验证触发阈值（次）
     */
    public record SessionPolicySnapshot(
            String clientId,
            long accessTokenTtlSeconds,
            long refreshTokenTtlSeconds,
            String loginCaptchaMode,
            int loginCaptchaFailThreshold
    ) {
        /**
         * 兼容旧构造器（人机验证策略使用默认值 ALWAYS / 3）。
         *
         * @param clientId               生效客户端标识
         * @param accessTokenTtlSeconds  访问令牌有效期（秒）
         * @param refreshTokenTtlSeconds 刷新令牌有效期（秒）
         */
        public SessionPolicySnapshot(String clientId, long accessTokenTtlSeconds, long refreshTokenTtlSeconds) {
            this(clientId, accessTokenTtlSeconds, refreshTokenTtlSeconds,
                    LoginCaptchaMode.ALWAYS.name(), DEFAULT_CAPTCHA_FAIL_THRESHOLD);
        }
    }

    /**
     * 更新会话令牌有效期与登录人机验证策略请求参数。
     *
     * @param accessTokenTtlSeconds     访问令牌有效期（秒，300~86400）
     * @param refreshTokenTtlSeconds    刷新令牌有效期（秒，3600~2592000，且不小于访问令牌有效期）
     * @param loginCaptchaMode          登录人机验证模式（可选，未传时保持当前值）
     * @param loginCaptchaFailThreshold 自适应模式连续失败触发阈值（可选，1~20，未传时保持当前值）
     */
    public record UpdateSessionPolicyCommand(
            Long accessTokenTtlSeconds,
            Long refreshTokenTtlSeconds,
            String loginCaptchaMode,
            Integer loginCaptchaFailThreshold
    ) {
        /**
         * 兼容旧构造器（仅更新令牌有效期，不修改人机验证策略）。
         *
         * @param accessTokenTtlSeconds  访问令牌有效期（秒）
         * @param refreshTokenTtlSeconds 刷新令牌有效期（秒）
         */
        public UpdateSessionPolicyCommand(Long accessTokenTtlSeconds, Long refreshTokenTtlSeconds) {
            this(accessTokenTtlSeconds, refreshTokenTtlSeconds, null, null);
        }
    }

    private final RegisteredClientRepository registeredClientRepository;
    private final OAuth2RegisteredClientMapper clientMapper;
    private final String defaultWebClientId;

    /**
     * 构造会话策略服务。
     *
     * @param registeredClientRepository OAuth2 注册客户端仓库
     * @param clientMapper 客户端策略定向更新接口
     * @param defaultWebClientId         默认 Web 客户端 ID
     */
    public AuthSessionPolicyService(
            RegisteredClientRepository registeredClientRepository,
            OAuth2RegisteredClientMapper clientMapper,
            @Value("${cudx.oauth2.default-web-client-id:cudx-web}") String defaultWebClientId
    ) {
        this.registeredClientRepository = registeredClientRepository;
        this.clientMapper = clientMapper;
        this.defaultWebClientId = defaultWebClientId.trim();
    }

    /**
     * 查询当前生效的访问令牌与刷新令牌有效期策略。
     *
     * @return 会话策略快照
     */
    public SessionPolicySnapshot getPolicy() {
        RegisteredClient client = requireWebClient();
        TokenSettings ts = client.getTokenSettings();
        long accessSec = ts != null && ts.getAccessTokenTimeToLive() != null
                ? ts.getAccessTokenTimeToLive().toSeconds() : DEFAULT_ACCESS_TTL_SECONDS;
        long refreshSec = ts != null && ts.getRefreshTokenTimeToLive() != null
                ? ts.getRefreshTokenTimeToLive().toSeconds() : DEFAULT_REFRESH_TTL_SECONDS;
        OAuth2RegisteredClientEntity entity = loadClientPolicyColumns();
        LoginCaptchaMode captchaMode = LoginCaptchaMode.fromCode(
                entity != null ? entity.getLoginCaptchaMode() : null, LoginCaptchaMode.ALWAYS);
        int failThreshold = clampInt(
                entity != null ? entity.getLoginCaptchaFailThreshold() : null,
                MIN_CAPTCHA_FAIL_THRESHOLD, MAX_CAPTCHA_FAIL_THRESHOLD, DEFAULT_CAPTCHA_FAIL_THRESHOLD);
        return new SessionPolicySnapshot(
                client.getClientId(), accessSec, refreshSec, captchaMode.name(), failThreshold);
    }

    /**
     * 更新默认 Web 客户端的访问令牌、刷新令牌有效期与登录人机验证策略并持久化。
     *
     * @param cmd 策略更新命令
     * @return 更新后的会话策略快照
     */
    @Transactional(rollbackFor = Exception.class)
    public SessionPolicySnapshot updatePolicy(UpdateSessionPolicyCommand cmd) {
        long accessSec = clamp(cmd != null ? cmd.accessTokenTtlSeconds() : null,
                MIN_ACCESS_TTL_SECONDS, MAX_ACCESS_TTL_SECONDS, DEFAULT_ACCESS_TTL_SECONDS);
        long refreshSec = clamp(cmd != null ? cmd.refreshTokenTtlSeconds() : null,
                Math.max(MIN_REFRESH_TTL_SECONDS, accessSec), MAX_REFRESH_TTL_SECONDS, DEFAULT_REFRESH_TTL_SECONDS);

        OAuth2RegisteredClientEntity existing = loadClientPolicyColumns();
        LoginCaptchaMode currentMode = LoginCaptchaMode.fromCode(
                existing != null ? existing.getLoginCaptchaMode() : null, LoginCaptchaMode.ALWAYS);
        int currentThreshold = clampInt(
                existing != null ? existing.getLoginCaptchaFailThreshold() : null,
                MIN_CAPTCHA_FAIL_THRESHOLD, MAX_CAPTCHA_FAIL_THRESHOLD, DEFAULT_CAPTCHA_FAIL_THRESHOLD);

        LoginCaptchaMode targetMode = cmd != null && cmd.loginCaptchaMode() != null && !cmd.loginCaptchaMode().isBlank()
                ? LoginCaptchaMode.fromCode(cmd.loginCaptchaMode(), currentMode)
                : currentMode;
        int targetThreshold = cmd != null && cmd.loginCaptchaFailThreshold() != null
                ? clampInt(cmd.loginCaptchaFailThreshold(),
                        MIN_CAPTCHA_FAIL_THRESHOLD, MAX_CAPTCHA_FAIL_THRESHOLD, currentThreshold)
                : currentThreshold;

        // 在同一条语句中检查启用状态并仅更新策略列，避免并发覆盖客户端其他配置。
        int affected = clientMapper.update(new LambdaUpdateWrapper<OAuth2RegisteredClientEntity>()
                .eq(OAuth2RegisteredClientEntity::getClientId, defaultWebClientId)
                .eq(OAuth2RegisteredClientEntity::getEnabled, true)
                .set(OAuth2RegisteredClientEntity::getAccessTokenTtlSeconds, Math.toIntExact(accessSec))
                .set(OAuth2RegisteredClientEntity::getRefreshTokenTtlSeconds, Math.toIntExact(refreshSec))
                .set(OAuth2RegisteredClientEntity::getLoginCaptchaMode, targetMode.name())
                .set(OAuth2RegisteredClientEntity::getLoginCaptchaFailThreshold, targetThreshold)
                .set(OAuth2RegisteredClientEntity::getUpdatedAt, OffsetDateTime.now()));
        if (affected != 1) {
            // 未找到默认认证客户端配置：{0}
            throw BusinessException.of(AuthErrorCode.DEFAULT_CLIENT_NOT_FOUND, defaultWebClientId);
        }
        return new SessionPolicySnapshot(
                defaultWebClientId, accessSec, refreshSec, targetMode.name(), targetThreshold);
    }

    /**
     * 查询默认 Web 客户端的人机验证策略列。
     *
     * @return 客户端实体（仅含人机验证策略列），未找到时返回 {@code null}
     */
    private OAuth2RegisteredClientEntity loadClientPolicyColumns() {
        return clientMapper.selectOne(new QueryWrapper<OAuth2RegisteredClientEntity>()
                .select("login_captcha_mode", "login_captcha_fail_threshold")
                .eq("client_id", defaultWebClientId)
                .eq("enabled", true));
    }

    /**
     * 将整数策略值收敛到合法区间。
     *
     * @param val      待校验数值
     * @param min      最小允许值
     * @param max      最大允许值
     * @param fallback 默认回退值
     * @return 收敛后的整数值
     */
    private static int clampInt(Integer val, int min, int max, int fallback) {
        if (val == null || val <= 0) {
            return Math.min(Math.max(fallback, min), max);
        }
        return Math.min(Math.max(val, min), max);
    }

    /**
     * 查询默认 Web 认证客户端配置，不存在时抛出业务异常。
     *
     * @return 默认 Web 注册客户端
     */
    private RegisteredClient requireWebClient() {
        RegisteredClient client = registeredClientRepository.findByClientId(defaultWebClientId);
        if (client == null) {
            // 未找到默认认证客户端配置：{0}
            throw BusinessException.of(AuthErrorCode.DEFAULT_CLIENT_NOT_FOUND, defaultWebClientId);
        }
        return client;
    }

    /**
     * 将有效期数值收敛到合法区间，空值或非正数回退至默认值后再做边界收敛。
     *
     * @param val      待校验的有效期秒数
     * @param min      最小允许值
     * @param max      最大允许值
     * @param fallback 默认回退值
     * @return 收敛后的有效期秒数
     */
    private static long clamp(Long val, long min, long max, long fallback) {
        if (val == null || val <= 0) {
            return Math.min(Math.max(fallback, min), max);
        }
        return Math.min(Math.max(val, min), max);
    }
}
