package com.cudx.cloud.runtime.tool;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.runtime.config.ToolGovernanceProperties;
import com.cudx.cloud.runtime.entity.ToolExecutionRecordEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ToolExecutionGuard} 工具重复执行防重、幂等状态机流转、幂等键隔离与跨节点审批唤醒单元测试。
 */
class ToolIdempotencyAndReplayTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("读操作（GET）不受幂等拦截，同运行内可重复执行且不生成幂等记录")
    void readMethod_allowsRepeatedExecutionWithoutIdempotencyKey() {
        ToolExecutionGuard guard = ToolExecutionGuard.localDefault(objectMapper);
        ToolExecutionGuard.ToolGuardContext ctx = guardContext(
                "tenant-a", "run-get-1", "order_query", "GET", Map.of("orderNo", "ORD-1"));

        ToolExecutionGuard.GuardCheckResult first = guard.beforeExecute(ctx);
        ToolExecutionGuard.GuardCheckResult second = guard.beforeExecute(ctx);

        assertTrue(first.shouldExecute());
        assertTrue(second.shouldExecute());
        assertNull(first.idempotencyKey());
        assertNull(first.recordId());
    }

    @Test
    @DisplayName("写操作处于 RUNNING 处理中时，并发或重复提交自动短路拦截")
    void writeMethod_blocksDuplicateSubmissionWhileRunning() {
        ToolExecutionGuard guard = ToolExecutionGuard.localDefault(objectMapper);
        ToolExecutionGuard.ToolGuardContext ctx = guardContext(
                "tenant-a", "run-post-1", "order_create", "POST", Map.of("orderNo", "ORD-2"));

        ToolExecutionGuard.GuardCheckResult first = guard.beforeExecute(ctx);
        assertTrue(first.shouldExecute());
        assertNotNull(first.recordId());

        // 尚未调用 afterExecute，仍处于 RUNNING 状态
        ToolExecutionGuard.GuardCheckResult duplicate = guard.beforeExecute(ctx);
        assertFalse(duplicate.shouldExecute());
        assertEquals(first.idempotencyKey(), duplicate.idempotencyKey());
        assertTrue(duplicate.shortCircuitOutput().contains("自动拦截重复提交"));
    }

    @Test
    @DisplayName("写操作失败（FAILED）后允许重试；重试成功（SUCCEEDED）后再次调用命中幂等缓存")
    void writeMethod_allowsRetryAfterFailureAndCachesAfterSuccess() {
        ToolExecutionGuard guard = ToolExecutionGuard.localDefault(objectMapper);
        ToolExecutionGuard.ToolGuardContext ctx = guardContext(
                "tenant-a", "run-retry-1", "payment_submit", "POST", Map.of("billId", "B-100", "amount", 500));

        // 第 1 次执行失败
        ToolExecutionGuard.GuardCheckResult attempt1 = guard.beforeExecute(ctx);
        assertTrue(attempt1.shouldExecute());
        guard.afterExecute(attempt1.recordId(), false, "upstream 504 timeout");

        // 第 2 次允许重试
        ToolExecutionGuard.GuardCheckResult attempt2 = guard.beforeExecute(ctx);
        assertTrue(attempt2.shouldExecute(), "FAILED 状态应允许重新执行");
        assertEquals(attempt1.idempotencyKey(), attempt2.idempotencyKey());
        guard.afterExecute(attempt2.recordId(), true, "{\"receipt\":\"RCP-999\"}");

        // 第 3 次命中 SUCCEEDED 幂等缓存
        ToolExecutionGuard.GuardCheckResult attempt3 = guard.beforeExecute(ctx);
        assertFalse(attempt3.shouldExecute());
        assertTrue(attempt3.shortCircuitOutput().contains("幂等命中"));
        assertTrue(attempt3.shortCircuitOutput().contains("RCP-999"));
    }

    @Test
    @DisplayName("幂等键按租户/运行/接口/归一化参数隔离：参数顺序不同键一致，任一维度不同键隔离")
    void computeIdempotencyKey_normalizesParamOrderAndIsolatesDimensions() {
        ToolExecutionGuard guard = ToolExecutionGuard.localDefault(objectMapper);

        Map<String, Object> paramsOrder1 = new LinkedHashMap<>();
        paramsOrder1.put("a", 1);
        paramsOrder1.put("b", "x");
        Map<String, Object> paramsOrder2 = new LinkedHashMap<>();
        paramsOrder2.put("b", "x");
        paramsOrder2.put("a", 1);

        String baseKey = guard.computeIdempotencyKey("tenant-a", "run-1", "ep_create", paramsOrder1);
        String sameSemanticKey = guard.computeIdempotencyKey("tenant-a", "run-1", "ep_create", paramsOrder2);
        String diffTenantKey = guard.computeIdempotencyKey("tenant-b", "run-1", "ep_create", paramsOrder1);
        String diffRunKey = guard.computeIdempotencyKey("tenant-a", "run-2", "ep_create", paramsOrder1);
        String diffEndpointKey = guard.computeIdempotencyKey("tenant-a", "run-1", "ep_update", paramsOrder1);
        String diffParamKey = guard.computeIdempotencyKey("tenant-a", "run-1", "ep_create", Map.of("a", 2, "b", "x"));

        assertTrue(baseKey.startsWith("idem_"));
        assertEquals(baseKey, sameSemanticKey);
        assertNotEquals(baseKey, diffTenantKey);
        assertNotEquals(baseKey, diffRunKey);
        assertNotEquals(baseKey, diffEndpointKey);
        assertNotEquals(baseKey, diffParamKey);
    }

    @Test
    @DisplayName("被拒绝的高危操作同运行内再次触发直接短路，且已审批记录禁止重复审批（400）")
    void rejectedTool_shortCircuitsReplayAndBlocksDuplicateApproval() throws Exception {
        ToolGovernanceProperties props = new ToolGovernanceProperties();
        props.setEnabled(true);
        props.setApprovalMethods(List.of("DELETE"));
        props.setApprovalTimeoutSeconds(15L);

        ToolExecutionGuard guard = ToolExecutionGuard.localWithProperties(props, objectMapper);
        UserContext owner = new UserContext("u-1", "alice", "tenant-a", Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of());
        ToolExecutionGuard.ToolGuardContext ctx = guardContext(
                "tenant-a", "run-reject-replay", "account_delete", "DELETE", Map.of("accountId", "ACC-7"));

        CompletableFuture<ToolExecutionGuard.GuardCheckResult> future =
                CompletableFuture.supplyAsync(() -> guard.beforeExecute(ctx));

        UUID approvalId = waitForSinglePending(guard, owner);
        guard.submitDecision(approvalId, false, "风险过高拒绝", owner);

        ToolExecutionGuard.GuardCheckResult first = future.get(5, TimeUnit.SECONDS);
        assertFalse(first.shouldExecute());
        assertTrue(first.shortCircuitOutput().contains("未获人工批准"));

        // 对同一审批记录重复提交决策 -> 400
        BusinessException dupApproval = assertThrows(BusinessException.class,
                () -> guard.submitDecision(approvalId, true, "二次篡改", owner));
        assertEquals(400, dupApproval.getCode());

        // 同运行内再次触发相同高危写操作 -> 直接短路，不再次挂起等待审批
        ToolExecutionGuard.GuardCheckResult replay = guard.beforeExecute(ctx);
        assertFalse(replay.shouldExecute());
        assertTrue(replay.shortCircuitOutput().contains("已被用户拒绝"));
    }

    @Test
    @DisplayName("跨节点 Redis 广播唤醒：handleRemoteApprovalSignal 可立即唤醒本机挂起的高危工具执行")
    void handleRemoteApprovalSignal_resumesSuspendedExecution() throws Exception {
        ToolGovernanceProperties props = new ToolGovernanceProperties();
        props.setEnabled(true);
        props.setApprovalMethods(List.of("DELETE"));
        props.setApprovalTimeoutSeconds(15L);

        ToolExecutionGuard guard = ToolExecutionGuard.localWithProperties(props, objectMapper);
        UserContext owner = new UserContext("u-1", "alice", "tenant-a", Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of());
        ToolExecutionGuard.ToolGuardContext ctx = guardContext(
                "tenant-a", "run-remote-hitl", "order_delete", "DELETE", Map.of("id", "888"));

        CompletableFuture<ToolExecutionGuard.GuardCheckResult> future =
                CompletableFuture.supplyAsync(() -> guard.beforeExecute(ctx));

        UUID approvalId = waitForSinglePending(guard, owner);
        String payload = objectMapper.writeValueAsString(Map.of(
                "approvalId", approvalId.toString(),
                "approved", true,
                "operator", "alice",
                "reason", "远端节点批准"
        ));
        guard.handleRemoteApprovalSignal(payload);

        ToolExecutionGuard.GuardCheckResult resumed = future.get(5, TimeUnit.SECONDS);
        assertTrue(resumed.shouldExecute(), "收到远端批准信号后应恢复放行执行");
        assertEquals(approvalId, resumed.recordId());
    }

    private static ToolExecutionGuard.ToolGuardContext guardContext(
            String tenantId, String runId, String endpointCode, String httpMethod, Map<String, Object> params) {
        return new ToolExecutionGuard.ToolGuardContext(
                tenantId, runId, UUID.randomUUID().toString(), "u-1",
                endpointCode, "测试工具", httpMethod, params
        );
    }

    private static UUID waitForSinglePending(ToolExecutionGuard guard, UserContext owner) throws Exception {
        for (int i = 0; i < 50; i++) {
            List<ToolExecutionRecordEntity> list = guard.listPendingApprovals(owner);
            if (!list.isEmpty()) {
                return list.get(0).getId();
            }
            Thread.sleep(20L);
        }
        throw new AssertionError("等待待审批工具记录超时");
    }
}
