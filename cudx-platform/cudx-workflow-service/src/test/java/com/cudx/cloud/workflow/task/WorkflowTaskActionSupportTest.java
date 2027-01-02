package com.cudx.cloud.workflow.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.mybatis.handler.PostgresOffsetDateTimeTypeHandler;
import com.cudx.cloud.common.mybatis.handler.PostgresUuidTypeHandler;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.workflow.enums.AddSignMode;
import com.cudx.cloud.api.workflow.enums.ApprovalMode;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.listener.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WorkflowTaskActionSupport} 会签/或签/依次审批、转办、加签、驳回退回及越权拦截单元测试。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowTaskActionSupportTest {

    @Mock
    private WfDefinitionVersionMapper versionMapper;
    @Mock
    private WfInstanceMapper instanceMapper;
    @Mock
    private WfNodeExecutionMapper nodeExecutionMapper;
    @Mock
    private WfTaskMapper taskMapper;
    @Mock
    private WfControlledActionMapper controlledActionMapper;
    @Mock
    private WorkflowEngine workflowEngine;
    @Mock
    private WorkflowFormService workflowFormService;
    @Mock
    private WorkflowParticipantResolver participantResolver;
    @Mock
    private WorkflowListenerDispatcher listenerDispatcher;
    @Mock
    private NoticeSender noticeSender;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private WorkflowTaskActionSupport taskSupport;

    @BeforeAll
    static void initMybatisMeta() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.getTypeHandlerRegistry().register(UUID.class, new PostgresUuidTypeHandler());
        configuration.getTypeHandlerRegistry().register(
                java.time.OffsetDateTime.class, new PostgresOffsetDateTimeTypeHandler());
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, WfTaskEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfNodeExecutionEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfControlledActionEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfInstanceEntity.class);
    }

    @BeforeEach
    void setUp() {
        taskSupport = new WorkflowTaskActionSupport(
                versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                workflowEngine, workflowFormService, participantResolver,
                listenerDispatcher, noticeSender, objectMapper
        );
        taskSupport.setControlledActionMapper(controlledActionMapper);
        lenient().when(taskMapper.update(any())).thenReturn(1);
        lenient().when(nodeExecutionMapper.update(any())).thenReturn(1);
        lenient().when(controlledActionMapper.update(any())).thenReturn(1);
        lenient().when(participantResolver.resolveUserDisplayNames(any(), any())).thenAnswer(inv -> {
            java.util.Collection<String> ids = inv.getArgument(1);
            java.util.Map<String, String> resolved = new java.util.LinkedHashMap<>();
            if (ids != null) {
                for (String id : ids) {
                    if ("u-expert".equals(id)) {
                        resolved.put(id, "法务专家");
                    } else if ("u-c".equals(id)) {
                        resolved.put(id, "C");
                    }
                }
            }
            return resolved;
        });
    }

    @Test
    @DisplayName("非指定审批人办理待办任务时返回 403，已处理任务重复办理返回 400")
    void handleTask_rejectsUnauthorizedOrAlreadyHandledTask() {
        UserContext otherUser = user("u-other", "other", false);
        WfTaskEntity pendingTask = buildTask("u-approver-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        when(taskMapper.selectOne(any())).thenReturn(pendingTask);

        BusinessException forbidden = assertThrows(BusinessException.class,
                () -> taskSupport.handleTask(otherUser, pendingTask.getId(),
                        new HandleTaskRequest(TaskHandleAction.APPROVE, "同意", Map.of())));
        assertEquals(403, forbidden.getCode());

        WfTaskEntity doneTask = buildTask("u-approver-1", ApprovalMode.ANY, WorkflowTaskStatus.APPROVED, 1);
        when(taskMapper.selectOne(any())).thenReturn(doneTask);
        BusinessException badReq = assertThrows(BusinessException.class,
                () -> taskSupport.handleTask(user("u-approver-1", "a1", false), doneTask.getId(),
                        new HandleTaskRequest(TaskHandleAction.APPROVE, "重复同意", Map.of())));
        assertEquals(400, badReq.getCode());
    }

    @Test
    @DisplayName("或签（ANY）模式：一人同意后自动取消其余待办并唤醒引擎推进下一节点")
    void handleTask_anyModeCancelsSiblingsAndResumesEngine() {
        UserContext approver1 = user("u-1", "alice", false);
        WfTaskEntity t1 = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        WfTaskEntity t2 = buildTask("u-2", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 2);
        t2.setInstanceId(t1.getInstanceId());
        t2.setNodeExecutionId(t1.getNodeExecutionId());

        WfInstanceEntity instance = buildWaitingInstance(t1.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of());
        stubApprovalEnvironment(t1, instance, graph, List.of(t1, t2));

        taskSupport.handleTask(approver1, t1.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "或签通过", Map.of()));

        assertEquals(WorkflowTaskStatus.APPROVED.name(), t1.getStatus());
        assertEquals(WorkflowTaskStatus.CANCELLED.name(), t2.getStatus());
        verify(workflowEngine).resumeAfterNode(eq(instance), eq(graph), eq("approve-1"));
    }

    @Test
    @DisplayName("会签（ALL）模式：未达到通过比例时不推进流程，达到比例后取消剩余并推进")
    void handleTask_allModeEnforcesPassRatio() {
        UserContext approver1 = user("u-1", "alice", false);
        WfTaskEntity t1 = buildTask("u-1", ApprovalMode.ALL, WorkflowTaskStatus.PENDING, 1);
        WfTaskEntity t2 = buildTask("u-2", ApprovalMode.ALL, WorkflowTaskStatus.PENDING, 2);
        WfTaskEntity t3 = buildTask("u-3", ApprovalMode.ALL, WorkflowTaskStatus.PENDING, 3);
        t2.setInstanceId(t1.getInstanceId());
        t2.setNodeExecutionId(t1.getNodeExecutionId());
        t3.setInstanceId(t1.getInstanceId());
        t3.setNodeExecutionId(t1.getNodeExecutionId());

        WfInstanceEntity instance = buildWaitingInstance(t1.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of("passRatio", "60.0"));
        stubApprovalEnvironment(t1, instance, graph, List.of(t1, t2, t3));

        // 1/3 = 33% < 60%，不应推进
        taskSupport.handleTask(approver1, t1.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "第一票同意", Map.of()));
        verify(workflowEngine, never()).resumeAfterNode(any(), any(), any());

        // 第二人同意后 2/3 = 66.7% >= 60%，应取消 t3 并推进
        when(taskMapper.selectOne(any())).thenReturn(t2);
        taskSupport.handleTask(user("u-2", "bob", false), t2.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "第二票同意", Map.of()));
        assertEquals(WorkflowTaskStatus.CANCELLED.name(), t3.getStatus());
        verify(workflowEngine).resumeAfterNode(eq(instance), eq(graph), eq("approve-1"));
    }

    @Test
    @DisplayName("依次审批（SEQUENTIAL）模式：前一审批人通过后激活下一位 WAITING_TURN，不提前推进流程")
    void handleTask_sequentialModeActivatesNextTurn() {
        UserContext approver1 = user("u-1", "alice", false);
        WfTaskEntity t1 = buildTask("u-1", ApprovalMode.SEQUENTIAL, WorkflowTaskStatus.PENDING, 1);
        WfTaskEntity t2 = buildTask("u-2", ApprovalMode.SEQUENTIAL, WorkflowTaskStatus.WAITING_TURN, 2);
        t2.setInstanceId(t1.getInstanceId());
        t2.setNodeExecutionId(t1.getNodeExecutionId());

        WfInstanceEntity instance = buildWaitingInstance(t1.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of());
        stubApprovalEnvironment(t1, instance, graph, List.of(t1, t2));

        taskSupport.handleTask(approver1, t1.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "首轮通过", Map.of()));

        assertEquals(WorkflowTaskStatus.APPROVED.name(), t1.getStatus());
        assertEquals(WorkflowTaskStatus.PENDING.name(), t2.getStatus());
        verify(workflowEngine, never()).resumeAfterNode(any(), any(), any());
    }

    @Test
    @DisplayName("前加签（BEFORE）将当前任务挂起为 WAITING_TURN 并插入新的 PENDING 任务，转办禁止转给自己")
    void addSignAndTransfer_mutatesTaskChainCorrectly() {
        UserContext approver1 = user("u-1", "alice", false);
        WfTaskEntity task = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        when(taskMapper.selectOne(any())).thenReturn(task);

        BusinessException selfTransfer = assertThrows(BusinessException.class,
                () -> taskSupport.transferTask(approver1, task.getId(),
                        new TransferTaskRequest("u-1", "alice", "自转")));
        assertEquals(400, selfTransfer.getCode());

        taskSupport.addSignTask(approver1, task.getId(),
                new AddSignTaskRequest(AddSignMode.BEFORE, "u-expert", "法务专家", "请先审核"));

        assertEquals(WorkflowTaskStatus.WAITING_TURN.name(), task.getStatus());
        assertEquals(2, task.getSequenceOrder());
        ArgumentCaptor<WfTaskEntity> insertedCaptor = ArgumentCaptor.forClass(WfTaskEntity.class);
        verify(taskMapper).insert(insertedCaptor.capture());
        assertEquals("u-expert", insertedCaptor.getValue().getAssigneeId());
        assertEquals(WorkflowTaskStatus.PENDING.name(), insertedCaptor.getValue().getStatus());
        assertEquals(1, insertedCaptor.getValue().getSequenceOrder());
    }

    @Test
    @DisplayName("驳回退回至开始节点：作废在途待办、标记节点 RETURNED 并为发起人创建重提待办")
    void returnTask_toStartNodeCreatesStarterResubmitTask() {
        UserContext approver = user("u-1", "alice", false);
        WfTaskEntity task = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        WfInstanceEntity instance = buildWaitingInstance(task.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of("rejectStrategy", "TO_START"));

        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setGraphJson("{}");
        when(taskMapper.selectOne(any())).thenReturn(task);
        when(instanceMapper.selectById(instance.getId())).thenReturn(instance);
        when(versionMapper.selectOne(any())).thenReturn(ver);
        when(workflowEngine.parseGraph(any())).thenReturn(graph);

        WfNodeExecutionEntity startExec = new WfNodeExecutionEntity();
        startExec.setId(UUID.randomUUID());
        when(workflowEngine.pauseAtStartNode(eq(instance), any())).thenReturn(startExec);

        taskSupport.returnTask(approver, task.getId(), new ReturnTaskRequest("start", "金额填写有误，请修改后重提"));

        assertEquals(WorkflowTaskStatus.REJECTED.name(), task.getStatus());
        verify(taskMapper, atLeastOnce()).update(any());
        verify(nodeExecutionMapper, atLeastOnce()).update(any());
        verify(workflowEngine).pauseAtStartNode(eq(instance), any());
        ArgumentCaptor<WfTaskEntity> resubmitCaptor = ArgumentCaptor.forClass(WfTaskEntity.class);
        verify(taskMapper).insert(resubmitCaptor.capture());
        assertEquals(instance.getStarterId(), resubmitCaptor.getValue().getAssigneeId());
        assertEquals("start", resubmitCaptor.getValue().getNodeId());
    }

    @Test
    @DisplayName("并行分支驳回至上游审批节点：关闭同实例残留 WAITING/WAITING_JOIN 执行记录并清理 JOIN 脏变量")
    void returnTask_inParallelBranch_cancelsOtherActiveExecutionsAndClearsJoinVariables() {
        UserContext approver = user("u-3", "wangwu", false);
        WfTaskEntity task = buildTask("u-3", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        task.setNodeId("branch_b");
        WfInstanceEntity instance = buildWaitingInstance(task.getInstanceId());
        instance.setVariables(
                "{\"start\":{\"amount\":\"50000\"},\"join_1\":{\"mode\":\"JOIN\",\"arrivedBranches\":1,\"requiredBranches\":2}}");

        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", WorkflowNodeType.START.name(), "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("approve_head", WorkflowNodeType.APPROVAL.name(), "部门审批", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", WorkflowNodeType.PARALLEL.name(), "分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", WorkflowNodeType.APPROVAL.name(), "分支A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("branch_b", WorkflowNodeType.APPROVAL.name(), "分支B",
                                Map.of(), Map.of("rejectStrategy", "USER_SELECT")),
                        new WorkflowGraph.WorkflowNode("join_1", WorkflowNodeType.PARALLEL.name(), "汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL"))
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start", "approve_head", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "approve_head", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "branch_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "fork_1", "branch_b", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "branch_a", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e6", "branch_b", "join_1", null, "")
                )
        );
        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setGraphJson("{}");

        when(taskMapper.selectOne(any())).thenReturn(task);
        when(instanceMapper.selectById(instance.getId())).thenReturn(instance);
        when(versionMapper.selectOne(any())).thenReturn(ver);
        when(workflowEngine.parseGraph(any())).thenReturn(graph);

        taskSupport.returnTask(approver, task.getId(), new ReturnTaskRequest("approve_head", "退回重审"));

        verify(nodeExecutionMapper, atLeastOnce()).update(any());
        verify(workflowEngine).jumpToNode(eq(instance), eq(graph), eq("approve_head"));
        assertEquals("{\"start\":{\"amount\":\"50000\"}}", instance.getVariables());
    }

    @Test
    @DisplayName("并发审批同一待办时，未抢占到 PENDING 状态更新权的请求返回 409 且不推进流程")
    void handleTask_concurrentUpdateConflict_throws409WithoutSideEffects() {
        UserContext approver = user("u-1", "alice", false);
        WfTaskEntity t1 = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        WfInstanceEntity instance = buildWaitingInstance(t1.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of());
        stubApprovalEnvironment(t1, instance, graph, List.of(t1));
        when(taskMapper.update(any())).thenReturn(0);

        BusinessException conflict = assertThrows(BusinessException.class,
                () -> taskSupport.handleTask(approver, t1.getId(),
                        new HandleTaskRequest(TaskHandleAction.APPROVE, "并发同意", Map.of())));
        assertEquals(409, conflict.getCode());
        verify(workflowEngine, never()).resumeAfterNode(any(), any(), any());
    }

    @Test
    @DisplayName("依次审批后加签 C 时，将原后续审批人 B 序号后移为 3，保证 A(1) -> C(2) -> B(3) 严格顺序")
    void addSignTask_afterModeShiftsTrailingWaitingTurnOrder() {
        UserContext userA = user("u-a", "A", false);
        WfTaskEntity taskA = buildTask("u-a", ApprovalMode.SEQUENTIAL, WorkflowTaskStatus.PENDING, 1);
        WfTaskEntity taskB = buildTask("u-b", ApprovalMode.SEQUENTIAL, WorkflowTaskStatus.WAITING_TURN, 2);
        taskB.setInstanceId(taskA.getInstanceId());
        taskB.setNodeExecutionId(taskA.getNodeExecutionId());

        when(taskMapper.selectOne(any())).thenReturn(taskA);
        when(taskMapper.selectList(any())).thenReturn(List.of(taskB));

        taskSupport.addSignTask(userA, taskA.getId(), new AddSignTaskRequest(AddSignMode.AFTER, "u-c", "C", "补充审批"));

        assertEquals(3, taskB.getSequenceOrder());
        ArgumentCaptor<WfTaskEntity> insertedCaptor = ArgumentCaptor.forClass(WfTaskEntity.class);
        verify(taskMapper).insert(insertedCaptor.capture());
        assertEquals("u-c", insertedCaptor.getValue().getAssigneeId());
        assertEquals(2, insertedCaptor.getValue().getSequenceOrder());
        assertEquals(WorkflowTaskStatus.WAITING_TURN.name(), insertedCaptor.getValue().getStatus());
    }

    @Test
    @DisplayName("依次审批前加签 C 时，原审批人 A 后移为 2 且后续审批人 B 后移为 3，保证 C(1) -> A(2) -> B(3)")
    void addSignTask_beforeModeShiftsCurrentAndTrailingWaitingTurnOrder() {
        UserContext userA = user("u-a", "A", false);
        WfTaskEntity taskA = buildTask("u-a", ApprovalMode.SEQUENTIAL, WorkflowTaskStatus.PENDING, 1);
        WfTaskEntity taskB = buildTask("u-b", ApprovalMode.SEQUENTIAL, WorkflowTaskStatus.WAITING_TURN, 2);
        taskB.setInstanceId(taskA.getInstanceId());
        taskB.setNodeExecutionId(taskA.getNodeExecutionId());

        when(taskMapper.selectOne(any())).thenReturn(taskA);
        when(taskMapper.selectList(any())).thenReturn(List.of(taskB));

        taskSupport.addSignTask(userA, taskA.getId(), new AddSignTaskRequest(AddSignMode.BEFORE, "u-c", "C", "先请C把关"));

        assertEquals(2, taskA.getSequenceOrder());
        assertEquals(3, taskB.getSequenceOrder());
        ArgumentCaptor<WfTaskEntity> insertedCaptor = ArgumentCaptor.forClass(WfTaskEntity.class);
        verify(taskMapper).insert(insertedCaptor.capture());
        assertEquals("u-c", insertedCaptor.getValue().getAssigneeId());
        assertEquals(1, insertedCaptor.getValue().getSequenceOrder());
        assertEquals(WorkflowTaskStatus.PENDING.name(), insertedCaptor.getValue().getStatus());
    }

    @Test
    @DisplayName("实例已处于 FAILED 状态时，遗留待办超时到期不会将实例覆写为 REJECTED")
    void expireAndRejectTask_doesNotOverwriteFailedInstance() {
        WfTaskEntity staleTask = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        staleTask.setDueAt(java.time.OffsetDateTime.now().minusMinutes(5));
        WfInstanceEntity failedInstance = buildWaitingInstance(staleTask.getInstanceId());
        failedInstance.setStatus(WorkflowInstanceStatus.FAILED.name());

        when(taskMapper.selectById(staleTask.getId())).thenReturn(staleTask);
        when(instanceMapper.selectById(staleTask.getInstanceId())).thenReturn(failedInstance);

        boolean expired = taskSupport.expireAndRejectTask(staleTask.getId(), "审批超时");

        assertFalse(expired);
        verify(instanceMapper, never()).update(any());
        verify(taskMapper, atLeastOnce()).update(any());
    }

    @Test
    @DisplayName("并行驳回时联动取消同实例其他分支尚未执行的受控外部动作")
    void returnTask_cancelsOtherBranchControlledActions() {
        UserContext approver = user("u-1", "alice", false);
        WfTaskEntity task = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        WfInstanceEntity instance = buildWaitingInstance(task.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of("rejectStrategy", "TO_START"));
        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setGraphJson("{}");
        version.setFormSchema("[]");

        when(taskMapper.selectOne(any())).thenReturn(task);
        when(instanceMapper.selectById(instance.getId())).thenReturn(instance);
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(workflowEngine.parseGraph(any())).thenReturn(graph);
        WfNodeExecutionEntity startExec = new WfNodeExecutionEntity();
        startExec.setId(UUID.randomUUID());
        when(workflowEngine.pauseAtStartNode(eq(instance), any())).thenReturn(startExec);

        taskSupport.returnTask(approver, task.getId(), new ReturnTaskRequest("start", "资料不完整"));

        verify(controlledActionMapper, atLeastOnce()).update(any());
    }

    @Test
    @DisplayName("存在在途 EXECUTING 受控外部动作时，并行驳回返回 409 阻断且不篡改任务与实例状态")
    void returnTask_blockedWhenInflightControlledActionExists() {
        UserContext approver = user("u-1", "alice", false);
        WfTaskEntity task = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        WfInstanceEntity instance = buildWaitingInstance(task.getInstanceId());
        WfControlledActionEntity inflight = new WfControlledActionEntity();
        inflight.setId(UUID.randomUUID());
        inflight.setInstanceId(instance.getId());
        inflight.setStatus(ControlledActionStatus.EXECUTING.name());

        when(taskMapper.selectOne(any())).thenReturn(task);
        when(instanceMapper.selectById(instance.getId())).thenReturn(instance);
        when(controlledActionMapper.lockAllByInstanceIdForUpdate(instance.getId())).thenReturn(List.of(inflight));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> taskSupport.returnTask(approver, task.getId(), new ReturnTaskRequest("start", "退回")));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.task.return_blocked_by_active_action", ex.getMessageCode());
        verify(taskMapper, never()).update(any());
    }

    @Test
    @DisplayName("存在在途 EXECUTING 受控外部动作时，超时任务跳过自动驳回，不覆写实例为 REJECTED")
    void expireAndRejectTask_skipsWhenInflightControlledActionExists() {
        WfTaskEntity dueTask = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        dueTask.setDueAt(java.time.OffsetDateTime.now().minusMinutes(5));
        WfInstanceEntity waitingInstance = buildWaitingInstance(dueTask.getInstanceId());
        WfControlledActionEntity inflight = new WfControlledActionEntity();
        inflight.setId(UUID.randomUUID());
        inflight.setInstanceId(waitingInstance.getId());
        inflight.setStatus(ControlledActionStatus.EXECUTING.name());

        when(taskMapper.selectById(dueTask.getId())).thenReturn(dueTask);
        when(instanceMapper.selectById(dueTask.getInstanceId())).thenReturn(waitingInstance);
        when(controlledActionMapper.lockAllByInstanceIdForUpdate(waitingInstance.getId())).thenReturn(List.of(inflight));

        boolean expired = taskSupport.expireAndRejectTask(dueTask.getId(), "超时");

        assertFalse(expired);
        verify(instanceMapper, never()).update(any());
        verify(taskMapper, never()).update(any());
    }

    @Test
    @DisplayName("前置受控外部动作已 CONFIRMED 生效后，后续审批节点点击同意可正常通过推进流程")
    void handleTask_allowsApproveAfterPreviousControlledActionConfirmed() {
        UserContext approver = user("u-2", "bob", false);
        WfTaskEntity nextTask = buildTask("u-2", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        WfInstanceEntity instance = buildWaitingInstance(nextTask.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of());
        stubApprovalEnvironment(nextTask, instance, graph, List.of(nextTask));

        WfControlledActionEntity confirmed = new WfControlledActionEntity();
        confirmed.setId(UUID.randomUUID());
        confirmed.setInstanceId(instance.getId());
        confirmed.setStatus(ControlledActionStatus.CONFIRMED.name());
        lenient().when(controlledActionMapper.lockAllByInstanceIdForUpdate(instance.getId()))
                .thenReturn(List.of(confirmed));

        taskSupport.handleTask(approver, nextTask.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "同意继续", Map.of()));

        assertEquals(WorkflowTaskStatus.APPROVED.name(), nextTask.getStatus());
        verify(workflowEngine).resumeAfterNode(eq(instance), eq(graph), eq("approve-1"));
    }

    @Test
    @DisplayName("普通审批已超期时，系统超时自动通过入口 autoApproveOverdueTask 可正常通过并推进流程")
    void autoApproveOverdueTask_succeedsForOverdueNormalTask() {
        UserContext sysUser = user("u-1", "系统超时调度", true);
        WfTaskEntity overdueTask = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        overdueTask.setDueAt(java.time.OffsetDateTime.now().minusHours(2));
        WfInstanceEntity instance = buildWaitingInstance(overdueTask.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of("timeoutAction", "AUTO_APPROVE"));
        stubApprovalEnvironment(overdueTask, instance, graph, List.of(overdueTask));

        taskSupport.autoApproveOverdueTask(sysUser, overdueTask.getId(), "审批超时，系统自动通过");

        assertEquals(WorkflowTaskStatus.APPROVED.name(), overdueTask.getStatus());
        verify(workflowEngine).resumeAfterNode(eq(instance), eq(graph), eq("approve-1"));
    }

    /** 旧调度在实例锁前后读到不同快照，转人工后必须停止自动通过。 */
    @Test
    void autoApproveOverdueTask_rechecksDeadlineAfterLock() {
        UserContext sysUser = user("u-1", "系统超时调度", true);
        WfTaskEntity expired = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        expired.setDueAt(java.time.OffsetDateTime.now().minusHours(1));
        WfTaskEntity manual = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        manual.setId(expired.getId());
        manual.setInstanceId(expired.getInstanceId());
        manual.setDueAt(null);
        when(taskMapper.selectOne(any())).thenReturn(expired, manual);
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> taskSupport.autoApproveOverdueTask(sysUser, expired.getId(), "超时自动通过"));
        assertEquals("workflow.task.already_handled_conflict", conflict.getMessageCode());
        verify(instanceMapper).lockInstanceExclusive(expired.getInstanceId());
        verify(taskMapper, never()).update(any());
    }

    /** 即使已经超时，普通催办策略也不能由调度直接通过。 */
    @Test
    void autoApproveOverdueTask_checksCurrentStrategy() {
        UserContext sysUser = user("u-1", "系统超时调度", true);
        WfTaskEntity task = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        task.setDueAt(java.time.OffsetDateTime.now().minusHours(1));
        WfInstanceEntity instance = buildWaitingInstance(task.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of("timeoutAction", "REMIND"));
        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setGraphJson("{}");
        when(taskMapper.selectOne(any())).thenReturn(task);
        when(instanceMapper.selectById(instance.getId())).thenReturn(instance);
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(workflowEngine.parseGraph(any())).thenReturn(graph);
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> taskSupport.autoApproveOverdueTask(sysUser, task.getId(), "超时自动通过"));
        assertEquals("workflow.task.already_handled_conflict", conflict.getMessageCode());
        verify(taskMapper, never()).update(any());
    }

    @Test
    @DisplayName("配置 REMIND 仅催办策略的审批任务逾期后，审批人仍可正常人工点击同意办理")
    void handleTask_allowsManualApproveWhenOverdueUnderRemindPolicy() {
        UserContext approver = user("u-1", "alice", false);
        WfTaskEntity overdueRemindTask = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        overdueRemindTask.setDueAt(java.time.OffsetDateTime.now().minusHours(3));
        WfInstanceEntity instance = buildWaitingInstance(overdueRemindTask.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of("timeoutAction", "REMIND"));
        stubApprovalEnvironment(overdueRemindTask, instance, graph, List.of(overdueRemindTask));

        taskSupport.handleTask(approver, overdueRemindTask.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "逾期补办同意", Map.of()));

        assertEquals(WorkflowTaskStatus.APPROVED.name(), overdueRemindTask.getStatus());
        verify(workflowEngine).resumeAfterNode(eq(instance), eq(graph), eq("approve-1"));
    }

    @Test
    @DisplayName("或签（ANY）前加签：B 先同意不会错误唤醒 A，C 同意才唤醒 A 且不提前推进")
    void anyMode_beforeAddSign_isolatesParallelChains() {
        UserContext userA = user("u-a", "A", false);
        UserContext userB = user("u-b", "B", false);
        WfTaskEntity taskA = buildTask("u-a", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        WfTaskEntity taskB = buildTask("u-b", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 2);
        taskB.setInstanceId(taskA.getInstanceId());
        taskB.setNodeExecutionId(taskA.getNodeExecutionId());

        WfNodeExecutionEntity nodeExec = new WfNodeExecutionEntity();
        nodeExec.setId(taskA.getNodeExecutionId());
        nodeExec.setOutputData("{}");
        when(nodeExecutionMapper.selectById(taskA.getNodeExecutionId())).thenReturn(nodeExec);
        when(taskMapper.selectOne(any())).thenReturn(taskA);

        // A 前加签给 C：记录 C -> A 唤醒链
        taskSupport.addSignTask(userA, taskA.getId(), new AddSignTaskRequest(AddSignMode.BEFORE, "u-c", "C", "请先审"));
        ArgumentCaptor<WfTaskEntity> insertedCaptor = ArgumentCaptor.forClass(WfTaskEntity.class);
        verify(taskMapper).insert(insertedCaptor.capture());
        WfTaskEntity taskC = insertedCaptor.getValue();
        assertEquals(WorkflowTaskStatus.WAITING_TURN.name(), taskA.getStatus());

        // 场景 1：C 先同意 -> 精准唤醒 A（变为 PENDING），节点不提前推进
        WfInstanceEntity instance = buildWaitingInstance(taskA.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of());
        stubApprovalEnvironment(taskC, instance, graph, List.of(taskC, taskA, taskB));
        taskSupport.handleTask(user("u-c", "C", false), taskC.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "C同意", Map.of()));
        assertEquals(WorkflowTaskStatus.PENDING.name(), taskA.getStatus());
        verify(workflowEngine, never()).resumeAfterNode(any(), any(), any());

        // 场景 2：复原为 C=PENDING, A=WAITING_TURN, B=PENDING，B 先同意 -> 直接完成或签并取消 A 与 C，绝不唤醒 A
        taskC.setStatus(WorkflowTaskStatus.PENDING.name());
        taskA.setStatus(WorkflowTaskStatus.WAITING_TURN.name());
        stubApprovalEnvironment(taskB, instance, graph, List.of(taskC, taskA, taskB));
        taskSupport.handleTask(userB, taskB.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "B直接同意", Map.of()));
        assertEquals(WorkflowTaskStatus.APPROVED.name(), taskB.getStatus());
        assertEquals(WorkflowTaskStatus.CANCELLED.name(), taskA.getStatus());
        assertEquals(WorkflowTaskStatus.CANCELLED.name(), taskC.getStatus());
        verify(workflowEngine).resumeAfterNode(eq(instance), eq(graph), eq("approve-1"));
    }

    @Test
    @DisplayName("会签（ALL）前加签：B 先同意不得跨链唤醒 A，只有前加签人 C 同意才唤醒 A")
    void allMode_beforeAddSign_bApproveDoesNotWakeUpA() {
        UserContext userA = user("u-a", "A", false);
        UserContext userB = user("u-b", "B", false);
        WfTaskEntity taskA = buildTask("u-a", ApprovalMode.ALL, WorkflowTaskStatus.PENDING, 1);
        WfTaskEntity taskB = buildTask("u-b", ApprovalMode.ALL, WorkflowTaskStatus.PENDING, 2);
        taskB.setInstanceId(taskA.getInstanceId());
        taskB.setNodeExecutionId(taskA.getNodeExecutionId());

        WfNodeExecutionEntity nodeExec = new WfNodeExecutionEntity();
        nodeExec.setId(taskA.getNodeExecutionId());
        nodeExec.setOutputData("{}");
        when(nodeExecutionMapper.selectById(taskA.getNodeExecutionId())).thenReturn(nodeExec);
        when(taskMapper.selectOne(any())).thenReturn(taskA);

        taskSupport.addSignTask(userA, taskA.getId(), new AddSignTaskRequest(AddSignMode.BEFORE, "u-c", "C", "会签前加签"));
        ArgumentCaptor<WfTaskEntity> insertedCaptor = ArgumentCaptor.forClass(WfTaskEntity.class);
        verify(taskMapper).insert(insertedCaptor.capture());
        WfTaskEntity taskC = insertedCaptor.getValue();

        WfInstanceEntity instance = buildWaitingInstance(taskA.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of("passRatio", 100));
        stubApprovalEnvironment(taskB, instance, graph, List.of(taskC, taskA, taskB));

        // B 先同意：A 必须保持 WAITING_TURN，绝不能被跨链唤醒
        taskSupport.handleTask(userB, taskB.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "B同意", Map.of()));
        assertEquals(WorkflowTaskStatus.WAITING_TURN.name(), taskA.getStatus());
        verify(workflowEngine, never()).resumeAfterNode(any(), any(), any());

        // 校验写回 output_data JSONB 列时显式绑定 PgJsonbStringTypeHandler，避免 PostgreSQL 42804 报错
        @SuppressWarnings("unchecked")
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<WfNodeExecutionEntity>> wrapperCaptor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(nodeExecutionMapper, atLeastOnce()).update(wrapperCaptor.capture());
        String sqlSet = wrapperCaptor.getValue().getSqlSet();
        org.junit.jupiter.api.Assertions.assertTrue(
                sqlSet != null && sqlSet.contains("typeHandler=" + PgJsonbStringTypeHandler.class.getName()),
                "output_data 更新必须指定 PgJsonbStringTypeHandler，实际 sqlSet=" + sqlSet);
    }

    @Test
    @DisplayName("转办或加签指定不存在的接收人时，即使前端传入显示名称也拒绝派单并返回 400")
    void transferAndAddSign_rejectsUnverifiedTargetUserEvenWithProvidedName() {
        UserContext approver = user("u-1", "alice", false);
        WfTaskEntity task = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        when(taskMapper.selectOne(any())).thenReturn(task);

        BusinessException transferEx = assertThrows(BusinessException.class,
                () -> taskSupport.transferTask(approver, task.getId(),
                        new TransferTaskRequest("u-ghost-999", "伪造用户", "请处理")));
        assertEquals(400, transferEx.getCode());
        assertEquals("workflow.task.target_user_not_found", transferEx.getMessageCode());

        BusinessException addSignEx = assertThrows(BusinessException.class,
                () -> taskSupport.addSignTask(approver, task.getId(),
                        new AddSignTaskRequest(AddSignMode.BEFORE, "u-ghost-999", "伪造用户", "请先审")));
        assertEquals(400, addSignEx.getCode());
        assertEquals("workflow.task.target_user_not_found", addSignEx.getMessageCode());

        assertEquals(WorkflowTaskStatus.PENDING.name(), task.getStatus());
        verify(taskMapper, never()).insert(any(WfTaskEntity.class));
        verify(taskMapper, never()).update(any());
    }

    @Test
    @DisplayName("超时自动驳回：更新 current_node_ids JSONB 绑定 PgJsonbStringTypeHandler，且仅阻塞在途/未完成回写动作")
    void expireAndRejectTask_bindsJsonbTypeHandlerAndAllowsCompletedWritebackAction() {
        com.cudx.cloud.workflow.mapper.WfControlledActionMapper actionMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfControlledActionMapper.class);
        taskSupport.setControlledActionMapper(actionMapper);

        WfTaskEntity overdueTask = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        overdueTask.setDueAt(java.time.OffsetDateTime.now().minusMinutes(10));
        WfInstanceEntity instance = buildWaitingInstance(overdueTask.getInstanceId());
        WfNodeExecutionEntity nodeExec = new WfNodeExecutionEntity();
        nodeExec.setId(overdueTask.getNodeExecutionId());
        nodeExec.setStatus("WAITING");

        when(taskMapper.selectById(overdueTask.getId())).thenReturn(overdueTask);
        when(instanceMapper.selectById(overdueTask.getInstanceId())).thenReturn(instance);
        when(nodeExecutionMapper.selectById(overdueTask.getNodeExecutionId())).thenReturn(nodeExec);
        when(taskMapper.update(any())).thenReturn(1);

        // 1. 同实例存在 CONFIRMED 但本地回写仍是 PENDING 的动作 -> 必须跳过超时自动驳回
        com.cudx.cloud.workflow.entity.WfControlledActionEntity pendingWriteback =
                new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        pendingWriteback.setStatus(com.cudx.cloud.api.workflow.enums.ControlledActionStatus.CONFIRMED.name());
        pendingWriteback.setWritebackStatus("PENDING");
        when(actionMapper.lockAllByInstanceIdForUpdate(overdueTask.getInstanceId()))
                .thenReturn(List.of(pendingWriteback));

        org.junit.jupiter.api.Assertions.assertFalse(
                taskSupport.expireAndRejectTask(overdueTask.getId(), "审批超时"));
        verify(instanceMapper, never()).update(any());

        // 2. 上游动作已 CONFIRMED 且 writebackStatus=DONE -> 放行超时自动驳回，且 current_node_ids 绑定 JSONB TypeHandler
        com.cudx.cloud.workflow.entity.WfControlledActionEntity doneAction =
                new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        doneAction.setStatus(com.cudx.cloud.api.workflow.enums.ControlledActionStatus.CONFIRMED.name());
        doneAction.setWritebackStatus("DONE");
        when(actionMapper.lockAllByInstanceIdForUpdate(overdueTask.getInstanceId()))
                .thenReturn(List.of(doneAction));

        org.junit.jupiter.api.Assertions.assertTrue(
                taskSupport.expireAndRejectTask(overdueTask.getId(), "审批超时"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<WfInstanceEntity>> instCaptor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(instanceMapper).update(instCaptor.capture());
        String sqlSet = instCaptor.getValue().getSqlSet();
        org.junit.jupiter.api.Assertions.assertTrue(
                sqlSet != null && sqlSet.contains("typeHandler=" + PgJsonbStringTypeHandler.class.getName()),
                "current_node_ids 更新必须指定 PgJsonbStringTypeHandler，实际 sqlSet=" + sqlSet);
    }

    @Test
    @DisplayName("绑定受控动作的审批节点：人工通过转入 WAITING_ACTION 时，仅触发 TASK_APPROVED，不提前触发 NODE_COMPLETE")
    void handleTask_controlledActionApprovalDoesNotDispatchNodeCompleteBeforeActionFinishes() {
        UserContext approver = user("u-1", "alice", false);
        WfTaskEntity task = buildTask("u-1", ApprovalMode.ANY, WorkflowTaskStatus.PENDING, 1);
        task.setActionId(UUID.randomUUID());
        WfInstanceEntity instance = buildWaitingInstance(task.getInstanceId());
        WorkflowGraph graph = simpleApprovalGraph(Map.of());
        stubApprovalEnvironment(task, instance, graph, List.of(task));
        when(nodeExecutionMapper.update(any())).thenReturn(1);

        taskSupport.handleTask(approver, task.getId(),
                new HandleTaskRequest(TaskHandleAction.APPROVE, "同意执行动作", Map.of()));

        verify(workflowEngine).refreshWaitingStateForControlledAction(eq(instance));
        verify(listenerDispatcher).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null
                        && ctx.eventType() == com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType.TASK_APPROVED));
        verify(listenerDispatcher, never()).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null
                        && ctx.eventType() == com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType.NODE_COMPLETE));
    }

    private void stubApprovalEnvironment(
            WfTaskEntity task,
            WfInstanceEntity instance,
            WorkflowGraph graph,
            List<WfTaskEntity> siblings
    ) {
        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setGraphJson("{}");
        version.setFormSchema("[]");

        when(taskMapper.selectOne(any())).thenReturn(task);
        when(instanceMapper.selectById(instance.getId())).thenReturn(instance);
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(workflowEngine.parseGraph(any())).thenReturn(graph);
        when(workflowFormService.mergeAndValidateForApproval(any()))
                .thenReturn(new WorkflowFormService.FormMergeResult(Map.of(), List.of()));
        lenient().when(taskMapper.selectList(any())).thenReturn(siblings);
    }

    private WorkflowGraph simpleApprovalGraph(Map<String, Object> approvalConfig) {
        return new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", WorkflowNodeType.START.name(), "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("approve-1", WorkflowNodeType.APPROVAL.name(), "审批节点", Map.of(), approvalConfig),
                        new WorkflowGraph.WorkflowNode("end", WorkflowNodeType.END.name(), "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start", "approve-1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "approve-1", "end", null, "")
                )
        );
    }

    private WfInstanceEntity buildWaitingInstance(UUID instanceId) {
        WfInstanceEntity instance = new WfInstanceEntity();
        instance.setId(instanceId);
        instance.setTenantId("default");
        instance.setDefinitionId(UUID.randomUUID());
        instance.setVersion(1);
        instance.setFlowName("费用报销");
        instance.setTitle("差旅费报销申请");
        instance.setStarterId("u-starter");
        instance.setStarterName("发起人");
        instance.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        instance.setFormData("{}");
        instance.setVariables("{}");
        return instance;
    }

    private WfTaskEntity buildTask(String assigneeId, ApprovalMode mode, WorkflowTaskStatus status, int seq) {
        WfTaskEntity task = new WfTaskEntity();
        task.setId(UUID.randomUUID());
        task.setTenantId("default");
        task.setInstanceId(UUID.randomUUID());
        task.setNodeExecutionId(UUID.randomUUID());
        task.setFlowName("费用报销");
        task.setInstanceTitle("差旅费报销申请");
        task.setStarterName("发起人");
        task.setNodeId("approve-1");
        task.setNodeName("审批节点");
        task.setAssigneeId(assigneeId);
        task.setAssigneeName("审批人-" + assigneeId);
        task.setApprovalMode(mode.name());
        task.setSequenceOrder(seq);
        task.setStatus(status.name());
        return task;
    }

    private UserContext user(String id, String username, boolean admin) {
        return new UserContext(
                id, username, "default",
                admin ? Set.of("ADMIN") : Set.of("USER"),
                Set.of(), admin, null, null,
                admin ? DataScopeType.ALL : DataScopeType.SELF, Set.of()
        );
    }
}
