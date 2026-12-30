package com.cudx.cloud.auth.service;

import com.cudx.cloud.auth.enums.AuthErrorCode;
import com.cudx.cloud.common.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.stereotype.Service;

import java.time.Duration;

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

    /**
     * 会话令牌有效期策略快照。
     *
     * @param clientId               生效客户端标识
     * @param accessTokenTtlSeconds  访问令牌有效期（秒）
     * @param refreshTokenTtlSeconds 刷新令牌 / 会话留存有效期（秒）
     */
    public record SessionPolicySnapshot(
            String clientId,
            long accessTokenTtlSeconds,
            long refreshTokenTtlSeconds
    ) {}

    /**
     * 更新会话令牌有效期请求参数。
     *
     * @param accessTokenTtlSeconds  访问令牌有效期（秒，300~86400）
     * @param refreshTokenTtlSeconds 刷新令牌有效期（秒，3600~2592000，且不小于访问令牌有效期）
     */
    public record UpdateSessionPolicyCommand(
            Long accessTokenTtlSeconds,
            Long refreshTokenTtlSeconds
    ) {}

    private final RegisteredClientRepository registeredClientRepository;
    private final String defaultWebClientId;

    /**
     * 构造会话策略服务。
     *
     * @param registeredClientRepository OAuth2 注册客户端仓库
     * @param defaultWebClientId         默认 Web 客户端 ID
     */
    public AuthSessionPolicyService(
            RegisteredClientRepository registeredClientRepository,
            @Value("${cudx.oauth2.default-web-client-id:cudx-web}") String defaultWebClientId
    ) {
        this.registeredClientRepository = registeredClientRepository;
        this.defaultWebClientId = defaultWebClientId;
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
        return new SessionPolicySnapshot(client.getClientId(), accessSec, refreshSec);
    }

    /**
     * 更新默认 Web 客户端的访问令牌与刷新令牌有效期并持久化。
     *
     * @param cmd 策略更新命令
     * @return 更新后的会话策略快照
     */
    public SessionPolicySnapshot updatePolicy(UpdateSessionPolicyCommand cmd) {
        RegisteredClient existing = requireWebClient();
        long accessSec = clamp(cmd != null ? cmd.accessTokenTtlSeconds() : null,
                MIN_ACCESS_TTL_SECONDS, MAX_ACCESS_TTL_SECONDS, DEFAULT_ACCESS_TTL_SECONDS);
        long refreshSec = clamp(cmd != null ? cmd.refreshTokenTtlSeconds() : null,
                Math.max(MIN_REFRESH_TTL_SECONDS, accessSec), MAX_REFRESH_TTL_SECONDS, DEFAULT_REFRESH_TTL_SECONDS);

        TokenSettings base = existing.getTokenSettings();
        TokenSettings.Builder builder = base != null
                ? TokenSettings.withSettings(base.getSettings())
                : TokenSettings.builder();
        TokenSettings updatedSettings = builder
                .accessTokenTimeToLive(Duration.ofSeconds(accessSec))
                .refreshTokenTimeToLive(Duration.ofSeconds(refreshSec))
                .build();

        RegisteredClient updatedClient = RegisteredClient.from(existing)
                .tokenSettings(updatedSettings)
                .build();
        registeredClientRepository.save(updatedClient);
        return new SessionPolicySnapshot(updatedClient.getClientId(), accessSec, refreshSec);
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
