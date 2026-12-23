package com.cudx.cloud.runtime.tool;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.api.R;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 业务接口动态工具工厂单元测试（含 Fail-Closed 授权防越权验证）。
 */
@ExtendWith(MockitoExtension.class)
class BusinessIntegrationToolFactoryTest {

    @Mock
    private IntegrationClient integrationClient;
    @Mock
    private AgentAppInternalClient agentAppInternalClient;
    @Mock
    private AuditReporter auditReporter;

    @Test
    @DisplayName("工具名清洗符合函数调用规范且满足长度上限")
    void toSafeToolNameShouldSanitizeSpecialCharsAndRespectMaxLength() {
        assertEquals("biz_erp_order_query", BusinessIntegrationToolFactory.toSafeToolName("erp-order.query"));
        String longCode = "a".repeat(80);
        String result = BusinessIntegrationToolFactory.toSafeToolName(longCode);
        assertTrue(result.startsWith("biz_"));
        assertEquals(60, result.length());
    }

    @Test
    @DisplayName("拉取工具角色白名单失败时遵循 Fail-Closed 策略拒绝非管理员挂载工具，管理员仍可放行")
    void buildTools_failClosedWhenGrantLookupFails() {
        BusinessIntegrationToolFactory factory = new BusinessIntegrationToolFactory(
                integrationClient, agentAppInternalClient, auditReporter, new ObjectMapper());
        IntegrationEndpointSummary ep = new IntegrationEndpointSummary(
                UUID.randomUUID(), UUID.randomUUID(), "erp", "ERP", "order_create", "创建订单",
                IntegrationProtocol.REST, "POST", "/orders", "创建销售订单", List.of("orderNo"));
        when(integrationClient.listEnabledEndpoints("tenant-a")).thenReturn(R.ok(List.of(ep)));
        when(agentAppInternalClient.listAssetGrantMap(anyString(), anyString()))
                .thenThrow(new RuntimeException("admin service unavailable"));

        BusinessIntegrationToolFactory.ToolBuildContext userCtx = new BusinessIntegrationToolFactory.ToolBuildContext(
                "tenant-a", "run-1", "sess-1", "app-1", "u-1", "alice", "trace-1",
                List.of("order_create"), Set.of("DEVELOPER"), false, null, null);
        BusinessIntegrationToolFactory.ToolBuildResult userResult = factory.buildTools(userCtx);
        assertTrue(userResult.callbacks().isEmpty());

        BusinessIntegrationToolFactory.ToolBuildContext adminCtx = new BusinessIntegrationToolFactory.ToolBuildContext(
                "tenant-a", "run-2", "sess-1", "app-1", "u-admin", "admin", "trace-2",
                List.of("order_create"), Set.of("ADMIN"), true, null, null);
        BusinessIntegrationToolFactory.ToolBuildResult adminResult = factory.buildTools(adminCtx);
        assertEquals(1, adminResult.callbacks().size());
    }

    @Test
    @DisplayName("角色白名单匹配校验正确区分有权限角色与无权限角色")
    void isRoleAuthorized_enforcesGrantList() {
        BusinessIntegrationToolFactory factory = new BusinessIntegrationToolFactory(
                integrationClient, agentAppInternalClient, auditReporter, new ObjectMapper());
        IntegrationEndpointSummary ep = new IntegrationEndpointSummary(
                UUID.randomUUID(), UUID.randomUUID(), "erp", "ERP", "order_approve", "审批订单",
                IntegrationProtocol.REST, "POST", "/orders/approve", "审批订单", List.of("orderId"));
        Map<String, List<String>> grants = Map.of("order_approve", List.of("FINANCE_LEAD"));

        assertFalse(factory.isRoleAuthorized(ep, grants, Set.of("DEVELOPER"), false));
        assertTrue(factory.isRoleAuthorized(ep, grants, Set.of("FINANCE_LEAD"), false));
        assertFalse(factory.isRoleAuthorized(ep, null, Set.of("FINANCE_LEAD"), false));
        assertTrue(factory.isRoleAuthorized(ep, null, Set.of(), true));
    }
}
