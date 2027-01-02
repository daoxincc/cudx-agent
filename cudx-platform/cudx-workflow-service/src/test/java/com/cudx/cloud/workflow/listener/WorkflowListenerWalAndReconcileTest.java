package com.cudx.cloud.workflow.listener;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 工作流业务监听器预写意向日志（WAL）、结果不确定态与人工核实对账单元测试。
 */
class WorkflowListenerWalAndReconcileTest extends AbstractWorkflowListenerTestSupport {

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_blocksNewEventIdWhenSameScopeSlotHasUnconfirmedInProgressLog() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("ok", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setEventType(src.getEventType());
            copy.setTargetType(src.getTargetType());
            copy.setTargetService(src.getTargetService());
            copy.setHandlerCode(src.getHandlerCode());
            copy.setEndpointCode(src.getEndpointCode());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doThrow(new RuntimeException("simulated db failure on log update"))
                .when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()))
                    .filter(e -> values.contains(e.getEventId())
                            || (values.contains(e.getInstanceId()) && values.contains(e.getEndpointCode())))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_wal_var", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "ep-deduct", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        UUID taskId = UUID.randomUUID();

        // 1. 首次提交：外部调用成功但更新 SUCCESS 日志失败，留下 IN_PROGRESS 记录
        Map<String, Object> vars1 = new LinkedHashMap<>();
        vars1.put("quota", 10);
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                vars1, taskId.toString()));
        assertEquals(1, invokeCount.get());

        // 2. 并行分支更新变量 quota=8 后重提：算出新 eventId，但同作用域同槽位仍存在 IN_PROGRESS，必须 fail-closed 阻断
        Map<String, Object> vars2 = new LinkedHashMap<>();
        vars2.put("quota", 8);
        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        vars2, taskId.toString())));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", ex.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rejectsInProgressLogFailClosed() {
        UUID logId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        WfListenerLogEntity inProgress = new WfListenerLogEntity();
        inProgress.setId(logId);
        inProgress.setTenantId("t1");
        inProgress.setInstanceId(instId);
        inProgress.setNodeId("appr_1");
        inProgress.setEventId("evt-in-progress-1");
        inProgress.setEventType("TASK_APPROVED");
        inProgress.setTargetType("INTEGRATION");
        inProgress.setEndpointCode("ep-sync");
        inProgress.setExecMode("SYNC");
        inProgress.setStatus("IN_PROGRESS");
        inProgress.setRequestPayload("{\"eventId\":\"evt-in-progress-1\"}");

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inProgress);

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", ex.getMessageCode());
        org.mockito.Mockito.verifyNoInteractions(integrationClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_blocksAutoRetryFailClosedWhenWalUpdateFailedLeavingInProgressLog() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger firstCalls = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-first".equals(req.endpointCode())) {
                firstCalls.incrementAndGet();
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                        Map.of("ok", true), null));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                    Map.of(), "第二个监听器拦截触发回滚"));
        });
        // 模拟 WAL 预写 IN_PROGRESS 成功落库，但调用完成后更新为 SUCCESS 时数据库异常失败
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doThrow(new RuntimeException("simulated db failure on log update"))
                .when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"amount\":100}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_wal", "APPROVAL", "WAL节点", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-first", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-second", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        String execKey = UUID.randomUUID().toString();

        // 1. 首次执行：第一个监听器外部调用成功但更新 SUCCESS 日志失败（库中保留 IN_PROGRESS），随后第二个监听器阻断回滚
        BusinessException firstEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execKey)));
        assertEquals("workflow.listener.blocked", firstEx.getMessageCode());
        assertEquals(1, firstCalls.get());

        // 2. 自动续跑：检测到 IN_PROGRESS 预写日志，必须按 fail-closed 抛出不确定异常，绝不重复调用第一个监听器
        BusinessException uncertainEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execKey)));
        assertEquals(409, uncertainEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", uncertainEx.getMessageCode());
        assertEquals(1, firstCalls.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void reconcileInProgressLog_unblocksAutoResumeOnSuccessAndAllowsRetryOnFailed() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 6L, "{}",
                    Map.of("reinvokedAfterFailedReconcile", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity updated = inv.getArgument(0);
            persistedLogs.removeIf(e -> e.getId().equals(updated.getId()));
            persistedLogs.add(updated);
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream().filter(e -> values.contains(e.getId())).findFirst().orElse(null);
        });
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()))
                    .filter(e -> values.contains(e.getEventId())
                            || (values.contains(e.getInstanceId()) && values.contains(e.getEndpointCode())))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID instId = UUID.randomUUID();
        String execKey = UUID.randomUUID().toString();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setFormData("{\"amount\":100}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_rec", "APPROVAL", "对账节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-rec", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));

        // 1. 构造一条停留在 IN_PROGRESS 的未确认日志（匹配无指纹/当前执行作用域）
        String legacyEventId = UUID.nameUUIDFromBytes(String.join("|",
                "t1", instId.toString(), "appr_rec", execKey,
                "NODE_COMPLETE", "INTEGRATION", "", "", "ep-rec", "0").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        WfListenerLogEntity inProgress = new WfListenerLogEntity();
        inProgress.setId(UUID.randomUUID());
        inProgress.setTenantId("t1");
        inProgress.setInstanceId(instId);
        inProgress.setNodeId("appr_rec");
        inProgress.setEventId(legacyEventId);
        inProgress.setEventType("NODE_COMPLETE");
        inProgress.setTargetType("INTEGRATION");
        inProgress.setEndpointCode("ep-rec");
        inProgress.setExecMode("SYNC");
        inProgress.setStatus("IN_PROGRESS");
        inProgress.setRequestPayload("{\"eventId\":\"" + legacyEventId + "\",\"formData\":{\"amount\":100},\"variables\":{},\"comment\":\"\"}");
        persistedLogs.add(inProgress);

        // 2. 人工核实为 SUCCESS 并登记外部确认变量 -> 自动续跑直接恢复变量且不重调外部接口
        WfListenerLogEntity reconciledSuccess = dispatcher.reconcileInProgressLog(
                "t1",
                inProgress.getId(),
                new com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest(
                        "SUCCESS", Map.of("receiptNo", "EXT-OK-1"), "已核对外部系统入账成功")
        );
        assertEquals("SUCCESS", reconciledSuccess.getStatus());
        Map<String, Object> resumedVars = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                new LinkedHashMap<>(), execKey));
        assertEquals("EXT-OK-1", resumedVars.get("receiptNo"));
        assertEquals(0, invokeCount.get());

        // 3. 已结案为 SUCCESS 的日志禁止再次对账
        BusinessException statusEx = assertThrows(BusinessException.class, () -> dispatcher.reconcileInProgressLog(
                "t1", inProgress.getId(),
                new com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest("FAILED", null, "误操作")));
        assertEquals(409, statusEx.getCode());
        assertEquals("workflow.listener.reconcile_status_not_allowed", statusEx.getMessageCode());

        // 4. 另一条 IN_PROGRESS 日志人工核实为 FAILED 后，允许运维安全调用 retryLog 重新外调
        WfListenerLogEntity inProgress2 = new WfListenerLogEntity();
        inProgress2.setId(UUID.randomUUID());
        inProgress2.setTenantId("t1");
        inProgress2.setInstanceId(UUID.randomUUID());
        inProgress2.setNodeId("appr_rec_2");
        inProgress2.setEventId("evt-rec-fail-1");
        inProgress2.setEventType("NODE_COMPLETE");
        inProgress2.setTargetType("INTEGRATION");
        inProgress2.setEndpointCode("ep-rec-2");
        inProgress2.setExecMode("SYNC");
        inProgress2.setStatus("IN_PROGRESS");
        inProgress2.setRequestPayload("{\"eventId\":\"evt-rec-fail-1\",\"eventType\":\"NODE_COMPLETE\"}");
        persistedLogs.add(inProgress2);

        WfListenerLogEntity reconciledFailed = dispatcher.reconcileInProgressLog(
                "t1", inProgress2.getId(),
                new com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest("FAILED", null, "外部确认未收到请求"));
        assertEquals("FAILED", reconciledFailed.getStatus());

        WfListenerLogEntity retried = dispatcher.retryLog("t1", inProgress2.getId());
        assertEquals("SUCCESS", retried.getStatus());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_writesInProgressWalBeforeExternalCallSoLogUpdateFailureBlocksSecondCall() {
        UUID logId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        java.util.concurrent.atomic.AtomicInteger updateCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        java.util.concurrent.atomic.AtomicReference<String> persistedStatus =
                new java.util.concurrent.atomic.AtomicReference<>("FAILED");
        java.util.concurrent.atomic.AtomicInteger persistedRetryCount =
                new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.function.Supplier<WfListenerLogEntity> loadRowFromDb = () -> {
            WfListenerLogEntity row = new WfListenerLogEntity();
            row.setId(logId);
            row.setTenantId("t1");
            row.setInstanceId(instId);
            row.setNodeId("appr_retry_wal");
            row.setEventId("evt-retry-wal-1");
            row.setEventType("TASK_APPROVED");
            row.setTargetType("INTEGRATION");
            row.setEndpointCode("ep-retry-wal");
            row.setExecMode("SYNC");
            row.setStatus(persistedStatus.get());
            row.setRetryCount(persistedRetryCount.get());
            row.setRequestPayload("{\"eventId\":\"evt-retry-wal-1\",\"eventType\":\"TASK_APPROVED\"}");
            return row;
        };

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv -> loadRowFromDb.get());
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            WfListenerLogEntity row = loadRowFromDb.get();
            return (values.contains(row.getStatus()) && values.contains(row.getEventId()))
                    ? List.of(row)
                    : List.of();
        });
        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("ok", true), null));
        });
        // 第一次更新（预写 IN_PROGRESS）成功落库；第二次更新（写终态 SUCCESS）模拟数据库故障失败
        org.mockito.Mockito.doAnswer(inv -> {
            int n = updateCalls.incrementAndGet();
            WfListenerLogEntity arg = inv.getArgument(0);
            if (n == 1) {
                persistedStatus.set(arg.getStatus());
                persistedRetryCount.set(arg.getRetryCount());
                return null;
            }
            throw new RuntimeException("simulated db error after external call succeeded");
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );

        // 1. 首次手工重试：外调成功但写回终态失败 -> 抛 409 且库中状态保留 IN_PROGRESS
        BusinessException firstEx = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, firstEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", firstEx.getMessageCode());
        assertEquals("IN_PROGRESS", persistedStatus.get());
        assertEquals(1, invokeCount.get());

        // 2. 再次手工重试：因库中保留 IN_PROGRESS，直接被 409 拦截，绝不发起第二次外调
        BusinessException secondEx = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, secondEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", secondEx.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_checksInProgressBeforeReusingOlderSucceededLog() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicBoolean failLogUpdate = new java.util.concurrent.atomic.AtomicBoolean(false);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("ok", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setEventType(src.getEventType());
            copy.setTargetType(src.getTargetType());
            copy.setTargetService(src.getTargetService());
            copy.setHandlerCode(src.getHandlerCode());
            copy.setEndpointCode(src.getEndpointCode());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            if (failLogUpdate.get()) {
                throw new RuntimeException("simulated db error on second submission");
            }
            WfListenerLogEntity src = inv.getArgument(0);
            persistedLogs.stream().filter(e -> e.getId().equals(src.getId())).findFirst().ifPresent(existing -> {
                existing.setStatus(src.getStatus());
                existing.setResponsePayload(src.getResponsePayload());
            });
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()))
                    .filter(e -> values.contains(e.getEventId())
                            || (values.contains(e.getInstanceId()) && values.contains(e.getEndpointCode())))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_order", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "ep-order", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        UUID taskId = UUID.randomUUID();

        // 1. 第一次提交输入 A（quantity=5）成功落库 SUCCESS
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                new LinkedHashMap<>(), taskId.toString()));
        assertEquals(1, invokeCount.get());

        // 2. 第二次修改输入 B（quantity=8）提交，外调成功但写库失败留下 IN_PROGRESS
        failLogUpdate.set(true);
        inst.setFormData("{\"quantity\":8}");
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                new LinkedHashMap<>(), taskId.toString()));
        assertEquals(2, invokeCount.get());

        // 3. 改回第一次的输入 A（quantity=5）重提：必须优先检出未确认的 IN_PROGRESS 并抛 409，绝不能复用第一次 SUCCESS 跳过核实
        inst.setFormData("{\"quantity\":5}");
        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        new LinkedHashMap<>(), taskId.toString())));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", ex.getMessageCode());
        assertEquals(2, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_keepsInProgressOnExternalTimeoutAndDoesNotAutoReinvoke() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            throw new org.springframework.web.client.ResourceAccessException(
                    "I/O error on POST request", new java.net.SocketTimeoutException("Read timed out"));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setEventType(src.getEventType());
            copy.setTargetType(src.getTargetType());
            copy.setTargetService(src.getTargetService());
            copy.setHandlerCode(src.getHandlerCode());
            copy.setEndpointCode(src.getEndpointCode());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            persistedLogs.stream().filter(e -> e.getId().equals(src.getId())).findFirst().ifPresent(existing -> {
                existing.setStatus(src.getStatus());
                existing.setErrorMessage(src.getErrorMessage());
                existing.setDurationMs(src.getDurationMs());
            });
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"amount\":100}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_timeout", "APPROVAL", "超时节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-timeout", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String execKey = UUID.randomUUID().toString();

        // 1. 首次调用遇到读超时：日志保留 IN_PROGRESS，直接抛 409 不确定异常
        BusinessException firstEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execKey)));
        assertEquals(409, firstEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", firstEx.getMessageCode());
        assertEquals(1, persistedLogs.size());
        assertEquals("IN_PROGRESS", persistedLogs.getFirst().getStatus());
        assertEquals(1, invokeCount.get());

        // 2. 自动续跑：检测到 IN_PROGRESS，直接抛 409 拦截，绝不再次发送同一事件
        BusinessException secondEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execKey)));
        assertEquals(409, secondEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", secondEx.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_keepsInProgressOnHttp502AndMarksFailedOnConnectionRefused() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger calls502 = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger callsRefused = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-502".equals(req.endpointCode())) {
                calls502.incrementAndGet();
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 502, IntegrationProtocol.REST, 10L, "",
                        Map.of(), "外部接口返回异常状态（HTTP 502）"));
            }
            if (callsRefused.incrementAndGet() == 1) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 0, IntegrationProtocol.REST, 5L, "",
                        Map.of(), "外部 REST 接口连接被拒绝或目标地址不可达"));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("recovered", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setEventType(src.getEventType());
            copy.setTargetType(src.getTargetType());
            copy.setEndpointCode(src.getEndpointCode());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            persistedLogs.stream().filter(e -> e.getId().equals(src.getId())).findFirst().ifPresent(existing -> {
                existing.setStatus(src.getStatus());
                existing.setResponsePayload(src.getResponsePayload());
                existing.setErrorMessage(src.getErrorMessage());
            });
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{}");
        inst.setVariables("{}");

        // 1. HTTP 502 属于网关转发不确定态：必须保留 IN_PROGRESS 且抛 409，自动续跑绝不重调
        WorkflowGraph.WorkflowNode node502 = new WorkflowGraph.WorkflowNode("appr_502", "APPROVAL", "502节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-502", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String exec502 = UUID.randomUUID().toString();
        BusinessException ex502 = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node502, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), exec502)));
        assertEquals(409, ex502.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", ex502.getMessageCode());
        assertEquals("IN_PROGRESS", persistedLogs.getFirst().getStatus());
        assertEquals(1, calls502.get());

        // 2. 连接被拒绝属于请求未送达的确定失败：记为 FAILED，服务恢复后允许自动重试成功
        WorkflowGraph.WorkflowNode nodeRefused = new WorkflowGraph.WorkflowNode("appr_refused", "APPROVAL", "拒连节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-refused", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String execRefused = UUID.randomUUID().toString();
        BusinessException refusedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, nodeRefused, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execRefused)));
        assertEquals("workflow.listener.blocked", refusedEx.getMessageCode());
        assertEquals("FAILED", persistedLogs.getLast().getStatus());

        Map<String, Object> retriedVars = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, nodeRefused, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                new LinkedHashMap<>(), execRefused));
        assertEquals(true, retriedVars.get("recovered"));
        assertEquals(2, callsRefused.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void reconcileInProgressLog_enforcesInstanceDataScopeWhenUserContextPresent() {
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        UUID logId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        UUID otherOrgId = UUID.randomUUID();
        UUID myOrgId = UUID.randomUUID();

        WfListenerLogEntity inProgress = new WfListenerLogEntity();
        inProgress.setId(logId);
        inProgress.setTenantId("t1");
        inProgress.setInstanceId(instId);
        inProgress.setNodeId("appr_scope");
        inProgress.setEventId("evt-scope-1");
        inProgress.setEventType("NODE_COMPLETE");
        inProgress.setTargetType("INTEGRATION");
        inProgress.setEndpointCode("ep-scope");
        inProgress.setStatus("IN_PROGRESS");

        WfInstanceEntity otherDeptInstance = new WfInstanceEntity();
        otherDeptInstance.setId(instId);
        otherDeptInstance.setTenantId("t1");
        otherDeptInstance.setOrgId(otherOrgId);
        otherDeptInstance.setStarterId("other-user");

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inProgress);
        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(otherDeptInstance);

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper,
                instanceMapper, null
        );
        com.cudx.cloud.common.security.UserContext selfOnlyUser = new com.cudx.cloud.common.security.UserContext(
                "u-self", "self-user", "t1",
                java.util.Set.of("USER"),
                java.util.Set.of("workflow:action:reconcile"),
                false,
                myOrgId.toString(),
                "测试部门",
                com.cudx.cloud.common.security.DataScopeType.SELF,
                java.util.Set.of(myOrgId.toString())
        );
        com.cudx.cloud.common.security.UserContextHolder.set(selfOnlyUser);
        try {
            BusinessException forbidden = assertThrows(BusinessException.class, () -> dispatcher.reconcileInProgressLog(
                    "t1", logId,
                    new com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest("SUCCESS", Map.of(), "越权核实")));
            assertEquals(403, forbidden.getCode());
            org.mockito.Mockito.verifyNoInteractions(logService);
        } finally {
            com.cudx.cloud.common.security.UserContextHolder.clear();
        }
    }
}
