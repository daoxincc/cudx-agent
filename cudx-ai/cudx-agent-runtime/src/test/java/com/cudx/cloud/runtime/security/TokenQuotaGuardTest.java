package com.cudx.cloud.runtime.security;

import com.cudx.cloud.api.admin.client.TokenQuotaInternalClient;
import com.cudx.cloud.api.admin.dto.EffectiveTokenQuota;
import com.cudx.cloud.api.admin.enums.QuotaExceedAction;
import com.cudx.cloud.api.admin.enums.QuotaScopeType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * {@link TokenQuotaGuard} 运行期配额拦截（BLOCK / WARN / Fail-Open / 管理员同样受控）单元测试。
 */
@ExtendWith(MockitoExtension.class)
class TokenQuotaGuardTest {

    @Mock
    private TokenQuotaInternalClient quotaClient;

    private TokenQuotaGuard guard;

    @BeforeEach
    void setUp() {
        guard = new TokenQuotaGuard(quotaClient);
    }

    @Test
    @DisplayName("管理员触发日/月 Token 上限且策略为 BLOCK 时同样返回 429 拦截")
    void assertChatQuotaAvailable_blocksAdminWhenLimitReached() {
        UserContext admin = new UserContext(
                "u-admin", "admin", "default",
                Set.of("ADMIN"), Set.of(), true,
                null, null, DataScopeType.ALL, Set.of()
        );
        EffectiveTokenQuota exhausted = new EffectiveTokenQuota(
                QuotaScopeType.ROLE, 100_000L, 1_000_000L, QuotaExceedAction.BLOCK, 80, 100_000L, 300_000L);
        when(quotaClient.resolveEffectiveChatQuota("default", "u-admin", null, "ADMIN"))
                .thenReturn(R.ok(exhausted));

        BusinessException ex = assertThrows(BusinessException.class, () -> guard.assertChatQuotaAvailable(admin));
        assertEquals(429, ex.getCode());
    }

    @Test
    @DisplayName("工作流组织池超额但策略为 WARN 时告警放行，不阻断审批流执行")
    void assertWorkflowQuotaAvailable_allowsWhenWarnMode() {
        UUID costOrgId = UUID.randomUUID();
        EffectiveTokenQuota warnQuota = new EffectiveTokenQuota(
                QuotaScopeType.WORKFLOW_ORG, 50_000L, 500_000L, QuotaExceedAction.WARN, 80, 60_000L, 120_000L);
        when(quotaClient.resolveEffectiveWorkflowQuota("default", costOrgId)).thenReturn(R.ok(warnQuota));

        assertDoesNotThrow(() -> guard.assertWorkflowQuotaAvailable("default", costOrgId));
    }

    @Test
    @DisplayName("控制面配额接口短时异常时按 Fail-Open 放行，避免阻塞核心业务")
    void assertChatQuotaAvailable_failsOpenOnClientError() {
        UserContext user = new UserContext(
                "u-1", "alice", "default",
                Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()
        );
        when(quotaClient.resolveEffectiveChatQuota(anyString(), anyString(), any(), anyString()))
                .thenThrow(new RuntimeException("connection timeout"));

        assertDoesNotThrow(() -> guard.assertChatQuotaAvailable(user));
    }
}
