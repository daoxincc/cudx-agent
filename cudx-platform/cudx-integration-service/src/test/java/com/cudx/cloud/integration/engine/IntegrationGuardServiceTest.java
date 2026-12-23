package com.cudx.cloud.integration.engine;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link IntegrationGuardService} 滑动窗口限流与连续失败熔断器单元测试。
 */
class IntegrationGuardServiceTest {

    @Test
    @DisplayName("超出系统级每分钟调用上限时触发 429 限流，窗口滑过后自动恢复")
    void checkAllowed_enforcesRateLimitAndRecovers() {
        IntegrationSecurityProperties props = new IntegrationSecurityProperties();
        props.setMaxCallsPerMinutePerSystem(2);
        props.setCircuitFailureThreshold(5);

        AtomicLong nowMs = new AtomicLong(1_760_000_000_000L);
        Clock clock = new MutableClock(nowMs);
        IntegrationGuardService guard = new IntegrationGuardService(props, clock);
        UUID sysId = UUID.randomUUID();

        assertDoesNotThrow(() -> guard.checkAllowed("tenant-a", sysId, "ERP"));
        assertDoesNotThrow(() -> guard.checkAllowed("tenant-a", sysId, "ERP"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> guard.checkAllowed("tenant-a", sysId, "ERP"));
        assertEquals(429, ex.getCode());

        // 推进 61 秒，滑动窗口清空
        nowMs.addAndGet(61_000L);
        assertDoesNotThrow(() -> guard.checkAllowed("tenant-a", sysId, "ERP"));
    }

    @Test
    @DisplayName("连续传输/5xx 失败达到阈值触发 503 熔断，冷却期满后放行探针并在成功后关闭熔断")
    void recordOutcome_opensAndClosesCircuitBreaker() {
        IntegrationSecurityProperties props = new IntegrationSecurityProperties();
        props.setMaxCallsPerMinutePerSystem(100);
        props.setCircuitFailureThreshold(3);
        props.setCircuitOpenSeconds(30);

        AtomicLong nowMs = new AtomicLong(1_760_000_000_000L);
        Clock clock = new MutableClock(nowMs);
        IntegrationGuardService guard = new IntegrationGuardService(props, clock);
        UUID sysId = UUID.randomUUID();

        guard.recordOutcome("tenant-a", sysId, false);
        guard.recordOutcome("tenant-a", sysId, false);
        assertDoesNotThrow(() -> guard.checkAllowed("tenant-a", sysId, "CRM"));

        // 第 3 次失败触发熔断
        guard.recordOutcome("tenant-a", sysId, false);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> guard.checkAllowed("tenant-a", sysId, "CRM"));
        assertEquals(503, ex.getCode());

        // 31 秒后冷却期满，放行探针并在成功后重置
        nowMs.addAndGet(31_000L);
        assertDoesNotThrow(() -> guard.checkAllowed("tenant-a", sysId, "CRM"));
        guard.recordOutcome("tenant-a", sysId, true);
        assertDoesNotThrow(() -> guard.checkAllowed("tenant-a", sysId, "CRM"));
    }

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        private MutableClock(AtomicLong millis) {
            this.millis = millis;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }
}
