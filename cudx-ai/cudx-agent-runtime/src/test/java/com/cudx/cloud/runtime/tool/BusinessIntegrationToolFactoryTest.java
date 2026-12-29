package com.cudx.cloud.runtime.tool;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.api.runtime.dto.AiToolCallRecord;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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

    @Test
    @DisplayName("P0：评测沙箱模拟模式（dryRunSimulation=true）保留工具定义与参数校验且确保真实外部写入为零")
    void dryRunSimulation_preservesToolSchemaAndParamsButProducesZeroExternalWrites() {
        BusinessIntegrationToolFactory factory = new BusinessIntegrationToolFactory(
                integrationClient, agentAppInternalClient, auditReporter, new ObjectMapper());
        IntegrationEndpointSummary writeEp = new IntegrationEndpointSummary(
                UUID.randomUUID(), UUID.randomUUID(), "erp", "ERP", "erp.order.modify", "修改订单",
                IntegrationProtocol.REST, "POST", "/orders/modify", "修改销售订单金额", List.of("orderNo", "amount"));
        when(integrationClient.listEnabledEndpoints("tenant-eval")).thenReturn(R.ok(List.of(writeEp)));
        when(agentAppInternalClient.listAssetGrantMap("TOOL", "tenant-eval"))
                .thenReturn(R.ok(Map.of("erp.order.modify", List.of("ORDER_OPERATOR"))));

        List<Map<String, Object>> steps = new java.util.ArrayList<>();
        List<AiToolCallRecord> records = new java.util.ArrayList<>();
        BusinessIntegrationToolFactory.ToolBuildContext evalCtx = new BusinessIntegrationToolFactory.ToolBuildContext(
                "tenant-eval", "run-eval-1", "bundle-1", "order-agent", "eval-gate", "eval-gate", "trace-eval-1",
                List.of("erp.order.modify"), Set.of("ORDER_OPERATOR"), false, steps::add, records::add, true);

        BusinessIntegrationToolFactory.ToolBuildResult result = factory.buildTools(evalCtx);
        assertEquals(1, result.callbacks().size(), "评测沙箱仍应完整保留工具定义与参数 Schema");
        String output = result.callbacks().get(0).call("{\"orderNo\":\"SO-999\",\"amount\":1280}");
        assertTrue(output.contains("\"simulated\":true"));
        assertTrue(output.contains("\"valid\":true"));
        assertTrue(output.contains("\"erp.order.modify\""));
        assertTrue(output.contains("\"orderNo\""));
        assertTrue(output.contains("\"amount\""));
        assertTrue(records.get(0).success());
        assertEquals("SUCCESS", steps.get(steps.size() - 1).get("status"));

        // P1 回归：无效 JSON 入参必须校验失败并记录 ERROR（严禁退回空参数记 SUCCESS）
        String badJsonOut = result.callbacks().get(0).call("{invalid-json");
        assertTrue(badJsonOut.contains("\"valid\":false"));
        assertFalse(records.get(1).success());
        assertEquals("ERROR", steps.get(steps.size() - 1).get("status"));

        // P1 回归：缺少工具声明的必填字段 amount 必须校验失败并记录 ERROR
        String missingFieldOut = result.callbacks().get(0).call("{\"orderNo\":\"SO-999\"}");
        assertTrue(missingFieldOut.contains("\"valid\":false"));
        assertTrue(missingFieldOut.contains("amount"));
        assertFalse(records.get(2).success());
        assertEquals("ERROR", steps.get(steps.size() - 1).get("status"));

        verify(integrationClient, never()).invoke(any());
    }
}
