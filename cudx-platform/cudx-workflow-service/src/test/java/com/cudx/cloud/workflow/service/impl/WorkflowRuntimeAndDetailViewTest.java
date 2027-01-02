package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.workflow.enums.AddSignMode;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.instance.WorkflowCcSupport;
import com.cudx.cloud.workflow.instance.WorkflowDetailViewSupport;
import com.cudx.cloud.workflow.instance.WorkflowInstanceStartSupport;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.task.WorkflowTaskActionSupport;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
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
 * {@link WorkflowRuntimeServiceImpl} 与 {@link WorkflowDetailViewSupport} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowRuntimeAndDetailViewTest {

    @Mock
    private WfDefinitionMapper definitionMapper;
    @Mock
    private WfDefinitionVersionMapper versionMapper;
    @Mock
    private WfInstanceMapper instanceMapper;
    @Mock
    private WfNodeExecutionMapper nodeExecutionMapper;
    @Mock
    private WfTaskMapper taskMapper;
    @Mock
    private WorkflowEngine workflowEngine;
    @Mock
    private WorkflowFormService workflowFormService;
    @Mock
    private WorkflowParticipantResolver participantResolver;
    @Mock
    private WorkflowTaskActionSupport taskActionSupport;
    @Mock
    private WorkflowCcSupport ccSupport;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private WorkflowDetailViewSupport detailViewSupport;
    private WorkflowRuntimeServiceImpl runtimeService;

    @BeforeAll
    static void initMybatisMeta() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, WfDefinitionEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfDefinitionVersionEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfInstanceEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfNodeExecutionEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfTaskEntity.class);
    }

    @BeforeEach
    void setUp() {
        detailViewSupport = new WorkflowDetailViewSupport(workflowFormService, participantResolver, objectMapper);
        runtimeService = new WorkflowRuntimeServiceImpl(
                definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                workflowEngine, workflowFormService, objectMapper, detailViewSupport, taskActionSupport, ccSupport
        );
    }

    private UserContext user(String id, boolean admin) {
        return new UserContext(id, id, "t1",
                admin ? Set.of("ADMIN") : Set.of("USER"), Set.of(), admin,
                null, null, DataScopeType.ALL, Set.of());
    }

    private UserContext scopedUser(String id, DataScopeType scope) {
        return new UserContext(id, id, "t1",
                Set.of("USER"), Set.of(), false,
                null, null, scope, Set.of());
    }

    @Test
    void shouldGetStartMetaAndStartInstanceAndValidatePublishStatus() {
        UUID defId = UUID.randomUUID();
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        assertThrows(BusinessException.class, () -> runtimeService.getStartMeta("t1", defId));
        assertThrows(BusinessException.class, () -> runtimeService.startInstance(user("u1", false), null));

        WfDefinitionEntity draft = new WfDefinitionEntity();
        draft.setId(defId);
        draft.setStatus("DRAFT");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(draft);
        assertThrows(BusinessException.class, () -> runtimeService.getStartMeta("t1", defId));

        WfDefinitionEntity published = new WfDefinitionEntity();
        published.setId(defId);
        published.setFlowCode("LEAVE");
        published.setFlowName("请假");
        published.setStatus("PUBLISHED");
        published.setCurrentVersion(2);

        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setDefinitionId(defId);
        ver.setVersion(2);
        ver.setGraphJson("{\"nodes\":[],\"edges\":[]}");
        ver.setFormSchema("[]");

        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(new WorkflowGraph.WorkflowEdge("e1", "start_1", "end_1", null, ""))
        );
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(published);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);
        when(workflowEngine.parseGraph(ver.getGraphJson())).thenReturn(graph);
        when(workflowFormService.resolveStartPermissionNames("[]", graph)).thenReturn(Map.of("reason", "EDIT"));

        WorkflowStartMetaVO meta = runtimeService.getStartMeta("t1", defId);
        assertEquals("LEAVE", meta.flowCode());
        assertEquals(2, meta.version());

        when(workflowFormService.filterAndValidateForStart("[]", graph, Map.of("reason", "年假")))
                .thenReturn(Map.of("reason", "年假"));

        // WF-15：首次创建时 expectedVersion 与当前生效版本不一致，抛出 409 版本冲突
        BusinessException versionConflict = assertThrows(BusinessException.class, () -> runtimeService.startInstance(
                user("u1", false),
                new StartInstanceRequest(defId, "请假单", "BIZ-1", Map.of("reason", "年假"), null, null, 1)
        ));
        assertEquals(409, versionConflict.getCode());
        assertEquals("workflow.instance.start_version_mismatch", versionConflict.getMessageCode());

        // WF-15：已有 requestId 的幂等重试直接按原实例冻结版本返回，不受新版本发布影响
        WfInstanceEntity existingV1 = new WfInstanceEntity();
        existingV1.setId(UUID.randomUUID());
        existingV1.setTenantId("t1");
        existingV1.setDefinitionId(defId);
        existingV1.setVersion(1);
        existingV1.setStarterId("u1");
        existingV1.setBizKey("BIZ-1");
        existingV1.setTitle("请假单");
        existingV1.setRequestId("req-v1-idem");
        existingV1.setFormData("{\"reason\":\"年假\"}");
        existingV1.setRequestDigest(
                new WorkflowInstanceStartSupport(
                        definitionMapper, versionMapper, instanceMapper,
                        workflowEngine, workflowFormService, objectMapper, null, null
                ).computeStartRequestDigest(defId, "BIZ-1", "请假单", Map.of("reason", "年假"))
        );
        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existingV1);
        WfInstanceEntity idempotentHit = com.cudx.cloud.common.security.UserContextHolder.runWith(
                user("u1", false),
                () -> runtimeService.startInstance(
                        user("u1", false),
                        new StartInstanceRequest(defId, "请假单", "BIZ-1", Map.of("reason", "年假"), "req-v1-idem", null, 1)
                )
        );
        assertEquals(existingV1.getId(), idempotentHit.getId());
        assertEquals(1, idempotentHit.getVersion());
        WfInstanceEntity saved = new WfInstanceEntity();
        saved.setId(UUID.randomUUID());
        when(instanceMapper.selectById(any(UUID.class))).thenReturn(saved);

        WfInstanceEntity started = runtimeService.startInstance(
                user("u1", false), new StartInstanceRequest(defId, "", "BIZ-1", Map.of("reason", "年假"))
        );
        assertNotNull(started);
        verify(instanceMapper).insert(any(WfInstanceEntity.class));
        verify(workflowEngine).start(any(WfInstanceEntity.class), eq(graph));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldPageInstancesGetDetailWithMaskingTerminateAndRetry() {
        UUID instId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        Page<WfInstanceEntity> mpPage = new Page<>(1, 10);
        mpPage.setRecords(List.of(new WfInstanceEntity()));
        mpPage.setTotal(1L);
        when(instanceMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(mpPage);

        PageResult<WfInstanceEntity> allPage = runtimeService.pageInstances("t1", new WorkflowPageQuery("请假", "RUNNING", 1, 10));
        assertEquals(1L, allPage.total());
        PageResult<WfInstanceEntity> myPage = runtimeService.pageMyStarted(user("u1", false), new WorkflowPageQuery(null, null, 1, 10));
        assertEquals(1L, myPage.total());

        // 实例详情：含 HIDDEN 字段脱敏、formChanges 过滤、审批人姓名补全
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setStarterId("u1");
        inst.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        inst.setFormData("{\"reason\":\"病假\",\"salary\":50000}");

        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setGraphJson("{\"nodes\":[{\"id\":\"n1\",\"type\":\"APPROVAL\",\"label\":\"审批\"}],\"edges\":[]}");
        ver.setFormSchema("[]");

        WfNodeExecutionEntity exec = new WfNodeExecutionEntity();
        exec.setNodeId("n1");
        exec.setNodeType("APPROVAL");
        exec.setStatus("COMPLETED");
        exec.setOutputData("{\"formChanges\":[{\"operator\":\"u2\",\"changes\":[{\"field\":\"salary\",\"old\":1,\"new\":2},{\"field\":\"reason\",\"old\":\"a\",\"new\":\"b\"}]},{\"operator\":\"u3\",\"changes\":[{\"field\":\"salary\",\"old\":2,\"new\":3}]}]}");

        WfTaskEntity task = new WfTaskEntity();
        task.setId(taskId);
        task.setInstanceId(instId);
        task.setNodeId("n1");
        task.setAssigneeId("u2");
        task.setAssigneeName("u2");
        task.setStatus(WorkflowTaskStatus.PENDING.name());

        WorkflowGraph graph = new WorkflowGraph(
                List.of(new WorkflowGraph.WorkflowNode("n1", "APPROVAL", "审批", Map.of(), Map.of())),
                List.of()
        );
        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inst);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);
        when(nodeExecutionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(exec));
        when(taskMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(task));
        when(workflowEngine.parseGraph(ver.getGraphJson())).thenReturn(graph);
        when(workflowFormService.resolvePermissionNames("[]", graph, "n1", FieldPermission.READONLY))
                .thenReturn(Map.of("reason", "EDIT", "salary", "HIDDEN"));
        when(workflowFormService.maskHiddenFields(any(), any())).thenReturn(Map.of("reason", "病假"));
        when(participantResolver.resolveUserDisplayNames("t1", Set.of("u2"))).thenReturn(Map.of("u2", "李四"));

        WorkflowInstanceDetailVO detail = runtimeService.getInstanceDetail(user("u2", false), instId, taskId);
        assertEquals("EDIT", detail.fieldPermissions().get("reason"));
        assertEquals("HIDDEN", detail.fieldPermissions().get("salary"));
        assertEquals("李四", detail.tasks().getFirst().getAssigneeName());
        assertFalse(detail.executions().getFirst().getOutputData().contains("salary"));
        assertTrue(detail.executions().getFirst().getOutputData().contains("reason"));

        // 终止权限校验：非发起人非管理员拒绝
        assertThrows(BusinessException.class, () -> runtimeService.terminateInstance(user("other", false), instId, "stop"));

        // 发起人终止成功
        runtimeService.terminateInstance(user("u1", false), instId, "撤销申请");
        assertEquals(WorkflowInstanceStatus.CANCELLED.name(), inst.getStatus());
        verify(taskMapper).update(any(LambdaUpdateWrapper.class));
        org.mockito.ArgumentCaptor<LambdaUpdateWrapper<WfInstanceEntity>> update =
                org.mockito.ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(instanceMapper).update(update.capture());
        String columns = update.getValue().getSqlSet();
        assertTrue(columns.contains("current_node_ids") && columns.contains("finished_at"));
        assertTrue(!columns.contains("variables") && !columns.contains("form_data"));

        // 已结束实例再次终止报错
        assertThrows(BusinessException.class, () -> runtimeService.terminateInstance(user("u1", false), instId, "again"));

        // 仅 FAILED 状态支持重试
        assertThrows(BusinessException.class, () -> runtimeService.retryFailedInstance(user("u1", true), instId));
        inst.setStatus(WorkflowInstanceStatus.FAILED.name());
        WfNodeExecutionEntity failedExec = new WfNodeExecutionEntity();
        failedExec.setNodeId("n1");
        failedExec.setStatus("FAILED");
        Page<WfNodeExecutionEntity> failedPage = new Page<>(1, 1);
        failedPage.setRecords(List.of(failedExec));
        when(nodeExecutionMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(failedPage);
        when(instanceMapper.selectById(instId)).thenReturn(inst);

        WfInstanceEntity retried = runtimeService.retryFailedInstance(user("u1", true), instId);
        assertNotNull(retried);
        verify(workflowEngine).jumpToNode(inst, graph, "n1");

        // 并行分支存在已确认生效（CONFIRMED）外部动作时，禁止回退至上游 FORK 重跑以防重复写入
        com.cudx.cloud.workflow.mapper.WfControlledActionMapper actionMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfControlledActionMapper.class);
        WorkflowRuntimeServiceImpl runtimeWithActions = new WorkflowRuntimeServiceImpl(
                definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                workflowEngine, workflowFormService, objectMapper, detailViewSupport,
                taskActionSupport, ccSupport, actionMapper, null
        );
        WorkflowGraph parallelGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", "APPROVAL", "分支A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("branch_b", "HTTP", "分支B", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "branch_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "branch_b", null, "")
                )
        );
        when(workflowEngine.parseGraph(ver.getGraphJson())).thenReturn(parallelGraph);
        failedExec.setNodeId("branch_b");
        com.cudx.cloud.workflow.entity.WfControlledActionEntity confirmedAction =
                new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        confirmedAction.setId(UUID.randomUUID());
        confirmedAction.setInstanceId(instId);
        confirmedAction.setStatus(com.cudx.cloud.api.workflow.enums.ControlledActionStatus.CONFIRMED.name());
        when(actionMapper.lockAllByInstanceIdForUpdate(instId)).thenReturn(List.of(confirmedAction));

        BusinessException retryBlocked = assertThrows(BusinessException.class,
                () -> runtimeWithActions.retryFailedInstance(user("u1", true), instId));
        assertEquals(409, retryBlocked.getCode());
        assertEquals("workflow.instance.retry_blocked_by_confirmed_action", retryBlocked.getMessageCode());

        // 串行流程：外部动作已 CONFIRMED 但本地回写耗尽导致该节点 FAILED 时，直接重试原失败节点同样被 409 拦截防重复写入
        UUID failedNodeExecId = UUID.randomUUID();
        failedExec.setId(failedNodeExecId);
        failedExec.setNodeId("n1");
        confirmedAction.setNodeExecutionId(failedNodeExecId);
        when(workflowEngine.parseGraph(ver.getGraphJson())).thenReturn(graph);

        BusinessException serialRetryBlocked = assertThrows(BusinessException.class,
                () -> runtimeWithActions.retryFailedInstance(user("u1", true), instId));
        assertEquals(409, serialRetryBlocked.getCode());
        assertEquals("workflow.instance.retry_blocked_by_confirmed_action", serialRetryBlocked.getMessageCode());
    }

    @Test
    void shouldResolveUnionPermissionsForCompletedNodesAndDelegateTaskAndCcActions() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("n1", "APPROVAL", "审批", Map.of(), Map.of())
                ),
                List.of()
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());

        // 无已完成节点时回退 START 权限并降级非 HIDDEN 为 READONLY
        when(workflowFormService.resolveStartPermissionNames("[]", graph))
                .thenReturn(Map.of("a", "EDIT", "secret", "HIDDEN"));
        Map<String, String> fallbackPerms = detailViewSupport.resolveDetailFieldPermissions(
                user("u1", false), inst, null,
                new WorkflowDetailViewSupport.DetailPermissionContext("[]", graph, List.of(), List.of())
        );
        assertEquals("READONLY", fallbackPerms.get("a"));
        assertEquals("HIDDEN", fallbackPerms.get("secret"));

        // 存在已完成节点时取并集
        WfNodeExecutionEntity doneStart = new WfNodeExecutionEntity();
        doneStart.setNodeId("start");
        doneStart.setNodeType("START");
        doneStart.setStatus("COMPLETED");
        WfNodeExecutionEntity doneApproval = new WfNodeExecutionEntity();
        doneApproval.setNodeId("n1");
        doneApproval.setNodeType("APPROVAL");
        doneApproval.setStatus("COMPLETED");

        when(workflowFormService.resolvePermissionNames("[]", graph, "start", FieldPermission.EDIT))
                .thenReturn(Map.of("a", "EDIT", "b", "HIDDEN"));
        when(workflowFormService.resolvePermissionNames("[]", graph, "n1", FieldPermission.READONLY))
                .thenReturn(Map.of("a", "HIDDEN", "b", "READONLY"));

        Map<String, String> unionPerms = detailViewSupport.resolveDetailFieldPermissions(
                user("admin-1", true), inst, null,
                new WorkflowDetailViewSupport.DetailPermissionContext("[]", graph, List.of(doneStart, doneApproval), List.of())
        );
        assertEquals("READONLY", unionPerms.get("a"));
        assertEquals("READONLY", unionPerms.get("b"));

        // 抄送接收人同样获取已完成节点的可见并集
        Map<String, String> ccPerms = detailViewSupport.resolveDetailFieldPermissions(
                scopedUser("cc-1", DataScopeType.SELF), inst, null,
                new WorkflowDetailViewSupport.DetailPermissionContext("[]", graph, List.of(doneStart, doneApproval), List.of(), true)
        );
        assertEquals("READONLY", ccPerms.get("a"));
        assertEquals("READONLY", ccPerms.get("b"));

        // 全局数据权限（DataScopeType.ALL）同样获取已完成节点的可见并集
        Map<String, String> allOrgPerms = detailViewSupport.resolveDetailFieldPermissions(
                scopedUser("global-viewer", DataScopeType.ALL), inst, null,
                new WorkflowDetailViewSupport.DetailPermissionContext("[]", graph, List.of(doneStart, doneApproval), List.of(), false)
        );
        assertEquals("READONLY", allOrgPerms.get("a"));
        assertEquals("READONLY", allOrgPerms.get("b"));

        // 纯审批人（含部门数据权限）去掉 taskId 时仅可见本人参与节点（n1），无法越权看到 START 节点的 a 字段
        WfTaskEntity approverTask = new WfTaskEntity();
        approverTask.setId(UUID.randomUUID());
        approverTask.setInstanceId(inst.getId());
        approverTask.setNodeId("n1");
        approverTask.setAssigneeId("approver-1");
        approverTask.setStatus("PENDING");
        Map<String, String> approverWithoutTaskId = detailViewSupport.resolveDetailFieldPermissions(
                scopedUser("approver-1", DataScopeType.ORG), inst, null,
                new WorkflowDetailViewSupport.DetailPermissionContext(
                        "[]", graph, List.of(doneStart, doneApproval), List.of(approverTask), false)
        );
        assertEquals("HIDDEN", approverWithoutTaskId.get("a"));
        assertEquals("READONLY", approverWithoutTaskId.get("b"));

        // 纯发起人查看详情时仅可见 START 节点，无法看到审批节点对发起人隐藏的 b 字段
        inst.setStarterId("starter-1");
        Map<String, String> starterPerms = detailViewSupport.resolveDetailFieldPermissions(
                scopedUser("starter-1", DataScopeType.SELF), inst, null,
                new WorkflowDetailViewSupport.DetailPermissionContext(
                        "[]", graph, List.of(doneStart, doneApproval), List.of(approverTask), false)
        );
        assertEquals("READONLY", starterPerms.get("a"));
        assertEquals("HIDDEN", starterPerms.get("b"));

        // 发起人兼任审批人时，可见本人 START + n1 节点并集
        WfTaskEntity selfApprovalTask = new WfTaskEntity();
        selfApprovalTask.setId(UUID.randomUUID());
        selfApprovalTask.setInstanceId(inst.getId());
        selfApprovalTask.setNodeId("n1");
        selfApprovalTask.setAssigneeId("starter-1");
        selfApprovalTask.setStatus("APPROVED");
        Map<String, String> dualRolePerms = detailViewSupport.resolveDetailFieldPermissions(
                scopedUser("starter-1", DataScopeType.SELF), inst, null,
                new WorkflowDetailViewSupport.DetailPermissionContext(
                        "[]", graph, List.of(doneStart, doneApproval), List.of(selfApprovalTask), false)
        );
        assertEquals("READONLY", dualRolePerms.get("a"));
        assertEquals("READONLY", dualRolePerms.get("b"));

        // 纯部门数据权限查看者（非管理员/全局/抄送/发起/审批参与者）仅按 START 节点只读
        Map<String, String> deptViewerPerms = detailViewSupport.resolveDetailFieldPermissions(
                scopedUser("dept-viewer", DataScopeType.ORG), inst, null,
                new WorkflowDetailViewSupport.DetailPermissionContext(
                        "[]", graph, List.of(doneStart, doneApproval), List.of(approverTask), false)
        );
        assertEquals("READONLY", deptViewerPerms.get("a"));
        assertEquals("HIDDEN", deptViewerPerms.get("secret"));

        // 任务与抄送委托覆盖
        UserContext u = user("u1", false);
        UUID id = UUID.randomUUID();
        runtimeService.pageMyTasks(u, "TODO", new WorkflowPageQuery(null, null, 1, 10));
        runtimeService.handleTask(u, id, new HandleTaskRequest(TaskHandleAction.APPROVE, "ok", Map.of()));
        runtimeService.transferTask(u, id, new TransferTaskRequest("u2", "李四", "转办"));
        runtimeService.addSignTask(u, id, new AddSignTaskRequest(AddSignMode.BEFORE, "u3", "王五", "加签"));
        runtimeService.returnTask(u, id, new ReturnTaskRequest("start", "退回"));
        runtimeService.pageMyCc(u, new WorkflowPageQuery(null, null, 1, 10));
        runtimeService.markCcRead(u, id);
        runtimeService.markAllCcRead(u);

        verify(taskActionSupport).pageMyTasks(eq(u), eq("TODO"), any());
        verify(taskActionSupport).handleTask(eq(u), eq(id), any());
        verify(taskActionSupport).transferTask(eq(u), eq(id), any());
        verify(taskActionSupport).addSignTask(eq(u), eq(id), any());
        verify(taskActionSupport).returnTask(eq(u), eq(id), any());
        verify(ccSupport).pageMyCc(eq(u), any());
        verify(ccSupport).markCcRead(u, id);
        verify(ccSupport).markAllCcRead(u);
    }

    @Test
    void shouldConsolidateHistoricalJoinExecutionsAndAccumulateWaitDuration() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("fork-1", "PARALLEL", "并行分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("join-1", "PARALLEL", "并行汇聚", Map.of(), Map.of("mode", "JOIN"))
                ),
                List.of()
        );
        OffsetDateTime t0 = OffsetDateTime.parse("2026-12-24T16:06:00+08:00");
        OffsetDateTime t1 = OffsetDateTime.parse("2026-12-24T16:06:22+08:00");
        OffsetDateTime t2 = OffsetDateTime.parse("2026-12-24T16:08:00+08:00");

        WfNodeExecutionEntity fork = new WfNodeExecutionEntity();
        fork.setId(UUID.randomUUID());
        fork.setNodeId("fork-1");
        fork.setNodeType("PARALLEL");
        fork.setStatus("COMPLETED");
        fork.setOutputData("{\"mode\":\"FORK\",\"branchCount\":2}");
        fork.setStartedAt(t0);
        fork.setFinishedAt(t0);
        fork.setDurationMs(4L);

        WfNodeExecutionEntity joinWait = new WfNodeExecutionEntity();
        joinWait.setId(UUID.randomUUID());
        joinWait.setNodeId("join-1");
        joinWait.setNodeType("PARALLEL");
        joinWait.setStatus("WAITING_JOIN");
        joinWait.setOutputData("{\"mode\":\"JOIN\",\"arrivedBranches\":1,\"requiredBranches\":2}");
        joinWait.setStartedAt(t1);
        joinWait.setFinishedAt(t1);
        joinWait.setDurationMs(2L);

        WfNodeExecutionEntity joinDone = new WfNodeExecutionEntity();
        joinDone.setId(UUID.randomUUID());
        joinDone.setNodeId("join-1");
        joinDone.setNodeType("PARALLEL");
        joinDone.setStatus("COMPLETED");
        joinDone.setOutputData("{\"mode\":\"JOIN\",\"arrivedBranches\":2,\"requiredBranches\":2}");
        joinDone.setStartedAt(t2);
        joinDone.setFinishedAt(t2);
        joinDone.setDurationMs(3L);

        WfNodeExecutionEntity lateJoin = new WfNodeExecutionEntity();
        lateJoin.setId(UUID.randomUUID());
        lateJoin.setNodeId("join-1");
        lateJoin.setNodeType("PARALLEL");
        lateJoin.setStatus("WAITING_JOIN");
        lateJoin.setOutputData("{\"mode\":\"JOIN\",\"status\":\"ALREADY_JOINED\"}");
        lateJoin.setStartedAt(t2.plusSeconds(10));

        List<WfNodeExecutionEntity> merged = detailViewSupport.consolidateJoinExecutions(
                List.of(fork, joinWait, joinDone, lateJoin), graph);
        assertEquals(2, merged.size());
        assertEquals("fork-1", merged.get(0).getNodeId());
        WfNodeExecutionEntity mergedJoin = merged.get(1);
        assertEquals("join-1", mergedJoin.getNodeId());
        assertEquals("COMPLETED", mergedJoin.getStatus());
        assertEquals(t1, mergedJoin.getStartedAt());
        assertEquals(t2, mergedJoin.getFinishedAt());
        assertEquals(98_000L, mergedJoin.getDurationMs());
    }

    @Test
    @SuppressWarnings("unchecked")
    void startInstance_idempotentRetryReturnsExistingEvenAfterDefinitionDisabled() {
        UUID defId = UUID.randomUUID();
        String requestId = "req-idempotent-001";
        Map<String, Object> formData = Map.of("reason", "年假");
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("definitionId", defId.toString());
        payload.put("bizKey", "BIZ-1");
        payload.put("title", "");
        payload.put("formData", com.cudx.cloud.common.security.ControlledActionTokenSigner.canonicalizeValue(formData));
        String expectedDigest;
        try {
            expectedDigest = com.cudx.cloud.common.security.ControlledActionTokenSigner.sha256Hex(
                    objectMapper.writeValueAsString(payload));
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }

        WfInstanceEntity existing = new WfInstanceEntity();
        existing.setId(UUID.randomUUID());
        existing.setTenantId("t1");
        existing.setDefinitionId(defId);
        existing.setVersion(1);
        existing.setStarterId("u1");
        existing.setRequestId(requestId);
        existing.setRequestDigest(expectedDigest);
        existing.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());

        WfDefinitionVersionEntity frozenV1 = new WfDefinitionVersionEntity();
        frozenV1.setDefinitionId(defId);
        frozenV1.setVersion(1);
        frozenV1.setGraphJson("{\"nodes\":[],\"edges\":[]}");
        frozenV1.setFormSchema("[]");

        WorkflowGraph frozenGraph = new WorkflowGraph(List.of(), List.of());
        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(frozenV1);
        when(workflowEngine.parseGraph(frozenV1.getGraphJson())).thenReturn(frozenGraph);
        when(workflowFormService.filterAndValidateForStart("[]", frozenGraph, formData)).thenReturn(formData);

        UserContext starter = user("u1", false);
        com.cudx.cloud.common.security.UserContextHolder.set(starter);
        try {
            // 即使 definitionMapper 未返回或流程定义已停用，幂等重试也应直接返回原实例而不报错
            WfInstanceEntity returned = runtimeService.startInstance(
                    starter, new StartInstanceRequest(defId, "", "BIZ-1", formData, requestId));
            assertEquals(existing.getId(), returned.getId());
            verify(definitionMapper, org.mockito.Mockito.never()).selectOne(any(LambdaQueryWrapper.class));
            verify(workflowEngine, org.mockito.Mockito.never()).start(any(), any());
        } finally {
            com.cudx.cloud.common.security.UserContextHolder.clear();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryFailedInstance_recoversOrdinaryBranchWithoutRerunningConfirmedDoneControlledAction() {
        UUID instId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID actionExecId = UUID.randomUUID();
        OffsetDateTime failedAt = OffsetDateTime.now().minusSeconds(10);

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setStarterId("u1");
        inst.setStatus(WorkflowInstanceStatus.FAILED.name());
        inst.setVariables("{\"branch_b\":{\"status\":\"WAITING_ACTION\"}}");

        WfNodeExecutionEntity failedExec = new WfNodeExecutionEntity();
        failedExec.setId(UUID.randomUUID());
        failedExec.setInstanceId(instId);
        failedExec.setNodeId("branch_a");
        failedExec.setStatus("FAILED");
        failedExec.setFinishedAt(failedAt);

        WfNodeExecutionEntity cancelledActionExec = new WfNodeExecutionEntity();
        cancelledActionExec.setId(actionExecId);
        cancelledActionExec.setInstanceId(instId);
        cancelledActionExec.setNodeId("branch_b");
        cancelledActionExec.setStatus("CANCELLED");
        cancelledActionExec.setFinishedAt(failedAt);

        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setGraphJson("{}");
        WorkflowGraph parallelGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("fork_1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", "HTTP", "普通分支A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("branch_b", "APPROVAL", "受控分支B", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_1", "PARALLEL", "汇聚", Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL"))
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "fork_1", "branch_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "branch_b", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "branch_a", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "branch_b", "join_1", null, "")
                )
        );

        com.cudx.cloud.workflow.mapper.WfControlledActionMapper actionMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfControlledActionMapper.class);
        com.cudx.cloud.workflow.entity.WfControlledActionEntity doneAction =
                new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        doneAction.setId(UUID.randomUUID());
        doneAction.setInstanceId(instId);
        doneAction.setNodeExecutionId(actionExecId);
        doneAction.setExternalReceiptId("EXT-RCPT-888");
        doneAction.setStatus(com.cudx.cloud.api.workflow.enums.ControlledActionStatus.CONFIRMED.name());
        doneAction.setWritebackStatus(ControlledActionWritebackStatus.DONE.name());

        WorkflowRuntimeServiceImpl runtimeWithActions = new WorkflowRuntimeServiceImpl(
                definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                workflowEngine, workflowFormService, objectMapper, detailViewSupport,
                taskActionSupport, ccSupport, actionMapper, null
        );

        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inst);
        Page<WfNodeExecutionEntity> failedPage = new Page<>(1, 1);
        failedPage.setRecords(List.of(failedExec));
        when(nodeExecutionMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(failedPage);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);
        when(workflowEngine.parseGraph("{}")).thenReturn(parallelGraph);
        when(actionMapper.lockAllByInstanceIdForUpdate(instId)).thenReturn(List.of(doneAction));
        when(nodeExecutionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(cancelledActionExec));
        when(nodeExecutionMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(instanceMapper.selectById(instId)).thenReturn(inst);

        WfInstanceEntity result = runtimeWithActions.retryFailedInstance(user("u1", true), instId);
        assertNotNull(result);
        // 受控分支 B 的节点从 CANCELLED 恢复为 COMPLETED，回填 externalReceiptId，补发 NODE_COMPLETE，且只重跑 branch_a + 推进 join_1
        org.mockito.ArgumentCaptor<LambdaUpdateWrapper<WfNodeExecutionEntity>> execUpdateCaptor =
                org.mockito.ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(nodeExecutionMapper).update(execUpdateCaptor.capture());
        String sqlSet = execUpdateCaptor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("output_data"), "恢复已完成受控动作节点必须同步更新 output_data");
        assertTrue(execUpdateCaptor.getValue().getParamNameValuePairs().values().stream()
                .anyMatch(v -> String.valueOf(v).contains("EXT-RCPT-888")),
                "节点 output_data 必须包含 externalReceiptId");
        assertTrue(inst.getVariables().contains("EXT-RCPT-888"),
                "实例变量中该节点输出必须同步更新 externalReceiptId");
        assertTrue(inst.getVariables().contains(ControlledActionWritebackStatus.DONE.name()),
                "实例变量中该节点输出必须包含 writebackStatus=DONE");
        verify(workflowEngine).dispatchNodeCompleteListener(
                eq(inst), eq(parallelGraph.findNode("branch_b")), eq(cancelledActionExec.getId()), any());
        verify(workflowEngine).jumpToNodes(eq(inst), eq(parallelGraph), eq(List.of("branch_a", "join_1")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryFailedInstance_nestedParallelRestoresCancelledOuterAndInnerSiblings() {
        UUID instId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        OffsetDateTime failedAt = OffsetDateTime.now().minusSeconds(8);

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setStarterId("u1");
        inst.setStatus(WorkflowInstanceStatus.FAILED.name());
        inst.setVariables("{\"branch_b\":{\"status\":\"WAITING_ACTION\"}}");

        WfNodeExecutionEntity innerFailed = new WfNodeExecutionEntity();
        innerFailed.setId(UUID.randomUUID());
        innerFailed.setInstanceId(instId);
        innerFailed.setNodeId("inner_b2");
        innerFailed.setStatus("FAILED");
        innerFailed.setFinishedAt(failedAt);

        WfNodeExecutionEntity cancelledInnerB1 = new WfNodeExecutionEntity();
        cancelledInnerB1.setId(UUID.randomUUID());
        cancelledInnerB1.setInstanceId(instId);
        cancelledInnerB1.setNodeId("inner_b1");
        cancelledInnerB1.setStatus("CANCELLED");
        cancelledInnerB1.setFinishedAt(failedAt);

        WfNodeExecutionEntity cancelledOuterA = new WfNodeExecutionEntity();
        cancelledOuterA.setId(UUID.randomUUID());
        cancelledOuterA.setInstanceId(instId);
        cancelledOuterA.setNodeId("outer_a");
        cancelledOuterA.setStatus("CANCELLED");
        cancelledOuterA.setFinishedAt(failedAt);

        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setGraphJson("{}");
        WorkflowGraph nestedGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("outer_fork", "PARALLEL", "外层分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("outer_a", "APPROVAL", "外层分支A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("inner_fork", "PARALLEL", "内层分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("inner_b1", "APPROVAL", "内层分支B1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("inner_b2", "HTTP", "内层分支B2", Map.of(), Map.of())
                ),
                List.of()
        );

        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inst);
        Page<WfNodeExecutionEntity> failedPage = new Page<>(1, 1);
        failedPage.setRecords(List.of(innerFailed));
        when(nodeExecutionMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(failedPage);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);
        when(workflowEngine.parseGraph("{}")).thenReturn(nestedGraph);
        when(nodeExecutionMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(cancelledInnerB1, cancelledOuterA));
        when(instanceMapper.selectById(instId)).thenReturn(inst);

        WfInstanceEntity result = runtimeService.retryFailedInstance(user("u1", true), instId);
        assertNotNull(result);
        verify(workflowEngine).jumpToNodes(eq(inst), eq(nestedGraph), eq(List.of("inner_b2", "inner_b1", "outer_a")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryFailedInstance_recoversUnstartedQueuedSiblingFromFailedOutput() {
        UUID instId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        OffsetDateTime failedAt = OffsetDateTime.now().minusSeconds(6);

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setStarterId("u1");
        inst.setStatus(WorkflowInstanceStatus.FAILED.name());

        WfNodeExecutionEntity innerFailed = new WfNodeExecutionEntity();
        innerFailed.setId(UUID.randomUUID());
        innerFailed.setInstanceId(instId);
        innerFailed.setNodeId("inner_b1");
        innerFailed.setStatus("FAILED");
        innerFailed.setFinishedAt(failedAt);
        innerFailed.setOutputData("{\"pendingQueueNodeIds\":[\"inner_b2\",\"inner_join\"]}");

        WfNodeExecutionEntity cancelledOuterA = new WfNodeExecutionEntity();
        cancelledOuterA.setId(UUID.randomUUID());
        cancelledOuterA.setInstanceId(instId);
        cancelledOuterA.setNodeId("outer_a");
        cancelledOuterA.setStatus("CANCELLED");
        cancelledOuterA.setFinishedAt(failedAt);

        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setGraphJson("{}");
        WorkflowGraph nestedGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("outer_fork", "PARALLEL", "外层分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("outer_a", "APPROVAL", "外层分支A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("inner_fork", "PARALLEL", "内层分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("inner_b1", "HTTP", "内层分支B1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("inner_b2", "APPROVAL", "内层分支B2", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("inner_join", "PARALLEL", "内层汇聚", Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL"))
                ),
                List.of()
        );

        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inst);
        Page<WfNodeExecutionEntity> failedPage = new Page<>(1, 1);
        failedPage.setRecords(List.of(innerFailed));
        when(nodeExecutionMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(failedPage);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);
        when(workflowEngine.parseGraph("{}")).thenReturn(nestedGraph);
        when(nodeExecutionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(cancelledOuterA));
        when(instanceMapper.selectById(instId)).thenReturn(inst);

        WfInstanceEntity result = runtimeService.retryFailedInstance(user("u1", true), instId);
        assertNotNull(result);
        // 应同时恢复失败节点 inner_b1、已取消的外层分支 outer_a 以及失败时尚在队列中的 inner_b2 和已入队的 inner_join
        verify(workflowEngine).jumpToNodes(eq(inst), eq(nestedGraph),
                eq(List.of("inner_b1", "outer_a", "inner_b2", "inner_join")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryFailedInstance_skipsSiblingCompletedAfterEarlierCancelWithinFiveSeconds() {
        UUID instId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        OffsetDateTime firstFailedAt = OffsetDateTime.now().minusSeconds(4);
        OffsetDateTime secondFailedAt = firstFailedAt.plusSeconds(2);

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setStarterId("u1");
        inst.setStatus(WorkflowInstanceStatus.FAILED.name());

        WfNodeExecutionEntity secondFailedExec = new WfNodeExecutionEntity();
        secondFailedExec.setId(UUID.randomUUID());
        secondFailedExec.setInstanceId(instId);
        secondFailedExec.setNodeId("branch_a");
        secondFailedExec.setStatus("FAILED");
        secondFailedExec.setFinishedAt(secondFailedAt);

        // 第一次重试后分支 B 已重新审批通过（最新记录为 COMPLETED）
        WfNodeExecutionEntity branchBCompleted = new WfNodeExecutionEntity();
        branchBCompleted.setId(UUID.randomUUID());
        branchBCompleted.setInstanceId(instId);
        branchBCompleted.setNodeId("branch_b");
        branchBCompleted.setStatus("COMPLETED");
        branchBCompleted.setStartedAt(firstFailedAt.plusSeconds(1));
        branchBCompleted.setFinishedAt(firstFailedAt.plusSeconds(1));

        // 第一次失败在 2 秒前取消的旧记录（仍在 5 秒内，但既已被 COMPLETED 覆盖，又早于本次 secondFailedAt）
        WfNodeExecutionEntity branchBOldCancelled = new WfNodeExecutionEntity();
        branchBOldCancelled.setId(UUID.randomUUID());
        branchBOldCancelled.setInstanceId(instId);
        branchBOldCancelled.setNodeId("branch_b");
        branchBOldCancelled.setStatus("CANCELLED");
        branchBOldCancelled.setStartedAt(firstFailedAt.minusSeconds(1));
        branchBOldCancelled.setFinishedAt(firstFailedAt);

        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setGraphJson("{}");
        WorkflowGraph parallelGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("fork_1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", "HTTP", "分支A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("branch_b", "APPROVAL", "分支B", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_1", "PARALLEL", "汇聚", Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL"))
                ),
                List.of()
        );

        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inst);
        Page<WfNodeExecutionEntity> failedPage = new Page<>(1, 1);
        failedPage.setRecords(List.of(secondFailedExec));
        when(nodeExecutionMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(failedPage);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);
        when(workflowEngine.parseGraph("{}")).thenReturn(parallelGraph);
        // 模拟按 startedAt DESC 排序返回：最新 COMPLETED 排在旧 CANCELLED 之前
        when(nodeExecutionMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(secondFailedExec, branchBCompleted, branchBOldCancelled));
        when(instanceMapper.selectById(instId)).thenReturn(inst);

        WfInstanceEntity result = runtimeService.retryFailedInstance(user("u1", true), instId);
        assertNotNull(result);
        // 仅重跑 branch_a，严禁捞回已审批通过的 branch_b 重复派单
        verify(workflowEngine).jumpToNode(eq(inst), eq(parallelGraph), eq("branch_a"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void startInstance_rejectsIdempotentRetryWhenExplicitTitleDiffers() {
        UUID defId = UUID.randomUUID();
        String requestId = "req-title-diff-001";
        Map<String, Object> formData = Map.of("reason", "采购");
        Map<String, Object> originalPayload = new java.util.LinkedHashMap<>();
        originalPayload.put("definitionId", defId.toString());
        originalPayload.put("bizKey", "BIZ-9");
        originalPayload.put("title", "原始标题");
        originalPayload.put("formData",
                com.cudx.cloud.common.security.ControlledActionTokenSigner.canonicalizeValue(formData));
        String originalDigest;
        try {
            originalDigest = com.cudx.cloud.common.security.ControlledActionTokenSigner.sha256Hex(
                    objectMapper.writeValueAsString(originalPayload));
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }

        WfInstanceEntity existing = new WfInstanceEntity();
        existing.setId(UUID.randomUUID());
        existing.setTenantId("t1");
        existing.setDefinitionId(defId);
        existing.setVersion(1);
        existing.setStarterId("u1");
        existing.setTitle("原始标题");
        existing.setRequestId(requestId);
        existing.setRequestDigest(originalDigest);
        existing.setStatus(WorkflowInstanceStatus.RUNNING.name());

        WfDefinitionVersionEntity frozenV1 = new WfDefinitionVersionEntity();
        frozenV1.setDefinitionId(defId);
        frozenV1.setVersion(1);
        frozenV1.setGraphJson("{\"nodes\":[],\"edges\":[]}");
        frozenV1.setFormSchema("[]");

        WorkflowGraph frozenGraph = new WorkflowGraph(List.of(), List.of());
        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(frozenV1);
        when(workflowEngine.parseGraph(frozenV1.getGraphJson())).thenReturn(frozenGraph);
        when(workflowFormService.filterAndValidateForStart("[]", frozenGraph, formData)).thenReturn(formData);

        UserContext starter = user("u1", false);
        com.cudx.cloud.common.security.UserContextHolder.set(starter);
        try {
            BusinessException ex = assertThrows(BusinessException.class, () -> runtimeService.startInstance(
                    starter, new StartInstanceRequest(defId, "修改后的标题", "BIZ-9", formData, requestId)));
            assertEquals(409, ex.getCode());
            assertEquals("workflow.instance.idempotent_digest_mismatch", ex.getMessageCode());
        } finally {
            com.cudx.cloud.common.security.UserContextHolder.clear();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void startInstance_allowsLegacyDigestRetryWhenTitleMatchesAndRejectsWhenTitleDiffers() {
        UUID defId = UUID.randomUUID();
        String requestId = "req-legacy-digest-001";
        Map<String, Object> formData = Map.of("reason", "出差");
        // 旧版摘要：仅含 definitionId / bizKey / formData，不含 title
        Map<String, Object> legacyPayload = new java.util.LinkedHashMap<>();
        legacyPayload.put("definitionId", defId.toString());
        legacyPayload.put("bizKey", "BIZ-OLD");
        legacyPayload.put("formData",
                com.cudx.cloud.common.security.ControlledActionTokenSigner.canonicalizeValue(formData));
        String legacyDigest;
        try {
            legacyDigest = com.cudx.cloud.common.security.ControlledActionTokenSigner.sha256Hex(
                    objectMapper.writeValueAsString(legacyPayload));
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }

        WfDefinitionVersionEntity frozenV1 = new WfDefinitionVersionEntity();
        frozenV1.setDefinitionId(defId);
        frozenV1.setVersion(1);
        frozenV1.setGraphJson("{\"nodes\":[],\"edges\":[]}");
        frozenV1.setFormSchema("[]");

        WorkflowGraph frozenGraph = new WorkflowGraph(List.of(), List.of());
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(frozenV1);
        when(workflowEngine.parseGraph(frozenV1.getGraphJson())).thenReturn(frozenGraph);
        when(workflowFormService.filterAndValidateForStart("[]", frozenGraph, formData)).thenReturn(formData);

        UserContext starter = user("u1", false);
        com.cudx.cloud.common.security.UserContextHolder.set(starter);
        try {
            // 1. 存量带显式标题的旧请求：原样带相同标题重试放行，改标题返回 409
            WfInstanceEntity withExplicitTitle = new WfInstanceEntity();
            withExplicitTitle.setId(UUID.randomUUID());
            withExplicitTitle.setTenantId("t1");
            withExplicitTitle.setDefinitionId(defId);
            withExplicitTitle.setVersion(1);
            withExplicitTitle.setStarterId("u1");
            withExplicitTitle.setStarterName("u1");
            withExplicitTitle.setFlowName("出差审批");
            withExplicitTitle.setTitle("北京出差申请");
            withExplicitTitle.setRequestId(requestId);
            withExplicitTitle.setRequestDigest(legacyDigest);
            withExplicitTitle.setStatus(WorkflowInstanceStatus.RUNNING.name());
            when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(withExplicitTitle);

            WfInstanceEntity sameTitleRes = runtimeService.startInstance(
                    starter, new StartInstanceRequest(defId, "北京出差申请", "BIZ-OLD", formData, requestId));
            assertEquals(withExplicitTitle.getId(), sameTitleRes.getId());

            BusinessException diffTitleEx = assertThrows(BusinessException.class, () -> runtimeService.startInstance(
                    starter, new StartInstanceRequest(defId, "上海出差申请", "BIZ-OLD", formData, requestId)));
            assertEquals(409, diffTitleEx.getCode());

            // 2. 存量不带标题（系统默认标题）的旧请求：原样不带标题重试放行
            WfInstanceEntity withDefaultTitle = new WfInstanceEntity();
            withDefaultTitle.setId(UUID.randomUUID());
            withDefaultTitle.setTenantId("t1");
            withDefaultTitle.setDefinitionId(defId);
            withDefaultTitle.setVersion(1);
            withDefaultTitle.setStarterId("u1");
            withDefaultTitle.setStarterName("u1");
            withDefaultTitle.setFlowName("出差审批");
            withDefaultTitle.setTitle("u1 发起的「出差审批」");
            withDefaultTitle.setRequestId(requestId);
            withDefaultTitle.setRequestDigest(legacyDigest);
            withDefaultTitle.setStatus(WorkflowInstanceStatus.RUNNING.name());
            when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(withDefaultTitle);

            WfInstanceEntity defaultTitleRes = runtimeService.startInstance(
                    starter, new StartInstanceRequest(defId, "", "BIZ-OLD", formData, requestId));
            assertEquals(withDefaultTitle.getId(), defaultTitleRes.getId());
        } finally {
            com.cudx.cloud.common.security.UserContextHolder.clear();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void startInstance_blocksLegacyPublishedDefectiveGraphOnNewInstanceStart() {
        UUID defId = UUID.randomUUID();
        com.cudx.cloud.workflow.entity.WfDefinitionEntity def = new com.cudx.cloud.workflow.entity.WfDefinitionEntity();
        def.setId(defId);
        def.setTenantId("t1");
        def.setFlowCode("legacy_flow");
        def.setFlowName("历史缺陷流程");
        def.setStatus("PUBLISHED");
        def.setCurrentVersion(1);
        def.setDeleted(false);

        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setDefinitionId(defId);
        ver.setVersion(1);
        ver.setGraphJson("{\"legacy\":true}");
        ver.setFormSchema("[]");

        // 升级前已发布的 END 带出边缺陷图
        WorkflowGraph endWithOutgoing = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_1", "APPROVAL", "审批", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "end_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "end_1", "appr_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "appr_1", "end_2", null, "")
                )
        );
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(def);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);
        when(workflowEngine.parseGraph(ver.getGraphJson())).thenReturn(endWithOutgoing);

        UserContext starter = user("u1", false);
        BusinessException ex = assertThrows(BusinessException.class, () -> runtimeService.startInstance(
                starter, new StartInstanceRequest(defId, "发起测试", "BIZ-1", Map.of(), null)));
        assertEquals("workflow.definition.graph_end_node_outgoing_forbidden", ex.getMessageCode());
    }
}
