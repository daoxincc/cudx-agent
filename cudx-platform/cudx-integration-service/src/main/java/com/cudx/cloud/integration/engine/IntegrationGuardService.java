package com.cudx.cloud.integration.engine;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 外部系统调用韧性治理守护器（按 {@code tenantId:systemId} 维度提供滑动窗口限流与连续失败熔断保护）。
 */
@Component
public class IntegrationGuardService {

    private static final long WINDOW_MILLIS = 60_000L;

    private final IntegrationSecurityProperties properties;
    private final Clock clock;
    private final ConcurrentMap<String, SystemGuardState> states = new ConcurrentHashMap<>();

    /**
     * 构造外部系统韧性治理守护器（使用系统时钟，供 Spring 自动装配）。
     *
     * @param properties 集成安全治理配置
     */
    @Autowired
    public IntegrationGuardService(IntegrationSecurityProperties properties) {
        this(properties, Clock.systemUTC());
    }

    /**
     * 构造外部系统韧性治理守护器（支持测试注入自定义时钟）。
     *
     * @param properties 集成安全治理配置
     * @param clock      时钟实例
     */
    public IntegrationGuardService(IntegrationSecurityProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * 在发起外部调用前校验限流配额与熔断器状态，不通过时立即快速失败。
     *
     * @param tenantId   租户标识
     * @param systemId   外部系统 ID
     * @param systemName 外部系统名称（用于友好提示）
     */
    public void checkAllowed(String tenantId, UUID systemId, String systemName) {
        if (systemId == null) {
            return;
        }
        String key = tenantId + ":" + systemId;
        SystemGuardState state = states.computeIfAbsent(key, k -> new SystemGuardState());
        long now = clock.millis();
        String displayName = (systemName != null && !systemName.isBlank()) ? systemName : systemId.toString();

        synchronized (state) {
            // 1. 熔断器检查（OPEN 状态且未过冷却期直接拒绝；过冷却期后放行半开探针）
            if (state.openUntilMillis > now) {
                long remainSec = Math.max(1L, (state.openUntilMillis - now + 999L) / 1000L);
                // 外部系统「{0}」连续异常已触发熔断保护，请 {1} 秒后重试
                throw BusinessException.of(IntegrationErrorCode.SYSTEM_CIRCUIT_OPEN, displayName, remainSec);
            }
            // 2. 每分钟滑动窗口限流检查
            int limit = properties.getMaxCallsPerMinutePerSystem();
            if (limit > 0) {
                while (!state.callTimestamps.isEmpty() && now - state.callTimestamps.peekFirst() >= WINDOW_MILLIS) {
                    state.callTimestamps.pollFirst();
                }
                if (state.callTimestamps.size() >= limit) {
                    // 外部系统「{0}」调用频率超出上限（{1} 次/分钟），请稍后重试
                    throw BusinessException.of(IntegrationErrorCode.SYSTEM_RATE_LIMITED, displayName, limit);
                }
                state.callTimestamps.addLast(now);
            }
        }
    }

    /**
     * 记录单次外部调用结果以驱动熔断器状态收敛。
     *
     * @param tenantId         租户标识
     * @param systemId         外部系统 ID
     * @param transportHealthy 传输层与上游服务是否健康（HTTP 2xx~4xx 视为服务可达健康，网络异常/超时/5xx 视为故障）
     */
    public void recordOutcome(String tenantId, UUID systemId, boolean transportHealthy) {
        if (systemId == null) {
            return;
        }
        String key = tenantId + ":" + systemId;
        SystemGuardState state = states.computeIfAbsent(key, k -> new SystemGuardState());
        long now = clock.millis();

        synchronized (state) {
            if (transportHealthy) {
                state.consecutiveFailures = 0;
                state.openUntilMillis = 0L;
                return;
            }
            state.consecutiveFailures++;
            int threshold = properties.getCircuitFailureThreshold();
            if (threshold > 0 && state.consecutiveFailures >= threshold) {
                long openMs = Math.max(5L, properties.getCircuitOpenSeconds()) * 1000L;
                state.openUntilMillis = now + openMs;
                state.consecutiveFailures = 0;
            }
        }
    }

    /** 单个外部系统的限流与熔断运行态。 */
    private static final class SystemGuardState {
        private final Deque<Long> callTimestamps = new ArrayDeque<>();
        private int consecutiveFailures;
        private long openUntilMillis;
    }
}
