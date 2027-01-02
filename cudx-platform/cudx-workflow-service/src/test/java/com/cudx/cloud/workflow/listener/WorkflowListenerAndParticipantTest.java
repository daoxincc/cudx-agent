package com.cudx.cloud.workflow.listener;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerHandlerMeta;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerMetadataPostProcessor;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import tools.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工作流业务监听器基础派发、服务发现、防伪造参数与参与者解析单元测试。
 */
class WorkflowListenerAndParticipantTest extends AbstractWorkflowListenerTestSupport {

    @Test
    void shouldDispatchServiceAndIntegrationListenersSyncAsyncAndBlockOnFailure() throws Exception {
        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );

        assertTrue(dispatcher.dispatch(null).isEmpty());

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setOrgId(UUID.randomUUID());
        inst.setBizKey("BIZ-1");
        inst.setFlowCode("LEAVE");
        inst.setFlowName("请假流程");
        inst.setFormData("{\"days\":3}");
        inst.setVariables("{\"origin\":\"web\"}");

        // 1. 同步内部服务成功回写变量 + 同步外部集成成功 + 异步监听器
        CountDownLatch asyncLatch = new CountDownLatch(1);
        doAnswer(inv -> {
            WfListenerLogEntity entity = inv.getArgument(0);
            if ("ASYNC".equals(entity.getExecMode())) {
                asyncLatch.countDown();
            }
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));

        when(integrationClient.invoke(any())).thenReturn(R.ok(
                new IntegrationInvokeResponse(UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 12L, "{}", Map.of("erpOrderId", "ERP-99"), "")
        ));

        Map<String, Object> nodeConfig = Map.of("listeners", List.of(
                Map.of("enabled", false, "eventType", "NODE_ENTER", "targetType", "SERVICE"),
                Map.of("enabled", true, "eventType", "NODE_ENTER", "targetType", "SERVICE",
                        "targetService", "order-service", "handlerCode", "orderCheck",
                        "execMode", "SYNC", "failurePolicy", "BLOCK", "extraParams", "{\"k\":\"v\"}"),
                Map.of("enabled", true, "eventType", "NODE_ENTER", "targetType", "INTEGRATION",
                        "endpointCode", "erp-create", "execMode", "SYNC", "failurePolicy", "IGNORE"),
                Map.of("enabled", true, "eventType", "NODE_ENTER", "targetType", "SERVICE",
                        "targetService", "order-service", "handlerCode", "asyncNotify",
                        "execMode", "ASYNC", "failurePolicy", "IGNORE")
        ));
        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("n1", "APPROVAL", "审批", Map.of(), nodeConfig);
        Map<String, Object> vars = new LinkedHashMap<>();

        Map<String, Object> writeBack = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_ENTER, UUID.randomUUID(), "u1", "张三", "ok", vars
        ));
        assertEquals(2, writeBack.get("approvedLevel"));
        assertEquals("ERP-99", writeBack.get("erpOrderId"));
        assertTrue(asyncLatch.await(3, TimeUnit.SECONDS));

        // 2. 同步 BLOCK 失败应抛出 BusinessException
        WorkflowGraph.WorkflowNode blockNode = new WorkflowGraph.WorkflowNode("n2", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "SERVICE",
                        "targetService", "order-service", "handlerCode", "blockHandler",
                        "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        BusinessException blocked = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, blockNode, WorkflowListenerEventType.TASK_APPROVED, null, "u1", "张三", "", vars
                )));
        assertTrue(blocked.getMessage().contains("预算不足"));

        // 3. 缺少配置参数 / 错误码 / 外部接口失败在 IGNORE 策略下不抛异常
        when(integrationClient.invoke(any())).thenReturn(R.ok(
                new IntegrationInvokeResponse(UUID.randomUUID(), false, 502, IntegrationProtocol.REST, 5L, "", Map.of(), "网关超时")
        ));
        WorkflowGraph.WorkflowNode ignoreNode = new WorkflowGraph.WorkflowNode("n3", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "SERVICE",
                                "targetService", "", "handlerCode", "", "execMode", "SYNC", "failurePolicy", "IGNORE"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "SERVICE",
                                "targetService", "order-service", "handlerCode", "errCodeHandler",
                                "execMode", "SYNC", "failurePolicy", "IGNORE"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "erp-fail", "execMode", "SYNC", "failurePolicy", "IGNORE"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "", "execMode", "SYNC", "failurePolicy", "IGNORE")
                )
        ));
        assertTrue(dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, ignoreNode, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "", vars
        )).isEmpty());
    }

    @Test
    void shouldDiscoverServicesHandlersIntegrationEndpointsAndRetryLogs() {
        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );

        ServiceInstance enabledInst = mock(ServiceInstance.class);
        when(enabledInst.getMetadata()).thenReturn(Map.of(WorkflowListenerMetadataPostProcessor.LISTENER_METADATA_KEY, "true"));
        ServiceInstance disabledInst = mock(ServiceInstance.class);
        when(disabledInst.getMetadata()).thenReturn(Map.of());

        when(discoveryClient.getServices()).thenReturn(List.of("cudx-gateway", "order-service", "plain-service"));
        when(discoveryClient.getInstances("order-service")).thenReturn(List.of(enabledInst));
        when(discoveryClient.getInstances("plain-service")).thenReturn(List.of(disabledInst));

        assertEquals(List.of("order-service"), dispatcher.listRegisteredServices());

        List<WorkflowListenerHandlerMeta> handlers = dispatcher.listServiceHandlers("order-service");
        assertEquals(1, handlers.size());
        assertEquals("orderCheck", handlers.getFirst().code());
        assertTrue(dispatcher.listServiceHandlers("plain-service").isEmpty());
        assertTrue(dispatcher.listServiceHandlers(" ").isEmpty());

        IntegrationEndpointSummary ep = mock(IntegrationEndpointSummary.class);
        when(integrationClient.listEnabledEndpoints("t1")).thenReturn(R.ok(List.of(ep)));
        assertEquals(1, dispatcher.listIntegrationEndpoints("t1").size());

        UUID instanceId = UUID.randomUUID();
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        assertTrue(dispatcher.listLogsByInstance("t1", instanceId).isEmpty());

        // 重试日志不存在抛 404
        UUID logId = UUID.randomUUID();
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));

        // 重试日志成功更新重试次数与状态
        WfListenerLogEntity oldLog = new WfListenerLogEntity();
        oldLog.setId(logId);
        oldLog.setTenantId("t1");
        oldLog.setEventType("NODE_ENTER");
        oldLog.setTargetType("SERVICE");
        oldLog.setTargetService("order-service");
        oldLog.setHandlerCode("orderCheck");
        oldLog.setRetryCount(1);
        oldLog.setRequestPayload("{\"eventId\":\"e1\",\"eventType\":\"NODE_ENTER\",\"tenantId\":\"t1\",\"instanceId\":\"" + instanceId + "\"}");
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(oldLog);

        WfListenerLogEntity retried = dispatcher.retryLog("t1", logId);
        assertEquals(2, retried.getRetryCount());
        assertEquals("SUCCESS", retried.getStatus());
        verify(logService, atLeastOnce()).updateInNewTransaction(oldLog);

        // 直接覆盖 WorkflowListenerLogService 两个方法
        WorkflowListenerLogService realLogService = new WorkflowListenerLogService(logMapper);
        realLogService.saveInNewTransaction(oldLog);
        realLogService.updateInNewTransaction(oldLog);
        verify(logMapper).insert(oldLog);
        verify(logMapper).update(any());
    }

    @Test
    void shouldResolveParticipantsWithMixedTargetsLegacyAndFallback() {
        WorkflowParticipantResolver resolver = new WorkflowParticipantResolver(loopbackBuilder(), objectMapper);

        assertTrue(resolver.resolve(null, Map.of(), WorkflowParticipantResolver.TargetKeys.APPROVAL).isEmpty());
        assertTrue(resolver.resolveUserDisplayNames("t1", List.of()).isEmpty());

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setTenantId("t1");
        inst.setStarterId("starter-1");
        inst.setStarterName("发起人");
        inst.setOrgId(UUID.randomUUID());
        inst.setFormData("{\"approver\":\"u9,u10\",\"coSigners\":[\"u11\"]}");

        // 1. 混合配置：USER + ROLE + ORG(MEMBERS/LEADER) + STARTER + FORM_USER
        Map<String, Object> mixedCfg = Map.of("assignees", List.of(
                Map.of("type", "USER", "id", "u1", "name", "张三"),
                Map.of("type", "ROLE", "id", "ROLE_FINANCE"),
                Map.of("type", "ORG", "id", "org-1", "extra", Map.of("orgMode", "MEMBERS")),
                Map.of("type", "ORG", "id", "org-2", "extra", Map.of("orgMode", "LEADER")),
                Map.of("type", "STARTER", "id", "SELF", "extra", Map.of("level", 2, "escalateIfStarter", true)),
                Map.of("type", "FORM_USER", "id", "approver"),
                Map.of("type", "FORM_USER", "id", "coSigners")
        ));
        List<WorkflowParticipantResolver.ResolvedParticipant> resolved =
                resolver.resolve(inst, mixedCfg, WorkflowParticipantResolver.TargetKeys.APPROVAL);
        assertEquals(2, resolved.size());
        assertEquals("张三", resolved.get(0).displayName());
        assertEquals("lisi", resolved.get(1).displayName());

        // 2. 兼容旧版 assigneeIds + 下游失败降级为直接用户兜底
        Map<String, Object> legacyFailCfg = Map.of(
                "assigneeIds", List.of("trigger-error"),
                "assigneeNames", List.of("兜底审批人")
        );
        List<WorkflowParticipantResolver.ResolvedParticipant> fallback =
                resolver.resolve(inst, legacyFailCfg, WorkflowParticipantResolver.TargetKeys.APPROVAL);
        assertEquals(1, fallback.size());
        assertEquals("兜底审批人", fallback.getFirst().displayName());

        // 3. 批量解析用户展示名
        Map<String, String> names = resolver.resolveUserDisplayNames("t1", List.of("u1", "u2", " "));
        assertEquals("张三", names.get("u1"));
        assertEquals("lisi", names.get("u2"));
        assertFalse(names.containsKey(" "));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_integrationParamsPreventsFormDataFromSpoofingSystemFields() {
        org.mockito.ArgumentCaptor<com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest> reqCaptor =
                org.mockito.ArgumentCaptor.forClass(com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest.class);
        when(integrationClient.invoke(reqCaptor.capture())).thenReturn(R.ok(
                new IntegrationInvokeResponse(UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}", Map.of(), null)
        ));

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID instId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("real-tenant");
        inst.setOrgId(orgId);
        inst.setBizKey("BIZ-REAL");
        inst.setFlowCode("FLOW-REAL");
        inst.setFlowName("真实流程");
        inst.setFormData("{\"tenantId\":\"evil-tenant\",\"orgId\":\"evil-org\",\"taskId\":\"evil-task\","
                + "\"nodeType\":\"EVIL\",\"endpointCode\":\"evil-ep\",\"callerModule\":\"EVIL\","
                + "\"callerRefId\":\"evil-ref\",\"variables\":{\"hack\":true},\"orderAmount\":999}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_1", "APPROVAL", "审批节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "real-ep", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("receiptId", "RCPT-001");

        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u-real", "真实审批人", "同意", vars
        ));

        Map<String, Object> params = reqCaptor.getValue().params();
        assertEquals("real-tenant", params.get("tenantId"));
        assertEquals(orgId.toString(), params.get("orgId"));
        assertEquals(taskId.toString(), params.get("taskId"));
        assertEquals("APPROVAL", params.get("nodeType"));
        assertEquals("real-ep", params.get("endpointCode"));
        assertEquals("WORKFLOW", params.get("callerModule"));
        assertEquals(instId.toString(), params.get("callerRefId"));
        assertEquals("RCPT-001", ((Map<String, Object>) params.get("variables")).get("receiptId"));
        assertEquals(999, params.get("orderAmount"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void businessWritebackHandler_overwritesPreviousReceiptWhenSameDocumentWrittenTwiceInSameInstance() {
        Map<String, Object> vars = new LinkedHashMap<>();
        UUID instId = UUID.randomUUID();

        com.cudx.cloud.workflow.entity.WfControlledActionEntity firstAction = new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        firstAction.setId(UUID.randomUUID());
        firstAction.setInstanceId(instId);
        firstAction.setActionCode("order.modify");
        firstAction.setBizObjectId("ORD-SAME-01");
        firstAction.setBizObjectVersion("v1");
        firstAction.setExternalReceiptId("RCPT-FIRST");
        Map<String, Object> firstRecord = com.cudx.cloud.workflow.controlledaction.WorkflowBusinessWritebackHandler
                .buildWritebackRecord(firstAction, java.time.OffsetDateTime.now());
        com.cudx.cloud.workflow.controlledaction.WorkflowBusinessWritebackHandler
                .applyWritebackToVariables(vars, firstAction, firstRecord);

        com.cudx.cloud.workflow.entity.WfControlledActionEntity secondAction = new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        secondAction.setId(UUID.randomUUID());
        secondAction.setInstanceId(instId);
        secondAction.setActionCode("order.modify");
        secondAction.setBizObjectId("ORD-SAME-01");
        secondAction.setBizObjectVersion("v2");
        secondAction.setExternalReceiptId("RCPT-SECOND");
        Map<String, Object> secondRecord = com.cudx.cloud.workflow.controlledaction.WorkflowBusinessWritebackHandler
                .buildWritebackRecord(secondAction, java.time.OffsetDateTime.now());
        com.cudx.cloud.workflow.controlledaction.WorkflowBusinessWritebackHandler
                .applyWritebackToVariables(vars, secondAction, secondRecord);

        assertEquals("RCPT-SECOND", vars.get("lastExternalReceiptId"));
        assertEquals("CONFIRMED_EFFECTIVE", vars.get("lastBusinessWritebackStatus"));
        Map<String, Object> writebacks = (Map<String, Object>) vars.get("businessWriteback");
        Map<String, Object> latestDoc = (Map<String, Object>) writebacks.get("ORD-SAME-01");
        assertEquals(secondAction.getId().toString(), latestDoc.get("actionId"));
        assertEquals("RCPT-SECOND", latestDoc.get("externalReceiptId"));
        assertEquals("v2", latestDoc.get("bizObjectVersion"));
    }
}
