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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工作流业务监听器手工重试、排他锁二次校验与截断日志快照重建单元测试。
 */
class WorkflowListenerReplayAndRetryTest extends AbstractWorkflowListenerTestSupport {

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rejectsAlreadySucceededLogWithoutReinvokingTarget() {
        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID logId = UUID.randomUUID();
        WfListenerLogEntity succeededLog = new WfListenerLogEntity();
        succeededLog.setId(logId);
        succeededLog.setTenantId("t1");
        succeededLog.setEventId("evt-ok-1");
        succeededLog.setStatus("SUCCESS");
        succeededLog.setTargetType("INTEGRATION");
        succeededLog.setEndpointCode("ep-1");
        succeededLog.setRequestPayload("{\"eventId\":\"evt-ok-1\"}");
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(succeededLog);

        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.log_already_succeeded", ex.getMessageCode());
        org.mockito.Mockito.verifyNoInteractions(integrationClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_acquiresEventExclusiveLockAndRechecksLatestStatusToPreventConcurrentDoubleInvoke() {
        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID logId = UUID.randomUUID();
        WfListenerLogEntity staleFailedLog = new WfListenerLogEntity();
        staleFailedLog.setId(logId);
        staleFailedLog.setTenantId("t1");
        staleFailedLog.setEventId("evt-race-1");
        staleFailedLog.setStatus("FAILED");
        staleFailedLog.setTargetType("INTEGRATION");
        staleFailedLog.setEndpointCode("ep-race");
        staleFailedLog.setRequestPayload("{\"eventId\":\"evt-race-1\"}");

        WfListenerLogEntity freshSucceededLog = new WfListenerLogEntity();
        freshSucceededLog.setId(logId);
        freshSucceededLog.setTenantId("t1");
        freshSucceededLog.setEventId("evt-race-1");
        freshSucceededLog.setStatus("SUCCESS");
        freshSucceededLog.setTargetType("INTEGRATION");
        freshSucceededLog.setEndpointCode("ep-race");
        freshSucceededLog.setRequestPayload("{\"eventId\":\"evt-race-1\"}");
        freshSucceededLog.setResponsePayload("{\"success\":true,\"variables\":{\"k\":\"v\"}}");

        // 模拟拿锁前读到 FAILED，拿到 eventId 排他锁后重读发现自动续跑已提交 SUCCESS
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(staleFailedLog, freshSucceededLog);

        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.log_already_succeeded", ex.getMessageCode());
        org.mockito.Mockito.verify(logMapper).lockEventExclusive("t1", "evt-race-1");
        org.mockito.Mockito.verifyNoInteractions(integrationClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_allowsReplayingLegacyTruncatedSuccessLogAndUnblocksAutoResume() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);
        String largeValue = "L".repeat(24_000);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 10L, "{}",
                    Map.of("recoveredVar", largeValue), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity updated = inv.getArgument(0);
            persistedLogs.removeIf(e -> e.getId().equals(updated.getId()));
            persistedLogs.add(updated);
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
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv ->
                persistedLogs.isEmpty() ? null : persistedLogs.getFirst());

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_legacy", "APPROVAL", "旧日志节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-legacy", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String executionKey = UUID.randomUUID().toString();

        // 1. 先跑一次生成合法 requestPayload，再将其 responsePayload 模拟改为旧版本截断产物
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                new LinkedHashMap<>(), executionKey));
        assertEquals(1, invokeCount.get());
        WfListenerLogEntity legacyLog = persistedLogs.getFirst();
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"recoveredVar\":\"LLL...(truncated)");

        // 2. 自动续跑遇到旧截断 SUCCESS 日志，保持 fail-closed 报错
        BusinessException corruptedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey)));
        assertEquals("workflow.listener.result_payload_corrupted", corruptedEx.getMessageCode());
        assertEquals(1, invokeCount.get());

        // 3. 运维通过手工重试重放该损坏的旧 SUCCESS 日志，应放行并覆写完整 responsePayload
        WfListenerLogEntity repaired = dispatcher.retryLog("t1", legacyLog.getId());
        assertEquals("SUCCESS", repaired.getStatus());
        assertEquals(1, repaired.getRetryCount());
        assertEquals(2, invokeCount.get());

        // 4. 修复后，自动续跑直接命中完整 SUCCESS 日志恢复变量且不再重复调用外部接口
        Map<String, Object> resumedVars = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                new LinkedHashMap<>(), executionKey));
        assertEquals(largeValue, resumedVars.get("recoveredVar"));
        assertEquals(2, invokeCount.get());

        // 5. 修复后的完好 SUCCESS 日志再次手工重试应被 409 拦截
        BusinessException alreadyOk = assertThrows(BusinessException.class,
                () -> dispatcher.retryLog("t1", legacyLog.getId()));
        assertEquals(409, alreadyOk.getCode());
        assertEquals("workflow.listener.log_already_succeeded", alreadyOk.getMessageCode());
        assertEquals(2, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rebuildsEventFromInstanceAndVersionWhenBothRequestAndResponseWereTruncated() {
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper versionMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);

        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicReference<com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest> lastReq =
                new java.util.concurrent.atomic.AtomicReference<>();
        String largeFormText = "F".repeat(22_000);
        String largeRespVar = "R".repeat(24_000);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            lastReq.set(inv.getArgument(0));
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 10L, "{}",
                    Map.of("recoveredBig", largeRespVar), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity updated = inv.getArgument(0);
            persistedLogs.removeIf(e -> e.getId().equals(updated.getId()));
            persistedLogs.add(updated);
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
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv ->
                persistedLogs.isEmpty() ? null : persistedLogs.getFirst());

        UUID defId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setOrgId(orgId);
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setBizKey("BIZ-TRUNC-01");
        inst.setFlowCode("FLOW-TRUNC");
        inst.setFlowName("双截断恢复流程");
        inst.setFormData("{\"bigField\":\"" + largeFormText + "\"}");
        inst.setVariables("{\"ctxFlag\":\"ok\"}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_both", "APPROVAL", "双截断节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-both", "execMode", "SYNC", "failurePolicy", "BLOCK",
                        "extraParams", Map.of("channel", "erp-sync")
                ))
        ));
        com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity ver = new com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity();
        ver.setId(UUID.randomUUID());
        ver.setTenantId("t1");
        ver.setDefinitionId(defId);
        ver.setVersion(1);
        ver.setGraphJson(objectMapper.writeValueAsString(new WorkflowGraph(List.of(node), List.of())));

        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inst);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper,
                instanceMapper, versionMapper
        );
        String executionKey = UUID.randomUUID().toString();

        // 1. 首次执行后，按旧版 20,000 字符截断规则同时截断 requestPayload 与 responsePayload
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u-op", "运维人", "同意通过",
                new LinkedHashMap<>(Map.of("ctxFlag", "ok")), executionKey));
        assertEquals(1, invokeCount.get());
        WfListenerLogEntity legacyLog = persistedLogs.getFirst();
        legacyLog.setRequestPayload(legacyLog.getRequestPayload().substring(0, 20_000) + "...(truncated)");
        legacyLog.setResponsePayload(legacyLog.getResponsePayload().substring(0, 20_000) + "...(truncated)");

        // 2. 自动续跑保持 fail-closed
        BusinessException corruptedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u-op", "运维人", "同意通过",
                        new LinkedHashMap<>(Map.of("ctxFlag", "ok")), executionKey)));
        assertEquals("workflow.listener.result_payload_corrupted", corruptedEx.getMessageCode());

        // 3. 手工重试应基于实例快照+版本快照+截断前缀重建完整事件，重放成功并写回完整请求与响应
        WfListenerLogEntity repaired = dispatcher.retryLog("t1", legacyLog.getId());
        assertEquals("SUCCESS", repaired.getStatus());
        assertEquals(1, repaired.getRetryCount());
        assertEquals(2, invokeCount.get());
        assertFalse(repaired.getRequestPayload().endsWith("...(truncated)"));
        assertFalse(repaired.getResponsePayload().endsWith("...(truncated)"));

        Map<String, Object> replayedParams = lastReq.get().params();
        assertEquals(largeFormText, replayedParams.get("bigField"));
        assertEquals("erp-sync", replayedParams.get("channel"));
        assertEquals("u-op", replayedParams.get("operatorId"));
        assertEquals("运维人", replayedParams.get("operatorName"));
        assertEquals("同意通过", replayedParams.get("comment"));
        assertEquals("APPROVAL", replayedParams.get("nodeType"));
        assertEquals("BIZ-TRUNC-01", replayedParams.get("bizKey"));

        // 4. 修复后自动续跑恢复完整变量，不再重复调用外部接口
        Map<String, Object> resumedVars = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u-op", "运维人", "同意通过",
                new LinkedHashMap<>(Map.of("ctxFlag", "ok")), executionKey));
        assertEquals(largeRespVar, resumedVars.get("recoveredBig"));
        assertEquals(2, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rebuildsControlledActionReceiptAndMatchesExactSpecIndexForSameEndpointListeners() {
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper versionMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);
        com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper nodeExecMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper.class);
        com.cudx.cloud.workflow.mapper.WfControlledActionMapper actionMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfControlledActionMapper.class);

        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicReference<com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest> lastReq =
                new java.util.concurrent.atomic.AtomicReference<>();
        String largeFormText = "F".repeat(22_000);
        String largeRespVar = "R".repeat(24_000);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            lastReq.set(req);
            Object phase = req.params().get("phase");
            if ("first".equals(phase)) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L, "{}",
                        Map.of("firstToken", "TOK-1"), null));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 10L, "{}",
                    Map.of("secondBig", largeRespVar), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity updated = inv.getArgument(0);
            persistedLogs.removeIf(e -> e.getId().equals(updated.getId()));
            persistedLogs.add(updated);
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
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getId()))
                    .findFirst()
                    .orElse(null);
        });

        UUID defId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        UUID nodeExecId = UUID.randomUUID();
        UUID actionId = UUID.randomUUID();

        // 模拟外层事务回滚后，wf_instance.variables 尚未落库 externalReceiptId / writebackStatus / firstToken
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setBizKey("BIZ-MULTI-01");
        inst.setFlowCode("FLOW-MULTI");
        inst.setFlowName("同接口多监听器恢复流程");
        inst.setFormData("{\"bigField\":\"" + largeFormText + "\"}");
        inst.setVariables("{\"base\":\"yes\"}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_same_ep", "APPROVAL", "受控审批节点", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-shared", "execMode", "SYNC", "failurePolicy", "BLOCK",
                                "extraParams", Map.of("phase", "first")),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-shared", "execMode", "SYNC", "failurePolicy", "BLOCK",
                                "extraParams", Map.of("phase", "second"))
                )
        ));
        com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity ver = new com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity();
        ver.setId(UUID.randomUUID());
        ver.setTenantId("t1");
        ver.setDefinitionId(defId);
        ver.setVersion(1);
        ver.setGraphJson(objectMapper.writeValueAsString(new WorkflowGraph(List.of(node), List.of())));

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity nodeExec = new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        nodeExec.setId(nodeExecId);
        nodeExec.setTenantId("t1");
        nodeExec.setInstanceId(instId);
        nodeExec.setNodeId("appr_same_ep");

        com.cudx.cloud.workflow.entity.WfControlledActionEntity action = new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        action.setId(actionId);
        action.setTenantId("t1");
        action.setInstanceId(instId);
        action.setNodeExecutionId(nodeExecId);
        action.setActionCode("order.modify");
        action.setBizObjectId("ORD-2026-888");
        action.setBizObjectVersion("v3");
        action.setStatus("CONFIRMED");
        action.setExternalReceiptId("EXT-RCPT-999");

        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inst);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);
        when(nodeExecMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(nodeExec));
        when(actionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(action));

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper,
                instanceMapper, versionMapper, nodeExecMapper, actionMapper
        );

        // 1. 首次在内存带着回执执行两个同 endpointCode 监听器，随后按升级前旧版规则（10 段 eventId + 双截断）构造存量日志
        Map<String, Object> runtimeVars = new LinkedHashMap<>();
        runtimeVars.put("base", "yes");
        runtimeVars.put("appr_same_ep", Map.of(
                "actionId", actionId.toString(),
                "externalReceiptId", "EXT-RCPT-999",
                "writebackStatus", "DONE"
        ));
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u-op", "运维人", "",
                runtimeVars, nodeExecId.toString()));
        assertEquals(2, persistedLogs.size());

        String firstLegacyEventId = UUID.nameUUIDFromBytes(String.join("|",
                "t1", instId.toString(), "appr_same_ep", nodeExecId.toString(),
                "NODE_COMPLETE", "INTEGRATION", "", "", "ep-shared", "0").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        String secondLegacyEventId = UUID.nameUUIDFromBytes(String.join("|",
                "t1", instId.toString(), "appr_same_ep", nodeExecId.toString(),
                "NODE_COMPLETE", "INTEGRATION", "", "", "ep-shared", "1").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();

        WfListenerLogEntity firstLog = persistedLogs.get(0);
        WfListenerLogEntity secondLog = persistedLogs.get(1);
        firstLog.setEventId(firstLegacyEventId);
        secondLog.setEventId(secondLegacyEventId);
        String secondEventId = secondLog.getEventId();
        firstLog.setRequestPayload(firstLog.getRequestPayload().substring(0, 20_000) + "...(truncated)");
        firstLog.setResponsePayload("{\"success\":true,\"variables\":{\"firstToken\":\"TOK...(truncated)");
        secondLog.setRequestPayload(secondLog.getRequestPayload().substring(0, 20_000) + "...(truncated)");
        secondLog.setResponsePayload(secondLog.getResponsePayload().substring(0, 20_000) + "...(truncated)");

        // 2. 前序第一条日志已损坏时，尝试先重放第二条日志必须按 fail-closed 拦截，防止带着缺失变量污染缓存
        BusinessException outOfOrderEx = assertThrows(BusinessException.class,
                () -> dispatcher.retryLog("t1", secondLog.getId()));
        assertEquals("workflow.listener.result_payload_corrupted", outOfOrderEx.getMessageCode());

        // 3. 先按序修复第一条日志，再手工重放第二条截断日志：
        //    必须命中 phase=second、带回原始 externalReceiptId / writebackStatus、两处 businessWriteback 与前序 firstToken
        WfListenerLogEntity repairedFirst = dispatcher.retryLog("t1", firstLog.getId());
        assertEquals("SUCCESS", repairedFirst.getStatus());

        WfListenerLogEntity repaired = dispatcher.retryLog("t1", secondLog.getId());
        assertEquals("SUCCESS", repaired.getStatus());
        assertEquals(secondEventId, lastReq.get().params().get("eventId"));
        assertEquals("second", lastReq.get().params().get("phase"));

        Map<String, Object> replayedVars = (Map<String, Object>) lastReq.get().params().get("variables");
        assertEquals("TOK-1", replayedVars.get("firstToken"));
        assertEquals("EXT-RCPT-999", replayedVars.get("lastExternalReceiptId"));
        assertEquals("CONFIRMED_EFFECTIVE", replayedVars.get("lastBusinessWritebackStatus"));
        Map<String, Object> instWritebacks = (Map<String, Object>) replayedVars.get("businessWriteback");
        org.junit.jupiter.api.Assertions.assertNotNull(instWritebacks);
        Map<String, Object> instOrdWb = (Map<String, Object>) instWritebacks.get("ORD-2026-888");
        org.junit.jupiter.api.Assertions.assertNotNull(instOrdWb);
        assertEquals("EXT-RCPT-999", instOrdWb.get("externalReceiptId"));
        assertEquals("CONFIRMED_EFFECTIVE", instOrdWb.get("businessStatus"));

        Map<String, Object> nodeOutput = (Map<String, Object>) replayedVars.get("appr_same_ep");
        org.junit.jupiter.api.Assertions.assertNotNull(nodeOutput);
        assertEquals(actionId.toString(), nodeOutput.get("actionId"));
        assertEquals("EXT-RCPT-999", nodeOutput.get("externalReceiptId"));
        assertEquals("DONE", nodeOutput.get("writebackStatus"));
        Map<String, Object> nodeWb = (Map<String, Object>) nodeOutput.get("businessWriteback");
        org.junit.jupiter.api.Assertions.assertNotNull(nodeWb);
        assertEquals("ORD-2026-888", nodeWb.get("bizObjectId"));
        assertEquals("CONFIRMED_EFFECTIVE", nodeWb.get("businessStatus"));

        // 3. 若日志 eventId 无法反定位到唯一 specIndex 且同接口多监听器配置存在差异，必须 fail-closed 拒绝重放
        WfListenerLogEntity ambiguousLog = new WfListenerLogEntity();
        ambiguousLog.setId(UUID.randomUUID());
        ambiguousLog.setTenantId("t1");
        ambiguousLog.setInstanceId(instId);
        ambiguousLog.setNodeId("appr_same_ep");
        ambiguousLog.setEventId("random-non-deterministic-event-id");
        ambiguousLog.setEventType("NODE_COMPLETE");
        ambiguousLog.setTargetType("INTEGRATION");
        ambiguousLog.setEndpointCode("ep-shared");
        ambiguousLog.setStatus("FAILED");
        ambiguousLog.setRequestPayload("{\"eventId\":\"random-non-deterministic-event-id\",\"formData\":\"...(truncated)");
        persistedLogs.add(ambiguousLog);

        BusinessException ambiguousEx = assertThrows(BusinessException.class,
                () -> dispatcher.retryLog("t1", ambiguousLog.getId()));
        assertEquals("workflow.listener.payload_parse_failed", ambiguousEx.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rejectsLegacyFailedLogAfterAutoResumeSucceededWithNewEventId() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        UUID instId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID failedLogId = UUID.randomUUID();

        WfListenerLogEntity oldFailed = new WfListenerLogEntity();
        oldFailed.setId(failedLogId);
        oldFailed.setTenantId("t1");
        oldFailed.setInstanceId(instId);
        oldFailed.setNodeId("appr_1");
        oldFailed.setEventId("legacy-event-id-old");
        oldFailed.setEventType("TASK_APPROVED");
        oldFailed.setTargetType("INTEGRATION");
        oldFailed.setEndpointCode("ep-sync");
        oldFailed.setExecMode("SYNC");
        oldFailed.setStatus("FAILED");
        oldFailed.setRequestPayload("{\"eventId\":\"legacy-event-id-old\",\"taskId\":\"" + taskId + "\"}");
        persistedLogs.add(oldFailed);

        WfListenerLogEntity newSucceeded = new WfListenerLogEntity();
        newSucceeded.setId(UUID.randomUUID());
        newSucceeded.setTenantId("t1");
        newSucceeded.setInstanceId(instId);
        newSucceeded.setNodeId("appr_1");
        newSucceeded.setEventId("new-event-id-with-digest");
        newSucceeded.setEventType("TASK_APPROVED");
        newSucceeded.setTargetType("INTEGRATION");
        newSucceeded.setEndpointCode("ep-sync");
        newSucceeded.setExecMode("SYNC");
        newSucceeded.setStatus("SUCCESS");
        newSucceeded.setRequestPayload("{\"eventId\":\"new-event-id-with-digest\",\"taskId\":\"" + taskId + "\"}");
        newSucceeded.setResponsePayload("{\"success\":true,\"variables\":{}}");
        persistedLogs.add(newSucceeded);

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(oldFailed);
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            if (values.contains("legacy-event-id-old")) {
                return List.of();
            }
            return persistedLogs.stream().filter(e -> values.contains(e.getStatus())).toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", failedLogId));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.log_already_succeeded", ex.getMessageCode());
        org.mockito.Mockito.verifyNoInteractions(integrationClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_allowsRetryingSecondFailedListenerSharingSameEndpointWithFirstSucceeded() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        UUID instId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID secondFailedId = UUID.randomUUID();

        WfListenerLogEntity firstSucceeded = new WfListenerLogEntity();
        firstSucceeded.setId(UUID.randomUUID());
        firstSucceeded.setTenantId("t1");
        firstSucceeded.setInstanceId(instId);
        firstSucceeded.setNodeId("appr_dual");
        firstSucceeded.setEventId("evt-spec-0");
        firstSucceeded.setEventType("TASK_APPROVED");
        firstSucceeded.setTargetType("INTEGRATION");
        firstSucceeded.setEndpointCode("ep-shared");
        firstSucceeded.setExecMode("SYNC");
        firstSucceeded.setStatus("SUCCESS");
        firstSucceeded.setRequestPayload(
                "{\"eventId\":\"evt-spec-0\",\"eventType\":\"TASK_APPROVED\",\"taskId\":\"" + taskId + "\","
                        + "\"extraParams\":{\"phase\":\"first\"}}");
        firstSucceeded.setResponsePayload("{\"success\":true,\"variables\":{}}");
        persistedLogs.add(firstSucceeded);

        WfListenerLogEntity secondFailed = new WfListenerLogEntity();
        secondFailed.setId(secondFailedId);
        secondFailed.setTenantId("t1");
        secondFailed.setInstanceId(instId);
        secondFailed.setNodeId("appr_dual");
        secondFailed.setEventId("evt-spec-1");
        secondFailed.setEventType("TASK_APPROVED");
        secondFailed.setTargetType("INTEGRATION");
        secondFailed.setEndpointCode("ep-shared");
        secondFailed.setExecMode("SYNC");
        secondFailed.setStatus("FAILED");
        secondFailed.setRequestPayload(
                "{\"eventId\":\"evt-spec-1\",\"eventType\":\"TASK_APPROVED\",\"taskId\":\"" + taskId + "\","
                        + "\"extraParams\":{\"phase\":\"second\"}}");
        persistedLogs.add(secondFailed);

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(secondFailed);
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            if (values.contains("evt-spec-1")) {
                return List.of();
            }
            return persistedLogs.stream().filter(e -> values.contains(e.getStatus())).toList();
        });
        when(integrationClient.invoke(any())).thenReturn(R.ok(new IntegrationInvokeResponse(
                UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L, "{}",
                Map.of("phaseSecondDone", true), null)));

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfListenerLogEntity retried = dispatcher.retryLog("t1", secondFailedId);
        assertEquals("SUCCESS", retried.getStatus());
        assertEquals(1, retried.getRetryCount());
        org.mockito.Mockito.verify(integrationClient).invoke(any());
    }
}
