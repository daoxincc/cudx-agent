package com.cudx.cloud.workflow.controller;

import com.cudx.cloud.api.workflow.enums.AddSignMode;
import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.PublishDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveGraphRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowInstanceSummaryVO;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.dto.WorkflowTaskActionResultVO;
import com.cudx.cloud.workflow.listener.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import com.cudx.cloud.workflow.service.WorkflowDefinitionService;
import com.cudx.cloud.workflow.service.WorkflowRuntimeService;
import org.junit.jupiter.api.AfterEach;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WorkflowRuntimeController}、{@link WorkflowDefinitionController} 与
 * {@link WorkflowListenerController} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowControllersTest {

    @Mock
    private WorkflowRuntimeService runtimeService;
    @Mock
    private WorkflowDefinitionService definitionService;
    @Mock
    private WorkflowListenerDispatcher dispatcher;

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    private void loginUser() {
        UserContextHolder.set(new UserContext(
                "u1", "alice", "t1", Set.of("ADMIN"), Set.of(), true,
                null, null, DataScopeType.ALL, Set.of()
        ));
    }

    @Test
    void shouldDelegateRuntimeControllerEndpointsAndRejectUnauthenticated() {
        WorkflowRuntimeController controller = new WorkflowRuntimeController(runtimeService);
        UUID id = UUID.randomUUID();

        assertThrows(BusinessException.class, () -> controller.getStartMeta(id));

        loginUser();
        when(runtimeService.getStartMeta("t1", id)).thenReturn(new WorkflowStartMetaVO(id, "C", "N", 1, "[]", Map.of()));
        when(runtimeService.startInstance(any(), any())).thenReturn(new WfInstanceEntity());
        when(runtimeService.pageInstances(eq("t1"), any())).thenReturn(PageResult.of(List.of(), 0L, 1L, 10L));
        when(runtimeService.pageMyStarted(any(), any())).thenReturn(PageResult.of(List.of(), 0L, 1L, 10L));
        when(runtimeService.getInstanceDetail(any(), eq(id), any()))
                .thenReturn(new WorkflowInstanceDetailVO(
                        WorkflowInstanceSummaryVO.from(new WfInstanceEntity(), "{}"),
                        "{}", "[]", Map.of(), List.of(), List.of()));
        when(runtimeService.retryFailedInstance(any(), eq(id))).thenReturn(new WfInstanceEntity());
        when(runtimeService.pageMyTasks(any(), eq("TODO"), any())).thenReturn(PageResult.of(List.of(), 0L, 1L, 10L));
        when(runtimeService.handleTask(any(), eq(id), any())).thenReturn(new WfInstanceEntity());
        when(runtimeService.returnTask(any(), eq(id), any())).thenReturn(new WfInstanceEntity());
        when(runtimeService.pageMyCc(any(), any())).thenReturn(PageResult.of(List.of(), 0L, 1L, 10L));

        assertNotNull(controller.getStartMeta(id).data());
        assertNotNull(controller.startInstance(new StartInstanceRequest(id, "t", "", Map.of())).data());
        assertEquals(0L, controller.pageInstances(null, null, 1, 10).data().total());
        assertEquals(0L, controller.pageMyStarted(null, null, 1, 10).data().total());
        assertNotNull(controller.getInstanceDetail(id, null).data());
        assertEquals(0, controller.terminateInstance(id, Map.of("reason", "stop")).code());
        assertNotNull(controller.retryFailedInstance(id).data());
        assertEquals(0L, controller.pageMyTasks("TODO", null, 1, 10).data().total());
        assertNotNull(controller.handleTask(id, new HandleTaskRequest(TaskHandleAction.APPROVE, "ok", Map.of())).data());
        assertEquals(0, controller.transferTask(id, new TransferTaskRequest("u2", "bob", "r")).code());
        assertEquals(0, controller.addSignTask(id, new AddSignTaskRequest(AddSignMode.BEFORE, "u3", "c", "r")).code());
        assertNotNull(controller.returnTask(id, new ReturnTaskRequest("n1", "r")).data());
        assertEquals(0L, controller.pageMyCc(null, 1, 10).data().total());
        assertEquals(0, controller.markCcRead(id).code());
        assertEquals(0, controller.markAllCcRead().code());

        verify(runtimeService).terminateInstance(any(), eq(id), eq("stop"));
        verify(runtimeService).markAllCcRead(any());
    }

    @Test
    void shouldExcludeHiddenFormValuesAndInternalVariablesFromSerializedResponses() {
        WorkflowRuntimeController controller = new WorkflowRuntimeController(runtimeService);
        loginUser();
        UUID instId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        String secretValue = "SECRET-HIDDEN-SALARY-998877";

        WfInstanceEntity fullEntity = new WfInstanceEntity();
        fullEntity.setId(instId);
        fullEntity.setStatus("WAITING_HUMAN");
        fullEntity.setCurrentNodeIds("[\"n2\"]");
        fullEntity.setFormData("{\"reason\":\"病假\",\"secretField\":\"" + secretValue + "\"}");
        fullEntity.setVariables("{\"start\":{\"reason\":\"病假\",\"secretField\":\"" + secretValue + "\"}}");

        WorkflowInstanceDetailVO detailVO = new WorkflowInstanceDetailVO(
                WorkflowInstanceSummaryVO.from(fullEntity, "{\"reason\":\"病假\"}"),
                "{}", "[]", Map.of("reason", "READONLY", "secretField", "HIDDEN"), List.of(), List.of()
        );
        when(runtimeService.getInstanceDetail(any(), eq(instId), eq(taskId))).thenReturn(detailVO);
        when(runtimeService.handleTask(any(), eq(taskId), any())).thenReturn(fullEntity);
        when(runtimeService.returnTask(any(), eq(taskId), any())).thenReturn(fullEntity);

        ObjectMapper mapper = new ObjectMapper();
        String detailJson = mapper.writeValueAsString(controller.getInstanceDetail(instId, taskId));
        String handleJson = mapper.writeValueAsString(
                controller.handleTask(taskId, new HandleTaskRequest(TaskHandleAction.APPROVE, "ok", Map.of())));
        String returnJson = mapper.writeValueAsString(
                controller.returnTask(taskId, new ReturnTaskRequest("start", "退回")));

        assertFalse(detailJson.contains(secretValue), "详情序列化响应严禁包含隐藏字段值");
        assertFalse(detailJson.contains("\"variables\""), "详情序列化响应严禁暴露内部 variables 字段");
        assertFalse(handleJson.contains(secretValue), "审批同意序列化响应严禁包含隐藏字段值");
        assertFalse(handleJson.contains("\"variables\""), "审批同意序列化响应严禁暴露内部 variables 字段");
        assertFalse(returnJson.contains(secretValue), "审批退回序列化响应严禁包含隐藏字段值");
        assertFalse(returnJson.contains("\"variables\""), "审批退回序列化响应严禁暴露内部 variables 字段");
        assertTrue(handleJson.contains(instId.toString()));
        assertTrue(returnJson.contains(instId.toString()));
        WorkflowTaskActionResultVO actionResult =
                controller.handleTask(taskId, new HandleTaskRequest(TaskHandleAction.APPROVE, "ok", Map.of())).data();
        assertEquals(instId, actionResult.id());
        assertEquals("WAITING_HUMAN", actionResult.status());
    }

    @Test
    void shouldDelegateDefinitionControllerEndpoints() {
        WorkflowDefinitionController controller = new WorkflowDefinitionController(definitionService);
        UUID id = UUID.randomUUID();

        assertThrows(BusinessException.class, controller::listPublished);

        loginUser();
        when(definitionService.pageDefinitions(eq("t1"), any())).thenReturn(PageResult.of(List.of(), 0L, 1L, 10L));
        when(definitionService.listPublished("t1")).thenReturn(List.of());
        when(definitionService.getById("t1", id)).thenReturn(new WfDefinitionEntity());
        when(definitionService.create(any(), any())).thenReturn(new WfDefinitionEntity());
        when(definitionService.update(any(), eq(id), any())).thenReturn(new WfDefinitionEntity());
        when(definitionService.saveGraph(any(), eq(id), any())).thenReturn(new WfDefinitionEntity());
        when(definitionService.publish(any(), eq(id), any())).thenReturn(new WfDefinitionEntity());
        when(definitionService.toggleStatus(any(), eq(id), eq("DISABLED"))).thenReturn(new WfDefinitionEntity());

        assertEquals(0L, controller.page(null, null, 1, 10).data().total());
        assertEquals(0, controller.listPublished().data().size());
        assertNotNull(controller.getById(id).data());
        assertNotNull(controller.create(new SaveDefinitionRequest("C", "N", "HR", "icon", "d", null)).data());
        assertNotNull(controller.update(id, new SaveDefinitionRequest("C", "N", "HR", "icon", "d", null)).data());
        assertNotNull(controller.saveGraph(id, new SaveGraphRequest("{}", "[]")).data());
        BusinessException missingRevEx = assertThrows(BusinessException.class, () -> controller.publish(id, null));
        assertEquals("workflow.definition.draft_revision_required", missingRevEx.getMessageCode());
        assertNotNull(controller.publish(id, new PublishDefinitionRequest(java.time.OffsetDateTime.now())).data());
        assertNotNull(controller.toggleStatus(id, Map.of("status", "DISABLED")).data());
        assertEquals(0, controller.delete(id).code());
        verify(definitionService).delete(any(), eq(id));
    }

    @Test
    void shouldDelegateListenerControllerEndpoints() {
        WorkflowListenerController controller = new WorkflowListenerController(dispatcher);
        UUID id = UUID.randomUUID();

        when(dispatcher.listRegisteredServices()).thenReturn(List.of("order-service"));
        when(dispatcher.listServiceHandlers("order-service")).thenReturn(List.of());
        assertEquals(1, controller.listServices().data().size());
        assertEquals(0, controller.listServiceHandlers("order-service").data().size());

        assertThrows(BusinessException.class, controller::listIntegrationEndpoints);

        loginUser();
        when(dispatcher.listIntegrationEndpoints("t1")).thenReturn(List.of());
        when(dispatcher.listLogsByInstance("t1", id)).thenReturn(List.of());
        when(dispatcher.retryLog("t1", id)).thenReturn(new WfListenerLogEntity());

        assertEquals(0, controller.listIntegrationEndpoints().data().size());
        assertEquals(0, controller.listLogs(id).data().size());
        assertNotNull(controller.retryLog(id).data());
    }
}
