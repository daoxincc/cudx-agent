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
import static org.mockito.Mockito.when;

/**
 * 工作流业务监听器确定性幂等、三段输入指纹演化与跨版本兼容单元测试。
 */
class WorkflowListenerIdempotencyTest extends AbstractWorkflowListenerTestSupport {

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_skipsAlreadySucceededSyncListenerOnRetryAndReusesDeterministicEventId() {
        List<WfListenerLogEntity> persistedLogs = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));

        // 模拟 wf_listener_log 查询：按 eventId 返回 status=SUCCESS 的记录
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> params = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(l -> params.contains(l.getStatus()) && params.contains(l.getEventId()))
                    .toList();
        });

        List<String> firstEventIds = new java.util.ArrayList<>();
        List<String> secondEventIds = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger secondAttempt = new java.util.concurrent.atomic.AtomicInteger(0);
        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            String ep = req.endpointCode();
            String eventId = String.valueOf(req.params().get("eventId"));
            if ("ep-first".equals(ep)) {
                firstEventIds.add(eventId);
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L,
                        "{\"fromFirst\":\"ok-1\"}", Map.of("fromFirst", "ok-1"), null
                ));
            }
            secondEventIds.add(eventId);
            if (secondAttempt.incrementAndGet() == 1) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 500, IntegrationProtocol.REST, 8L,
                        "", Map.of(), "第二监听器临时失败"
                ));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L,
                    "{\"fromSecond\":\"ok-2\"}", Map.of("fromSecond", "ok-2"), null
            ));
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setBizKey("BIZ-IDEMPOTENT");
        inst.setFlowCode("FLOW-1");
        inst.setFlowName("测试流程");
        inst.setFormData("{}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_action", "APPROVAL", "受控节点", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-first", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-second", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        String executionKey = UUID.randomUUID().toString();

        // 第一次执行：ep-first 成功并独立事务落库 SUCCESS，ep-second 以 BLOCK 失败抛出 BusinessException
        assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey)));
        assertEquals(1, firstEventIds.size());
        assertEquals(1, secondEventIds.size());

        // 第二次重试（相同 executionKey）：ep-first 必须跳过不再重复调用，且回写变量 fromFirst 仍被恢复；
        // ep-second 使用相同 eventId 重试并成功
        Map<String, Object> retryVars = new LinkedHashMap<>();
        Map<String, Object> writeBack = dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        retryVars, executionKey));

        assertEquals(1, firstEventIds.size(), "已成功的第一个监听器在重试时绝不应被重复调用");
        assertEquals(2, secondEventIds.size(), "失败的第二个监听器应重试执行");
        assertEquals(secondEventIds.get(0), secondEventIds.get(1), "第二个监听器重试必须复用相同的确定性 eventId");
        assertEquals("ok-1", writeBack.get("fromFirst"), "跳过第一个监听器时必须恢复其已回写变量");
        assertEquals("ok-2", writeBack.get("fromSecond"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_preservesLargeVariableOnRetryAndFailClosesOnCorruptedLog() {
        List<WfListenerLogEntity> persistedLogs = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));

        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> params = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(l -> params.contains(l.getStatus()) && params.contains(l.getEventId()))
                    .toList();
        });

        String largeValue = "X".repeat(24000);
        java.util.concurrent.atomic.AtomicInteger firstCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger secondCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-large".equals(req.endpointCode())) {
                firstCalls.incrementAndGet();
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L,
                        "{}", Map.of("largeVar", largeValue), null
                ));
            }
            if (secondCalls.incrementAndGet() == 1) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 500, IntegrationProtocol.REST, 8L,
                        "", Map.of(), "第二监听器阻断"
                ));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L,
                    "{}", Map.of("secondOk", true), null
            ));
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_large", "APPROVAL", "大变量节点", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-large", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-block", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        String executionKey = UUID.randomUUID().toString();

        // 1. 首次执行：24,000 字符大变量必须完整落库不被截断，第二监听器阻断
        assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey)));

        // 2. 重试：跳过第一监听器，24,000 字符变量完整恢复不丢失
        Map<String, Object> retryResult = dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey));
        assertEquals(1, firstCalls.get());
        assertEquals(largeValue, retryResult.get("largeVar"));
        assertEquals(true, retryResult.get("secondOk"));

        // 3. 若历史成功日志响应载荷已损坏（如截断的非法 JSON），按 fail-closed 报错而非静默丢变量
        persistedLogs.getFirst().setResponsePayload("{\"success\":true,\"variables\":{\"largeVar\":\"XXX...(truncated)");
        BusinessException corruptedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey)));
        assertEquals("workflow.listener.result_payload_corrupted", corruptedEx.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_reinvokesSyncValidationListenerWithNewEventIdWhenFormDataChangesOnSameTaskResubmit() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.List<Object> observedQuantities = new java.util.ArrayList<>();
        java.util.List<String> observedQtyEventIds = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicBoolean secondBlockerEnabled = new java.util.concurrent.atomic.AtomicBoolean(true);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-qty-check".equals(req.endpointCode())) {
                Object qty = req.params().get("quantity");
                observedQuantities.add(qty);
                observedQtyEventIds.add(String.valueOf(req.params().get("eventId")));
                int qtyVal = qty instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(qty));
                if (qtyVal > 10) {
                    return R.ok(new IntegrationInvokeResponse(
                            UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                            Map.of(), "数量超限：" + qtyVal));
                }
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                        Map.of("qtyChecked", qtyVal), null));
            }
            if (secondBlockerEnabled.get()) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                        Map.of(), "后续预算校验拦截"));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("budgetOk", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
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
        inst.setFormData("{\"quantity\":5,\"note\":\"ok\"}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_qty", "APPROVAL", "数量审批", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                                "endpointCode", "ep-qty-check", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                                "endpointCode", "ep-budget-check", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        UUID sameTaskId = UUID.randomUUID();

        // 1. 首次提交 quantity=5：数量校验通过并落库 SUCCESS，后续预算校验拦截回滚
        BusinessException firstEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, sameTaskId, "u1", "审批人", "同意",
                        new LinkedHashMap<>(), sameTaskId.toString())));
        assertEquals("workflow.listener.blocked", firstEx.getMessageCode());
        assertEquals(List.of(5), observedQuantities);

        // 2. 解除后续拦截，但将同一待办的表单改为 quantity=99 重提：
        //    必须生成新的 eventId 并重新调用数量校验监听器拦截，绝不能复用 quantity=5 的成功日志
        secondBlockerEnabled.set(false);
        inst.setFormData("{\"quantity\":99,\"note\":\"ok\"}");
        BusinessException modifiedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, sameTaskId, "u1", "审批人", "同意",
                        new LinkedHashMap<>(), sameTaskId.toString())));
        assertEquals("workflow.listener.blocked", modifiedEx.getMessageCode());
        assertEquals(List.of(5, 99), observedQuantities);
        assertEquals(2, observedQtyEventIds.size());
        org.junit.jupiter.api.Assertions.assertNotEquals(observedQtyEventIds.get(0), observedQtyEventIds.get(1));

        // 3. 若将表单改回 quantity=5（即使 JSON 键序不同），同一待办原样重试应复用原 SUCCESS 结果不重复调用
        inst.setFormData("{\"note\":\"ok\",\"quantity\":5}");
        Map<String, Object> reused = dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, sameTaskId, "u1", "审批人", "同意",
                        new LinkedHashMap<>(), sameTaskId.toString()));
        assertEquals(List.of(5, 99), observedQuantities);
        assertEquals(5, reused.get("qtyChecked"));
        assertEquals(true, reused.get("budgetOk"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_reusesLegacyPreUpgradeSucceededLogWhenInputUnchangedAndRejectsReuseWhenFormChanged() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            Object qty = req.params().get("quantity");
            int qtyVal = qty instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(qty));
            if (qtyVal > 10) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                        Map.of(), "数量超限：" + qtyVal));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("reinvoked", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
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
        UUID instId = UUID.randomUUID();
        UUID nodeExecId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_upgrade", "APPROVAL", "升级续跑节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-upgrade", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));

        // 构造升级前旧版 10 段确定性 eventId（不含输入指纹）的 SUCCESS 日志
        String legacySeed = String.join("|",
                "t1", instId.toString(), "appr_upgrade", nodeExecId.toString(),
                "NODE_COMPLETE", "INTEGRATION", "", "", "ep-upgrade", "0");
        String legacyEventId = UUID.nameUUIDFromBytes(legacySeed.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();

        WfListenerLogEntity legacyLog = new WfListenerLogEntity();
        legacyLog.setId(UUID.randomUUID());
        legacyLog.setTenantId("t1");
        legacyLog.setInstanceId(instId);
        legacyLog.setNodeId("appr_upgrade");
        legacyLog.setEventId(legacyEventId);
        legacyLog.setEventType("NODE_COMPLETE");
        legacyLog.setTargetType("INTEGRATION");
        legacyLog.setEndpointCode("ep-upgrade");
        legacyLog.setStatus("SUCCESS");
        legacyLog.setRequestPayload("{\"eventId\":\"" + legacyEventId + "\",\"comment\":\"\",\"formData\":{\"quantity\":5}}");
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromLegacy\":\"ok\"}}");
        persistedLogs.add(legacyLog);

        // 1. 升级后表单未变自动续跑：必须命中旧格式 SUCCESS 日志并恢复变量，绝不重复调用外部接口
        Map<String, Object> resumed = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                new LinkedHashMap<>(), nodeExecId.toString()));
        assertEquals(0, invokeCount.get());
        assertEquals("ok", resumed.get("fromLegacy"));
        assertEquals(1, persistedLogs.size());

        // 2. 若旧格式日志的响应载荷已截断损坏：自动续跑仍必须 fail-closed 阻断，绝不能绕过旧日志直接用新 eventId 重调
        legacyLog.setRequestPayload("{\"eventId\":\"" + legacyEventId + "\",\"formData\":{\"quantity\":\"...(truncated)");
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromLegacy\":\"ok...(truncated)");
        BusinessException corruptedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), nodeExecId.toString())));
        assertEquals("workflow.listener.result_payload_corrupted", corruptedEx.getMessageCode());
        assertEquals(0, invokeCount.get());

        // 3. 恢复完好旧日志，若升级后表单被修改为 quantity=99：不能复用旧日志，必须以新 eventId 重新调用并拦截
        legacyLog.setRequestPayload("{\"eventId\":\"" + legacyEventId + "\",\"comment\":\"\",\"formData\":{\"quantity\":5}}");
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromLegacy\":\"ok\"}}");
        inst.setFormData("{\"quantity\":99}");
        BusinessException blockedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), nodeExecId.toString())));
        assertEquals("workflow.listener.blocked", blockedEx.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_reinvokesSyncValidationListenerWhenParallelBranchUpdatesVariables() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger qtyCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicBoolean secondBlocker = new java.util.concurrent.atomic.AtomicBoolean(true);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-quota-check".equals(req.endpointCode())) {
                qtyCalls.incrementAndGet();
                Map<String, Object> vars = (Map<String, Object>) req.params().get("variables");
                int quota = ((Number) vars.get("quota")).intValue();
                int qty = ((Number) req.params().get("quantity")).intValue();
                if (qty > quota) {
                    return R.ok(new IntegrationInvokeResponse(
                            UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                            Map.of(), "超出可用额度：" + qty + " > " + quota));
                }
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                        Map.of("quotaPassed", true), null));
            }
            if (secondBlocker.get()) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                        Map.of(), "后置监听器阻断"));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("done", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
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
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_quota", "APPROVAL", "额度审批", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                                "endpointCode", "ep-quota-check", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                                "endpointCode", "ep-post-check", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        UUID taskId = UUID.randomUUID();

        // 1. 首次提交：quota=10, quantity=5 -> 第一监听器通过，第二监听器拦截
        Map<String, Object> vars1 = new LinkedHashMap<>();
        vars1.put("quota", 10);
        vars1.put("businessWriteback", Map.of("ORD-1", Map.of("writebackAt", "2026-12-30T10:00:00+08:00")));
        assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        vars1, taskId.toString())));
        assertEquals(1, qtyCalls.get());

        // 2. 仅 writebackAt 时间戳变化、quota 仍为 10：解除后置阻断后应命中缓存不重复调用
        secondBlocker.set(false);
        Map<String, Object> varsSameQuota = new LinkedHashMap<>();
        varsSameQuota.put("quota", 10);
        varsSameQuota.put("businessWriteback", Map.of("ORD-1", Map.of("writebackAt", "2026-12-30T10:05:00+08:00")));
        Map<String, Object> reused = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                varsSameQuota, taskId.toString()));
        assertEquals(1, qtyCalls.get());
        assertEquals(true, reused.get("quotaPassed"));

        // 3. 并行分支将 quota 从 10 降为 2：原审批重试绝不能复用旧校验，必须重新调用并拦截
        Map<String, Object> varsLowerQuota = new LinkedHashMap<>();
        varsLowerQuota.put("quota", 2);
        BusinessException blocked = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        varsLowerQuota, taskId.toString())));
        assertEquals("workflow.listener.blocked", blocked.getMessageCode());
        assertEquals(2, qtyCalls.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_doesNotReuseTruncatedLegacyTaskApprovedLogWhenVariablesChanged() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            Map<String, Object> vars = (Map<String, Object>) req.params().get("variables");
            int quota = ((Number) vars.get("quota")).intValue();
            int qty = ((Number) req.params().get("quantity")).intValue();
            if (qty > quota) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                        Map.of(), "超出可用额度"));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("reinvoked", true), null));
        });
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
        UUID instId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        String bigNote = "N".repeat(22_000);
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setBizKey("BIZ-1");
        inst.setFlowCode("FLOW-1");
        inst.setFlowName("流程1");
        inst.setFormData("{\"quantity\":5,\"note\":\"" + bigNote + "\"}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_legacy_task", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "ep-task", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String legacySeed = String.join("|",
                "t1", instId.toString(), "appr_legacy_task", taskId.toString(),
                "TASK_APPROVED", "INTEGRATION", "", "", "ep-task", "0");
        String legacyEventId = UUID.nameUUIDFromBytes(legacySeed.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();

        // 构造旧版在 variables 之前就被截断的 requestPayload（长度 20,000 + ...(truncated)）与完好响应
        Map<String, Object> orderedForm = new LinkedHashMap<>();
        orderedForm.put("quantity", 5);
        orderedForm.put("note", bigNote);
        com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent fullLegacyEvent =
                new com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent(
                        legacyEventId, "TASK_APPROVED", "t1", "", instId.toString(),
                        "BIZ-1", "FLOW-1", "流程1", "appr_legacy_task", "审批", "APPROVAL",
                        taskId.toString(), "u1", "审批人", "同意",
                        orderedForm, Map.of("quota", 10), Map.of()
                );
        String fullJson = objectMapper.writeValueAsString(fullLegacyEvent);
        WfListenerLogEntity legacyLog = new WfListenerLogEntity();
        legacyLog.setId(UUID.randomUUID());
        legacyLog.setTenantId("t1");
        legacyLog.setInstanceId(instId);
        legacyLog.setNodeId("appr_legacy_task");
        legacyLog.setEventId(legacyEventId);
        legacyLog.setEventType("TASK_APPROVED");
        legacyLog.setTargetType("INTEGRATION");
        legacyLog.setEndpointCode("ep-task");
        legacyLog.setStatus("SUCCESS");
        legacyLog.setRequestPayload(fullJson.substring(0, 20_000) + "...(truncated)");
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromLegacyTask\":\"yes\"}}");
        persistedLogs.add(legacyLog);

        // 并行分支将额度从 10 降到 2 后重提：旧请求因截断丢失了 variables，绝不能仅凭前缀复用过期校验，必须重新调用并拦截
        Map<String, Object> updatedVars = new LinkedHashMap<>();
        updatedVars.put("quota", 2);
        BusinessException blocked = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        updatedVars, taskId.toString())));
        assertEquals("workflow.listener.blocked", blocked.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_reusesPreviousTwoPartDigestSucceededLogAfterUpgrade() throws Exception {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("reinvoked", true), null));
        });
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
        UUID instId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_upgrade", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "ep-upgrade", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));

        // 模拟上一版「表单 + 审批意见」两段指纹生成的 SUCCESS 日志
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        String twoPartDigest = java.util.HexFormat.of().formatHex(
                md.digest("{\"quantity\":5}\n同意".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String twoPartSeed = String.join("|",
                "t1", instId.toString(), "appr_upgrade", taskId.toString(),
                "TASK_APPROVED", "INTEGRATION", "", "", "ep-upgrade", "0", twoPartDigest);
        String twoPartEventId = UUID.nameUUIDFromBytes(
                twoPartSeed.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();

        WfListenerLogEntity prevLog = new WfListenerLogEntity();
        prevLog.setId(UUID.randomUUID());
        prevLog.setTenantId("t1");
        prevLog.setInstanceId(instId);
        prevLog.setNodeId("appr_upgrade");
        prevLog.setEventId(twoPartEventId);
        prevLog.setEventType("TASK_APPROVED");
        prevLog.setTargetType("INTEGRATION");
        prevLog.setEndpointCode("ep-upgrade");
        prevLog.setStatus("SUCCESS");
        prevLog.setRequestPayload(
                "{\"eventId\":\"" + twoPartEventId + "\",\"comment\":\"同意\","
                        + "\"formData\":{\"quantity\":5},\"variables\":{\"quota\":10}}");
        prevLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromTwoPart\":\"ok\"}}");
        persistedLogs.add(prevLog);

        // 1. 升级后表单、变量与意见均未变：命中上一版两段指纹 SUCCESS 日志，绝不重复外调
        Map<String, Object> sameVars = new LinkedHashMap<>();
        sameVars.put("quota", 10);
        Map<String, Object> reused = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                sameVars, taskId.toString()));
        assertEquals(0, invokeCount.get());
        assertEquals("ok", reused.get("fromTwoPart"));

        // 2. 变量变更后（quota 变为 2）：不能复用上一版日志，必须重新外调
        Map<String, Object> changedVars = new LinkedHashMap<>();
        changedVars.put("quota", 2);
        Map<String, Object> reinvoked = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                changedVars, taskId.toString()));
        assertEquals(1, invokeCount.get());
        assertEquals(true, reinvoked.get("reinvoked"));
    }
}
