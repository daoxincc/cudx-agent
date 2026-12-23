package com.cudx.cloud.runtime.tool;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.runtime.config.ToolGovernanceProperties;
import com.cudx.cloud.runtime.entity.ToolExecutionRecordEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ToolExecutionGuard} 写工具幂等防重与高危操作 HITL 人工审批闭环单元测试。
 */
@ExtendWith(MockitoExtension.class)
class ToolExecutionGuardTest {

    @Mock
    private IntegrationClient integrationClient;
    @Mock
    private AgentAppInternalClient agentAppInternalClient;
    @Mock
    private AuditReporter auditReporter;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("同一运行内重复调用写工具命中幂等缓存，下游外部接口仅执行一次且透传 Idempotency-Key 头")
    void writeTool_enforcesIdempotencyAndPropagatesIdempotencyKey() {
        ToolExecutionGuard guard = ToolExecutionGuard.localDefault(objectMapper);
        BusinessIntegrationToolFactory factory = new BusinessIntegrationToolFactory(
                integrationClient, agentAppInternalClient, auditReporter, objectMapper, guard);

        IntegrationEndpointSummary ep = new IntegrationEndpointSummary(
                UUID.randomUUID(), UUID.randomUUID(), "erp", "ERP", "order_create", "创建订单",
                IntegrationProtocol.REST, "POST", "/orders", "创建订单", List.of("orderNo"));
        when(integrationClient.listEnabledEndpoints("tenant-a")).thenReturn(R.ok(List.of(ep)));
        when(agentAppInternalClient.listAssetGrantMap(anyString(), anyString())).thenReturn(R.ok(Map.of()));
        when(integrationClient.invoke(any())).thenReturn(R.ok(new IntegrationInvokeResponse(
                UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 50L,
                "{\"ok\":true}", Map.of("orderNo", "ORD-001"), "")));

        BusinessIntegrationToolFactory.ToolBuildContext ctx = new BusinessIntegrationToolFactory.ToolBuildContext(
                "tenant-a", "run-idem-1", UUID.randomUUID().toString(), "erp-agent",
                "u-1", "alice", "trace-1", List.of("order_create"), Set.of("DEVELOPER"), false, null, null);
        ToolCallback callback = factory.buildTools(ctx).callbacks().get(0);

        String first = callback.call("{\"orderNo\":\"ORD-001\",\"amount\":100}");
        // 参数顺序不同但语义相同，也应生成相同幂等键并命中缓存
        String second = callback.call("{\"amount\":100,\"orderNo\":\"ORD-001\"}");

        assertTrue(first.contains("ORD-001"));
        assertTrue(second.contains("幂等命中"));
        ArgumentCaptor<IntegrationInvokeRequest> reqCaptor = ArgumentCaptor.forClass(IntegrationInvokeRequest.class);
        verify(integrationClient, times(1)).invoke(reqCaptor.capture());
        assertNotNull(reqCaptor.getValue().extraHeaders());
        assertTrue(reqCaptor.getValue().extraHeaders().get("Idempotency-Key").startsWith("idem_"));
    }

    @Test
    @DisplayName("高危 DELETE 工具挂起等待人工确认：跨用户越权审批抛 403，本人拒绝后阻断调用，批准后恢复执行")
    void highRiskTool_enforcesHitlApprovalOwnershipAndResume() throws Exception {
        ToolGovernanceProperties props = new ToolGovernanceProperties();
        props.setEnabled(true);
        props.setApprovalMethods(List.of("DELETE"));
        props.setApprovalTimeoutSeconds(15L);

        ToolExecutionGuard guard = ToolExecutionGuard.localWithProperties(props, objectMapper);
        BusinessIntegrationToolFactory factory = new BusinessIntegrationToolFactory(
                integrationClient, agentAppInternalClient, auditReporter, objectMapper, guard);

        IntegrationEndpointSummary deleteEp = new IntegrationEndpointSummary(
                UUID.randomUUID(), UUID.randomUUID(), "erp", "ERP", "order_delete", "删除订单",
                IntegrationProtocol.REST, "DELETE", "/orders/{{id}}", "删除订单", List.of("id"));
        when(integrationClient.listEnabledEndpoints("tenant-a")).thenReturn(R.ok(List.of(deleteEp)));
        when(agentAppInternalClient.listAssetGrantMap(anyString(), anyString())).thenReturn(R.ok(Map.of()));

        UserContext owner = new UserContext("u-1", "alice", "tenant-a", Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of());
        UserContext attacker = new UserContext("u-2", "bob", "tenant-a", Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of());

        // 1. 场景 A：拒绝执行
        BusinessIntegrationToolFactory.ToolBuildContext rejectCtx = new BusinessIntegrationToolFactory.ToolBuildContext(
                "tenant-a", "run-del-reject", UUID.randomUUID().toString(), "erp-agent",
                "u-1", "alice", "trace-2", List.of("order_delete"), Set.of("USER"), false, null, null);
        ToolCallback rejectCb = factory.buildTools(rejectCtx).callbacks().get(0);
        CompletableFuture<String> rejectFuture = CompletableFuture.supplyAsync(() -> rejectCb.call("{\"id\":\"99\"}"));

        List<ToolExecutionRecordEntity> pending = waitForPending(guard, owner);
        UUID rejectApprovalId = pending.get(0).getId();

        // 跨用户尝试越权审批 -> 403
        BusinessException forbidden = assertThrows(BusinessException.class,
                () -> guard.submitDecision(rejectApprovalId, true, "hijack", attacker));
        assertEquals(403, forbidden.getCode());

        // 本人拒绝 -> 阻断外部调用
        guard.submitDecision(rejectApprovalId, false, "误操作取消", owner);
        String rejectOutput = rejectFuture.get(5, TimeUnit.SECONDS);
        assertTrue(rejectOutput.contains("未获人工批准"));
        verify(integrationClient, never()).invoke(any());

        // 2. 场景 B：批准执行
        when(integrationClient.invoke(any())).thenReturn(R.ok(new IntegrationInvokeResponse(
                UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 30L,
                "{\"deleted\":true}", Map.of("deleted", true), "")));
        BusinessIntegrationToolFactory.ToolBuildContext approveCtx = new BusinessIntegrationToolFactory.ToolBuildContext(
                "tenant-a", "run-del-approve", UUID.randomUUID().toString(), "erp-agent",
                "u-1", "alice", "trace-3", List.of("order_delete"), Set.of("USER"), false, null, null);
        ToolCallback approveCb = factory.buildTools(approveCtx).callbacks().get(0);
        CompletableFuture<String> approveFuture = CompletableFuture.supplyAsync(() -> approveCb.call("{\"id\":\"100\"}"));

        List<ToolExecutionRecordEntity> pending2 = waitForPending(guard, owner);
        guard.submitDecision(pending2.get(0).getId(), true, "确认删除", owner);
        String approveOutput = approveFuture.get(5, TimeUnit.SECONDS);
        assertTrue(approveOutput.contains("deleted"));
        verify(integrationClient, times(1)).invoke(any());
    }

    private List<ToolExecutionRecordEntity> waitForPending(ToolExecutionGuard guard, UserContext owner) throws Exception {
        for (int i = 0; i < 50; i++) {
            List<ToolExecutionRecordEntity> list = guard.listPendingApprovals(owner);
            if (!list.isEmpty()) {
                return list;
            }
            Thread.sleep(20L);
        }
        throw new AssertionError("等待待审批工具记录超时");
    }
}
