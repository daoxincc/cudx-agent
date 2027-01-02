package com.cudx.cloud.workflow.engine;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.listener.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WorkflowEngine} DAG 工作流状态机推进、条件分支、人工挂起/唤醒、并行收敛与防环保护单元测试。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowEngineTest {

    @Mock
    private WfInstanceMapper instanceMapper;
    @Mock
    private WfNodeExecutionMapper nodeExecutionMapper;
    @Mock
    private WfTaskMapper taskMapper;
    @Mock
    private WfControlledActionMapper controlledActionMapper;
    @Mock
    private WorkflowListenerDispatcher listenerDispatcher;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private WorkflowEngine engine;

    @BeforeAll
    static void initMybatisMeta() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, WfInstanceEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfNodeExecutionEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfTaskEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfControlledActionEntity.class);
    }

    @BeforeEach
    void setUp() {
        NodeExecutor startExec = stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of()));
        NodeExecutor conditionExec = stubExecutor(WorkflowNodeType.CONDITION,
                ctx -> NodeExecutionResult.continueBranch("high", Map.of("matched", "high")));
        NodeExecutor approvalExec = stubExecutor(WorkflowNodeType.APPROVAL,
                ctx -> NodeExecutionResult.waitHuman(Map.of("pending", true)));
        NodeExecutor endExec = stubExecutor(WorkflowNodeType.END,
                ctx -> NodeExecutionResult.completeWorkflow(Map.of("done", true)));

        engine = new WorkflowEngine(
                List.of(startExec, conditionExec, approvalExec, endExec),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        engine.setTaskMapper(taskMapper);
        engine.setControlledActionMapper(controlledActionMapper);
    }

    @Test
    @DisplayName("START -> CONDITION -> END 按分支句柄自动推进并完成流程，输出写入实例变量")
    void start_advancesConditionBranchToCompleted() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("cond", WorkflowNodeType.CONDITION, "金额分支"),
                        node("end-high", WorkflowNodeType.END, "高额结束"),
                        node("end-low", WorkflowNodeType.END, "低额结束")
                ),
                List.of(
                        edge("e1", "start", "cond", null),
                        edge("e2", "cond", "end-high", "high"),
                        edge("e3", "cond", "end-low", "low")
                )
        );
        WfInstanceEntity instance = buildInstance();

        engine.start(instance, graph);

        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        assertEquals("[]", instance.getCurrentNodeIds());
        assertNotNull(instance.getFinishedAt());
        assertTrue(instance.getVariables().contains("\"matched\":\"high\""));
        verify(instanceMapper, atLeastOnce()).update(any());
    }

    @Test
    @DisplayName("遇到人工审批节点挂起为 WAITING_HUMAN，审批通过调用 resumeAfterNode 唤醒并推进至完成")
    void startAndResume_handlesHumanApprovalLifecycle() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("approve-1", WorkflowNodeType.APPROVAL, "主管审批"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "approve-1", null),
                        edge("e2", "approve-1", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();

        engine.start(instance, graph);
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        assertTrue(instance.getCurrentNodeIds().contains("approve-1"));

        engine.resumeAfterNode(instance, graph, "approve-1");
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        assertEquals("[]", instance.getCurrentNodeIds());
    }

    @Test
    @DisplayName("并行双审批分支挂起时，仅完成其一保持 WAITING_HUMAN，全部完成后收敛为 COMPLETED")
    void resumeAfterNode_waitsForSiblingParallelHumanNodes() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("approve-a", WorkflowNodeType.APPROVAL, "法务审批"),
                        node("approve-b", WorkflowNodeType.APPROVAL, "财务审批")
                ),
                List.of(
                        edge("e1", "start", "approve-a", null),
                        edge("e2", "start", "approve-b", null)
                )
        );
        WfInstanceEntity instance = buildInstance();

        engine.start(instance, graph);
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        assertTrue(instance.getCurrentNodeIds().contains("approve-a"));
        assertTrue(instance.getCurrentNodeIds().contains("approve-b"));

        engine.resumeAfterNode(instance, graph, "approve-a");
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        assertEquals("[\"approve-b\"]", instance.getCurrentNodeIds());

        engine.resumeAfterNode(instance, graph, "approve-b");
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
    }

    @Test
    @DisplayName("存在死循环连线时触发最大步数保护并标记实例 FAILED")
    void start_failsWhenExceedingMaxExecutionSteps() {
        WorkflowGraph cyclicGraph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("cond-a", WorkflowNodeType.CONDITION, "循环节点A"),
                        node("cond-b", WorkflowNodeType.CONDITION, "循环节点B")
                ),
                List.of(
                        edge("e1", "start", "cond-a", null),
                        edge("e2", "cond-a", "cond-b", "high"),
                        edge("e3", "cond-b", "cond-a", "high")
                )
        );
        WfInstanceEntity instance = buildInstance();

        engine.start(instance, cyclicGraph);

        assertEquals(WorkflowInstanceStatus.FAILED.name(), instance.getStatus());
        assertTrue(instance.getErrorMessage().contains("死循环"));
    }

    @Test
    @DisplayName("节点执行抛出异常时标记节点与实例为 FAILED 并记录错误原因")
    void start_marksFailedOnExecutorException() {
        NodeExecutor failingExec = stubExecutor(WorkflowNodeType.CONDITION, ctx -> {
            throw new IllegalStateException("规则表达式解析异常");
        });
        WorkflowEngine failingEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        failingExec
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("cond", WorkflowNodeType.CONDITION, "异常网关")
                ),
                List.of(edge("e1", "start", "cond", null))
        );
        WfInstanceEntity instance = buildInstance();

        failingEngine.start(instance, graph);

        assertEquals(WorkflowInstanceStatus.FAILED.name(), instance.getStatus());
        assertTrue(instance.getErrorMessage().contains("规则表达式解析异常"));
        verify(nodeExecutionMapper, atLeastOnce()).update(any(LambdaUpdateWrapper.class));
    }

    @Test
    @DisplayName("pauseAtStartNode 挂起在开始节点等待重提，jumpToNode 可重置状态并从目标节点推进")
    void pauseAtStartNodeAndJumpToNode_transitionsStateProperly() {
        WorkflowGraph.WorkflowNode startNode = node("start", WorkflowNodeType.START, "发起节点");
        WorkflowGraph graph = new WorkflowGraph(
                List.of(startNode, node("end", WorkflowNodeType.END, "结束")),
                List.of(edge("e1", "start", "end", null))
        );
        WfInstanceEntity instance = buildInstance();

        WfNodeExecutionEntity exec = engine.pauseAtStartNode(instance, startNode);
        assertEquals("WAITING", exec.getStatus());
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        assertEquals("[\"start\"]", instance.getCurrentNodeIds());

        engine.jumpToNode(instance, graph, "end");
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
    }

    @Test
    @DisplayName("WF-41 延伸：条件节点返回 null 或空白分支句柄时立即标记失败并停止推进，不选中全部出边")
    void start_failsWhenConditionReturnsNullOrBlankBranchHandle() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("cond", WorkflowNodeType.CONDITION, "金额分支"),
                        node("end-yes", WorkflowNodeType.END, "是结束"),
                        node("end-no", WorkflowNodeType.END, "否结束")
                ),
                List.of(
                        edge("e1", "start", "cond", null),
                        edge("e2", "cond", "end-yes", "yes"),
                        edge("e3", "cond", "end-no", "no")
                )
        );
        java.util.List<String> executedEnds = new java.util.ArrayList<>();
        NodeExecutor trackingEnd = stubExecutor(WorkflowNodeType.END, ctx -> {
            executedEnds.add(ctx.node().id());
            return NodeExecutionResult.completeWorkflow(Map.of("done", true));
        });

        // 1. 条件执行器返回 null 分支句柄（continueWith）
        WorkflowEngine nullHandleEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.CONDITION, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        trackingEnd
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WfInstanceEntity nullInstance = buildInstance();
        nullHandleEngine.start(nullInstance, graph);
        assertEquals(WorkflowInstanceStatus.FAILED.name(), nullInstance.getStatus());
        assertTrue(nullInstance.getErrorMessage().contains("未返回有效的分支标识"));
        assertTrue(executedEnds.isEmpty());

        // 2. 条件执行器返回空白字符串分支句柄
        WorkflowEngine blankHandleEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.CONDITION, ctx -> NodeExecutionResult.continueBranch("   ", Map.of())),
                        trackingEnd
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WfInstanceEntity blankInstance = buildInstance();
        blankHandleEngine.start(blankInstance, graph);
        assertEquals(WorkflowInstanceStatus.FAILED.name(), blankInstance.getStatus());
        assertTrue(blankInstance.getErrorMessage().contains("未返回有效的分支标识"));
        assertTrue(executedEnds.isEmpty());
    }

    @Test
    @DisplayName("条件节点命中未接线的分支出口时，实例收敛为 FAILED 而非提前 COMPLETED")
    void start_failsWhenConditionMatchedBranchUnconnected() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("cond", WorkflowNodeType.CONDITION, "金额分支"),
                        node("end-low", WorkflowNodeType.END, "低额结束")
                ),
                List.of(
                        edge("e1", "start", "cond", null),
                        edge("e2", "cond", "end-low", "low")
                )
        );
        WfInstanceEntity instance = buildInstance();

        engine.start(instance, graph);

        assertEquals(WorkflowInstanceStatus.FAILED.name(), instance.getStatus());
        assertTrue(instance.getErrorMessage().contains("未连接下游节点"));
        verify(taskMapper, atLeastOnce()).update(any(LambdaUpdateWrapper.class));
        verify(controlledActionMapper, atLeastOnce()).update(any(LambdaUpdateWrapper.class));
    }

    @Test
    @DisplayName("到达 END 节点时若仍存在未收敛的 WAITING_JOIN 节点，实例收敛为 FAILED 而非错误 COMPLETED")
    void start_failsWhenEndReachedWithActiveWaitingJoin() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(edge("e1", "start", "end", null))
        );
        WfInstanceEntity instance = buildInstance();
        when(nodeExecutionMapper.selectCount(any())).thenReturn(1L);

        engine.start(instance, graph);

        assertEquals(WorkflowInstanceStatus.FAILED.name(), instance.getStatus());
        assertTrue(instance.getErrorMessage().contains("WAITING_JOIN"));
        verify(nodeExecutionMapper, atLeastOnce()).update(any(LambdaUpdateWrapper.class));
    }

    @Test
    @DisplayName("并行驳回取消旧分支后，已认领外部动作迟到回写不会把 CANCELLED 节点改成 COMPLETED 或推进下游")
    void resumeFromControlledAction_ignoresCancelledNodeAfterParallelReturn() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("approve-action", WorkflowNodeType.APPROVAL, "受控动作审批"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "approve-action", null),
                        edge("e2", "approve-action", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();
        instance.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        instance.setCurrentNodeIds("[\"start\"]");

        UUID cancelledNodeExecId = UUID.randomUUID();
        WfNodeExecutionEntity cancelledExec = new WfNodeExecutionEntity();
        cancelledExec.setId(cancelledNodeExecId);
        cancelledExec.setInstanceId(instance.getId());
        cancelledExec.setNodeId("approve-action");
        cancelledExec.setNodeName("受控动作审批");
        cancelledExec.setStatus("CANCELLED");
        when(nodeExecutionMapper.selectById(cancelledNodeExecId)).thenReturn(cancelledExec);

        engine.resumeFromControlledAction(
                instance,
                graph,
                cancelledNodeExecId,
                new WorkflowEngine.ControlledActionResumeResult(true, "confirmed", Map.of("receiptId", "R-1"))
        );

        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        assertEquals("[\"start\"]", instance.getCurrentNodeIds());
        verify(nodeExecutionMapper, never()).update(any(LambdaUpdateWrapper.class));
        verify(instanceMapper, never()).update(any());
    }

    @Test
    @DisplayName("51 个节点的合法无环流程可正常执行到 END 完成，不误触发 50 步死循环上限")
    void start_executesAcyclic51NodeGraphToCompletion() {
        List<WorkflowGraph.WorkflowNode> nodes = new java.util.ArrayList<>();
        List<WorkflowGraph.WorkflowEdge> edges = new java.util.ArrayList<>();
        nodes.add(node("n0", WorkflowNodeType.START, "开始"));
        for (int i = 1; i <= 49; i++) {
            nodes.add(node("n" + i, WorkflowNodeType.CONDITION, "步骤" + i));
            edges.add(edge("e" + i, "n" + (i - 1), "n" + i, i == 1 ? null : "high"));
        }
        nodes.add(node("n50", WorkflowNodeType.END, "结束"));
        edges.add(edge("e50", "n49", "n50", "high"));

        WorkflowGraph longAcyclicGraph = new WorkflowGraph(nodes, edges);
        WfInstanceEntity instance = buildInstance();

        engine.start(instance, longAcyclicGraph);

        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        org.junit.jupiter.api.Assertions.assertNull(instance.getErrorMessage());
    }

    @Test
    @DisplayName("jumpToNode 重试失败实例时，SQL 显式清空 error_message 和 finished_at（不被 updateById 忽略 null）")
    @SuppressWarnings("unchecked")
    void jumpToNode_explicitlyClearsErrorMessageAndFinishedAtInUpdateSql() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("approve-1", WorkflowNodeType.APPROVAL, "审批")
                ),
                List.of(edge("e1", "start", "approve-1", null))
        );
        WfInstanceEntity instance = buildInstance();
        instance.setStatus(WorkflowInstanceStatus.FAILED.name());
        instance.setErrorMessage("上次执行失败原因");
        instance.setFinishedAt(java.time.OffsetDateTime.now().minusMinutes(5));

        engine.jumpToNode(instance, graph, "approve-1");

        org.mockito.ArgumentCaptor<LambdaUpdateWrapper<WfInstanceEntity>> captor =
                org.mockito.ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(instanceMapper, atLeastOnce()).update(captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertTrue(sqlSet != null && sqlSet.contains("error_message"), "应显式清空 error_message，实际 sqlSet=" + sqlSet);
        assertTrue(sqlSet.contains("finished_at"), "应显式清空 finished_at，实际 sqlSet=" + sqlSet);
        assertTrue(sqlSet.contains("typeHandler=" + PgJsonbStringTypeHandler.class.getName()));
        org.junit.jupiter.api.Assertions.assertNull(instance.getErrorMessage());
        org.junit.jupiter.api.Assertions.assertNull(instance.getFinishedAt());
    }

    @Test
    @DisplayName("两条并行路径直连同一个审批节点时，只派发一次执行记录，避免重复派单与提前完结")
    void start_deduplicatesSharedApprovalNodeWhenReachedByTwoParallelPaths() {
        java.util.concurrent.atomic.AtomicInteger approvalInvokeCount = new java.util.concurrent.atomic.AtomicInteger(0);
        WorkflowEngine countingEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.APPROVAL, ctx -> {
                            approvalInvokeCount.incrementAndGet();
                            return NodeExecutionResult.waitHuman(Map.of("pending", true));
                        }),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("approve-shared", WorkflowNodeType.APPROVAL, "共享审批"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "approve-shared", null),
                        edge("e2", "start", "approve-shared", null),
                        edge("e3", "approve-shared", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();

        countingEngine.start(instance, graph);

        assertEquals(1, approvalInvokeCount.get());
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        assertEquals("[\"approve-shared\"]", instance.getCurrentNodeIds());
    }

    @Test
    @DisplayName("同轮上游节点执行成功后下游失败，failInstance 持久化上游变量，重试下游时仍可读取")
    void start_persistsUpstreamVariablesOnFailureSoRetryCanReadThem() {
        java.util.concurrent.atomic.AtomicBoolean shouldFail = new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicReference<Object> seenUpstreamOnRetry = new java.util.concurrent.atomic.AtomicReference<>();
        WorkflowEngine retryEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.CONDITION, ctx ->
                                NodeExecutionResult.continueBranch("next", Map.of("docId", "DOC-99"))),
                        stubExecutor(WorkflowNodeType.AI_LLM, ctx -> {
                            if (shouldFail.get()) {
                                throw new IllegalStateException("下游临时故障");
                            }
                            seenUpstreamOnRetry.set(ctx.variables().get("step-1"));
                            return NodeExecutionResult.continueWith(Map.of("ok", true));
                        }),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("step-1", WorkflowNodeType.CONDITION, "上游产出"),
                        node("step-2", WorkflowNodeType.AI_LLM, "下游消费"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "step-1", null),
                        edge("e2", "step-1", "step-2", "next"),
                        edge("e3", "step-2", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();

        retryEngine.start(instance, graph);
        assertEquals(WorkflowInstanceStatus.FAILED.name(), instance.getStatus());
        assertTrue(instance.getVariables().contains("DOC-99"), "失败落库必须保留上游输出变量");

        shouldFail.set(false);
        retryEngine.jumpToNode(instance, graph, "step-2");
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        org.junit.jupiter.api.Assertions.assertNotNull(seenUpstreamOnRetry.get());
        assertTrue(String.valueOf(seenUpstreamOnRetry.get()).contains("DOC-99"));
    }

    @Test
    @DisplayName("A 分支先完成共享审批后 B 分支再到达时，不再重复派单并正常完结")
    void resumeAfterNode_skipsAlreadyCompletedSharedApprovalInCurrentRound() {
        java.util.concurrent.atomic.AtomicInteger sharedInvokeCount = new java.util.concurrent.atomic.AtomicInteger(0);
        WorkflowEngine sharedEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.APPROVAL, ctx -> {
                            if ("approve-shared".equals(ctx.node().id())) {
                                sharedInvokeCount.incrementAndGet();
                            }
                            return NodeExecutionResult.waitHuman(Map.of("pending", true));
                        }),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("branch-a", WorkflowNodeType.APPROVAL, "分支A"),
                        node("branch-b", WorkflowNodeType.APPROVAL, "分支B"),
                        node("approve-shared", WorkflowNodeType.APPROVAL, "共享审批"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "branch-a", null),
                        edge("e2", "start", "branch-b", null),
                        edge("e3", "branch-a", "approve-shared", null),
                        edge("e4", "branch-b", "approve-shared", null),
                        edge("e5", "approve-shared", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();
        instance.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        instance.setCurrentNodeIds("[\"branch-b\"]");

        // 模拟 A 分支已先到达 approve-shared 并审批 COMPLETED
        WfNodeExecutionEntity completedShared = new WfNodeExecutionEntity();
        completedShared.setId(UUID.randomUUID());
        completedShared.setInstanceId(instance.getId());
        completedShared.setNodeId("approve-shared");
        completedShared.setStatus("COMPLETED");
        completedShared.setStartedAt(java.time.OffsetDateTime.now().minusSeconds(10));
        when(nodeExecutionMapper.selectList(any())).thenReturn(List.of(completedShared));

        // B 分支后完成到达 approve-shared：不应再次派单，流程干净完结
        sharedEngine.resumeAfterNode(instance, graph, "branch-b");

        assertEquals(0, sharedInvokeCount.get());
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
    }

    @Test
    @DisplayName("嵌套并行下 A 分支先完成共享审批、B 分支随后经过内层 FORK 再到达时，内层 FORK 不误判整轮重置")
    void resumeAfterNode_nestedParallelInnerForkDoesNotResetCompletedSharedApproval() {
        java.util.concurrent.atomic.AtomicInteger sharedInvokeCount = new java.util.concurrent.atomic.AtomicInteger(0);
        WorkflowEngine nestedEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.PARALLEL, ctx -> NodeExecutionResult.continueWith(Map.of("mode", "FORK"))),
                        stubExecutor(WorkflowNodeType.APPROVAL, ctx -> {
                            if ("approve-shared".equals(ctx.node().id())) {
                                sharedInvokeCount.incrementAndGet();
                            }
                            return NodeExecutionResult.waitHuman(Map.of("pending", true));
                        }),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph nestedGraph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        new WorkflowGraph.WorkflowNode("outer-fork", WorkflowNodeType.PARALLEL.name(), "外层分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        node("branch-a", WorkflowNodeType.APPROVAL, "外层分支A"),
                        node("branch-b", WorkflowNodeType.APPROVAL, "外层分支B"),
                        new WorkflowGraph.WorkflowNode("inner-fork", WorkflowNodeType.PARALLEL.name(), "内层分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        node("approve-shared", WorkflowNodeType.APPROVAL, "共享审批"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "outer-fork", null),
                        edge("e2", "outer-fork", "branch-a", null),
                        edge("e3", "outer-fork", "branch-b", null),
                        edge("e4", "branch-a", "approve-shared", null),
                        edge("e5", "branch-b", "inner-fork", null),
                        edge("e6", "inner-fork", "approve-shared", null),
                        edge("e7", "approve-shared", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();
        instance.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        instance.setCurrentNodeIds("[\"branch-b\"]");

        java.time.OffsetDateTime t0 = java.time.OffsetDateTime.now().minusMinutes(1);
        WfNodeExecutionEntity outerForkExec = new WfNodeExecutionEntity();
        outerForkExec.setId(UUID.randomUUID());
        outerForkExec.setInstanceId(instance.getId());
        outerForkExec.setNodeId("outer-fork");
        outerForkExec.setStatus("COMPLETED");
        outerForkExec.setStartedAt(t0);

        WfNodeExecutionEntity completedShared = new WfNodeExecutionEntity();
        completedShared.setId(UUID.randomUUID());
        completedShared.setInstanceId(instance.getId());
        completedShared.setNodeId("approve-shared");
        completedShared.setStatus("COMPLETED");
        completedShared.setStartedAt(t0.plusSeconds(10));

        WfNodeExecutionEntity innerForkExec = new WfNodeExecutionEntity();
        innerForkExec.setId(UUID.randomUUID());
        innerForkExec.setInstanceId(instance.getId());
        innerForkExec.setNodeId("inner-fork");
        innerForkExec.setStatus("COMPLETED");
        innerForkExec.setStartedAt(t0.plusSeconds(20));

        // 按 started_at DESC 返回：inner-fork(t0+20s) 晚于 approve-shared(t0+10s)，但不应触发整轮重置
        when(nodeExecutionMapper.selectList(any())).thenReturn(List.of(innerForkExec, completedShared, outerForkExec));

        nestedEngine.resumeAfterNode(instance, nestedGraph, "branch-b");

        assertEquals(0, sharedInvokeCount.get());
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
    }

    @Test
    @DisplayName("JOIN(ANY) 迟到分支返回 ALREADY_JOINED 时，不得覆盖实例变量中已完成的汇聚输出")
    void resumeAfterNode_lateJoinAnyBranchDoesNotOverwriteExistingJoinVariables() {
        WorkflowEngine joinEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.PARALLEL, ctx ->
                                NodeExecutionResult.waitJoin(Map.of("mode", "JOIN", "status", "ALREADY_JOINED"))),
                        stubExecutor(WorkflowNodeType.APPROVAL, ctx -> NodeExecutionResult.waitHuman(Map.of())),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("branch-b", WorkflowNodeType.APPROVAL, "分支B"),
                        new WorkflowGraph.WorkflowNode("join-1", WorkflowNodeType.PARALLEL.name(), "任一汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ANY")),
                        node("after-join", WorkflowNodeType.APPROVAL, "下游审批")
                ),
                List.of(
                        edge("e1", "start", "branch-b", null),
                        edge("e2", "branch-b", "join-1", null),
                        edge("e3", "join-1", "after-join", null)
                )
        );
        WfInstanceEntity instance = buildInstance();
        instance.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        instance.setCurrentNodeIds("[\"branch-b\",\"after-join\"]");
        instance.setVariables("{\"join-1\":{\"mode\":\"JOIN\",\"joinStrategy\":\"ANY\",\"arrivedBranches\":1,\"requiredBranches\":2}}");

        joinEngine.resumeAfterNode(instance, graph, "branch-b");

        assertTrue(instance.getVariables().contains("\"joinStrategy\":\"ANY\""));
        assertTrue(instance.getVariables().contains("\"arrivedBranches\":1"));
        org.junit.jupiter.api.Assertions.assertFalse(instance.getVariables().contains("ALREADY_JOINED"));
    }

    @Test
    @DisplayName("汇聚后的下游节点重试时，保留上游已完成 JOIN 的输出变量；仅清理重试起点下游的 JOIN 变量")
    void jumpToNode_preservesUpstreamCompletedJoinVariablesWhileClearingDownstreamJoin() {
        java.util.concurrent.atomic.AtomicReference<Object> seenJoinVar = new java.util.concurrent.atomic.AtomicReference<>();
        WorkflowEngine retryEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.PARALLEL, ctx -> NodeExecutionResult.continueWith(Map.of("mode", "JOIN"))),
                        stubExecutor(WorkflowNodeType.AI_LLM, ctx -> {
                            seenJoinVar.set(ctx.variables().get("join-upstream"));
                            return NodeExecutionResult.continueWith(Map.of("done", true));
                        }),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        new WorkflowGraph.WorkflowNode("join-upstream", WorkflowNodeType.PARALLEL.name(), "上游汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL")),
                        node("post-node", WorkflowNodeType.AI_LLM, "汇聚后节点"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "join-upstream", null),
                        edge("e2", "join-upstream", "post-node", null),
                        edge("e3", "post-node", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();
        instance.setStatus(WorkflowInstanceStatus.FAILED.name());
        instance.setVariables("{\"join-upstream\":{\"mode\":\"JOIN\",\"arrivedBranches\":2,\"requiredBranches\":2}}");

        retryEngine.jumpToNode(instance, graph, "post-node");

        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        org.junit.jupiter.api.Assertions.assertNotNull(seenJoinVar.get());
        assertTrue(String.valueOf(seenJoinVar.get()).contains("arrivedBranches=2"));
    }

    @Test
    @DisplayName("并行分叉内前序节点直接失败时，将队列中尚未出队的兄弟节点写入失败记录 output_data")
    void start_recordsPendingQueuedSiblingsOnFailureOutput() {
        java.util.List<WfNodeExecutionEntity> persistedExecs = new java.util.ArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> {
            WfNodeExecutionEntity exec = inv.getArgument(0);
            persistedExecs.add(exec);
            return 1;
        }).when(nodeExecutionMapper).insert(any(WfNodeExecutionEntity.class));

        WorkflowEngine queueEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.PARALLEL, ctx -> NodeExecutionResult.continueWith(Map.of("mode", "FORK"))),
                        stubExecutor(WorkflowNodeType.AI_LLM, ctx -> {
                            if ("inner-fail".equals(ctx.node().id())) {
                                throw new IllegalStateException("内层首节点失败");
                            }
                            return NodeExecutionResult.continueWith(Map.of("ok", true));
                        }),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        new WorkflowGraph.WorkflowNode("fork-1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        node("inner-fail", WorkflowNodeType.AI_LLM, "内层失败节点"),
                        node("inner-queued", WorkflowNodeType.AI_LLM, "内层队列中兄弟"),
                        new WorkflowGraph.WorkflowNode("join-1", "PARALLEL", "汇聚", Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL")),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "fork-1", null),
                        edge("e2", "fork-1", "inner-fail", null),
                        edge("e3", "fork-1", "inner-queued", null),
                        edge("e4", "inner-fail", "join-1", null),
                        edge("e5", "inner-queued", "join-1", null),
                        edge("e6", "join-1", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();

        queueEngine.start(instance, graph);

        assertEquals(WorkflowInstanceStatus.FAILED.name(), instance.getStatus());
        WfNodeExecutionEntity failedExec = persistedExecs.stream()
                .filter(e -> "inner-fail".equals(e.getNodeId()))
                .findFirst()
                .orElseThrow();
        assertEquals("FAILED", failedExec.getStatus());
        assertTrue(failedExec.getOutputData().contains(WorkflowEngine.OUTPUT_KEY_PENDING_QUEUE_NODES));
        assertTrue(failedExec.getOutputData().contains("inner-queued"));
    }

    @Test
    @DisplayName("节点返回 Action.FAILED 时，同时保留队列中尚未开始的兄弟分支与已入队的 JOIN 节点")
    void start_recordsPendingQueuedSiblingsAndJoinWhenNodeReturnsFailed() {
        java.util.List<WfNodeExecutionEntity> persistedExecs = new java.util.ArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> {
            WfNodeExecutionEntity exec = inv.getArgument(0);
            persistedExecs.add(exec);
            return 1;
        }).when(nodeExecutionMapper).insert(any(WfNodeExecutionEntity.class));

        WorkflowEngine queueEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.PARALLEL, ctx -> NodeExecutionResult.continueWith(Map.of("mode", "FORK"))),
                        stubExecutor(WorkflowNodeType.AI_LLM, ctx -> {
                            if ("branch-fail".equals(ctx.node().id())) {
                                return NodeExecutionResult.failed("HTTP 502");
                            }
                            return NodeExecutionResult.continueWith(Map.of("ok", true));
                        }),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        new WorkflowGraph.WorkflowNode("fork-1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        node("branch-ok", WorkflowNodeType.AI_LLM, "已完成分支"),
                        node("branch-fail", WorkflowNodeType.AI_LLM, "返回FAILED的分支"),
                        node("branch-queued", WorkflowNodeType.AI_LLM, "队列中未开始分支"),
                        new WorkflowGraph.WorkflowNode("join-1", "PARALLEL", "汇聚", Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL")),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "fork-1", null),
                        edge("e2", "fork-1", "branch-ok", null),
                        edge("e3", "fork-1", "branch-fail", null),
                        edge("e4", "fork-1", "branch-queued", null),
                        edge("e5", "branch-ok", "join-1", null),
                        edge("e6", "branch-queued", "join-1", null),
                        edge("e7", "join-1", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();

        queueEngine.start(instance, graph);

        assertEquals(WorkflowInstanceStatus.FAILED.name(), instance.getStatus());
        WfNodeExecutionEntity failedExec = persistedExecs.stream()
                .filter(e -> "branch-fail".equals(e.getNodeId()))
                .findFirst()
                .orElseThrow();
        assertEquals("FAILED", failedExec.getStatus());
        assertTrue(failedExec.getOutputData().contains("branch-queued"),
                "Action.FAILED 必须保留队列中未开始的兄弟分支");
        assertTrue(failedExec.getOutputData().contains("join-1"),
                "Action.FAILED 必须保留已入队的 JOIN 节点");
    }

    @Test
    @DisplayName("JOIN(ANY) 本轮已完成后迟到分支重试，保留汇聚输出变量供后续节点读取")
    void jumpToNode_preservesCompletedJoinAnyOutputWhenLateBranchRetries() {
        java.util.concurrent.atomic.AtomicReference<Object> seenJoinOutput = new java.util.concurrent.atomic.AtomicReference<>();
        WorkflowEngine retryEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.PARALLEL, ctx -> {
                            if ("join-any".equals(ctx.node().id())) {
                                // 模拟本轮 JOIN(ANY) 已完成，迟到分支返回 ALREADY_JOINED
                                return NodeExecutionResult.waitJoin(Map.of("mode", "JOIN", "status", "ALREADY_JOINED"));
                            }
                            return NodeExecutionResult.continueWith(Map.of("mode", "FORK"));
                        }),
                        stubExecutor(WorkflowNodeType.AI_LLM, ctx -> {
                            if ("late-after-b".equals(ctx.node().id())) {
                                seenJoinOutput.set(ctx.variables().get("join-any"));
                            }
                            return NodeExecutionResult.continueWith(Map.of("ok", true));
                        }),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        new WorkflowGraph.WorkflowNode("fork-1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        node("branch-a", WorkflowNodeType.AI_LLM, "分支A"),
                        node("branch-b", WorkflowNodeType.AI_LLM, "迟到分支B"),
                        node("late-after-b", WorkflowNodeType.AI_LLM, "B下游读取汇聚结果"),
                        new WorkflowGraph.WorkflowNode("join-any", "PARALLEL", "任一汇聚", Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ANY")),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "fork-1", null),
                        edge("e2", "fork-1", "branch-a", null),
                        edge("e3", "fork-1", "branch-b", null),
                        edge("e4", "branch-a", "join-any", null),
                        edge("e5", "branch-b", "join-any", null),
                        edge("e6", "branch-b", "late-after-b", null),
                        edge("e7", "join-any", "end", null),
                        edge("e8", "late-after-b", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();
        instance.setStatus(WorkflowInstanceStatus.FAILED.name());
        instance.setVariables("{\"join-any\":{\"mode\":\"JOIN\",\"joinStrategy\":\"ANY\",\"arrivedBranches\":1}}");

        java.time.OffsetDateTime t0 = java.time.OffsetDateTime.now().minusSeconds(10);
        WfNodeExecutionEntity forkDone = new WfNodeExecutionEntity();
        forkDone.setId(UUID.randomUUID());
        forkDone.setInstanceId(instance.getId());
        forkDone.setNodeId("fork-1");
        forkDone.setStatus("COMPLETED");
        forkDone.setStartedAt(t0);

        WfNodeExecutionEntity joinDone = new WfNodeExecutionEntity();
        joinDone.setId(UUID.randomUUID());
        joinDone.setInstanceId(instance.getId());
        joinDone.setNodeId("join-any");
        joinDone.setStatus("COMPLETED");
        joinDone.setStartedAt(t0.plusSeconds(1));

        WfNodeExecutionEntity branchBFailed = new WfNodeExecutionEntity();
        branchBFailed.setId(UUID.randomUUID());
        branchBFailed.setInstanceId(instance.getId());
        branchBFailed.setNodeId("branch-b");
        branchBFailed.setStatus("FAILED");
        branchBFailed.setStartedAt(t0.plusSeconds(2));

        when(nodeExecutionMapper.selectList(any())).thenReturn(List.of(branchBFailed, joinDone, forkDone));

        retryEngine.jumpToNode(instance, graph, "branch-b");

        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        org.junit.jupiter.api.Assertions.assertNotNull(seenJoinOutput.get());
        assertTrue(String.valueOf(seenJoinOutput.get()).contains("joinStrategy=ANY"));
        assertTrue(instance.getVariables().contains("joinStrategy"));
    }

    @Test
    @DisplayName("存量并行分支直连同一 END：仍有其他并行分支等待时不提前触发 END 监听器，最后一条分支到达仅触发一次")
    void resumeAfterNode_parallelBranchesToSameEndDispatchesEndListenerOnlyOnce() {
        WorkflowEngine endEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.PARALLEL, ctx -> NodeExecutionResult.continueWith(Map.of("mode", "FORK"))),
                        stubExecutor(WorkflowNodeType.APPROVAL, ctx -> NodeExecutionResult.waitHuman(Map.of())),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        new WorkflowGraph.WorkflowNode("fork-1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        node("appr-a", WorkflowNodeType.APPROVAL, "审批A"),
                        node("appr-b", WorkflowNodeType.APPROVAL, "审批B"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "fork-1", null),
                        edge("e2", "fork-1", "appr-a", null),
                        edge("e3", "fork-1", "appr-b", null),
                        edge("e4", "appr-a", "end", null),
                        edge("e5", "appr-b", "end", null)
                )
        );
        WfInstanceEntity instance = buildInstance();
        instance.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        instance.setCurrentNodeIds("[\"appr-a\",\"appr-b\"]");

        // 第一条分支 appr-a 审批通过到达 end，此时 appr-b 仍在等待 -> 不得提前触发 END 节点与 NODE_COMPLETE 监听器
        endEngine.resumeAfterNode(instance, graph, "appr-a");
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        verify(listenerDispatcher, never()).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null && "end".equals(ctx.node().id())));

        // 第二条分支 appr-b 审批通过到达 end，无其他等待分支 -> 触发一次 END 节点与 NODE_COMPLETE 监听器并完结
        endEngine.resumeAfterNode(instance, graph, "appr-b");
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        verify(listenerDispatcher, org.mockito.Mockito.times(1)).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null && "end".equals(ctx.node().id())
                        && ctx.eventType() == com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType.NODE_COMPLETE));
    }

    @Test
    @DisplayName("存量多结束节点（A/B->END_1, C->END_2）按 A->B->C 审批时，END_1 仍在 B 完成时精确触发一次")
    void resumeAfterNode_multipleEndNodesDispatchesSharedEndRegardlessOfApprovalOrder() {
        WorkflowEngine endEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.PARALLEL, ctx -> NodeExecutionResult.continueWith(Map.of("mode", "FORK"))),
                        stubExecutor(WorkflowNodeType.APPROVAL, ctx -> NodeExecutionResult.waitHuman(Map.of())),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        new WorkflowGraph.WorkflowNode("fork-1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        node("appr-a", WorkflowNodeType.APPROVAL, "审批A"),
                        node("appr-b", WorkflowNodeType.APPROVAL, "审批B"),
                        node("appr-c", WorkflowNodeType.APPROVAL, "审批C"),
                        node("end-1", WorkflowNodeType.END, "共用结束"),
                        node("end-2", WorkflowNodeType.END, "独立结束")
                ),
                List.of(
                        edge("e1", "start", "fork-1", null),
                        edge("e2", "fork-1", "appr-a", null),
                        edge("e3", "fork-1", "appr-b", null),
                        edge("e4", "fork-1", "appr-c", null),
                        edge("e5", "appr-a", "end-1", null),
                        edge("e6", "appr-b", "end-1", null),
                        edge("e7", "appr-c", "end-2", null)
                )
        );
        WfInstanceEntity instance = buildInstance();
        instance.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        instance.setCurrentNodeIds("[\"appr-a\",\"appr-b\",\"appr-c\"]");

        // 1. A 通过：B 属于 end-1 上游仍在等待 -> 跳过 end-1
        endEngine.resumeAfterNode(instance, graph, "appr-a");
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        verify(listenerDispatcher, never()).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null && "end-1".equals(ctx.node().id())));

        // 2. B 通过：end-1 自身上游均已完成（C 不属于 end-1 上游）-> 触发 end-1 一次，实例仍等待 C
        endEngine.resumeAfterNode(instance, graph, "appr-b");
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        verify(listenerDispatcher, org.mockito.Mockito.times(1)).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null && "end-1".equals(ctx.node().id())
                        && ctx.eventType() == com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType.NODE_COMPLETE));

        // 3. C 通过：触发 end-2 一次并完结实例，end-1 总计仍只触发 1 次
        endEngine.resumeAfterNode(instance, graph, "appr-c");
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        verify(listenerDispatcher, org.mockito.Mockito.times(1)).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null && "end-1".equals(ctx.node().id())
                        && ctx.eventType() == com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType.NODE_COMPLETE));
        verify(listenerDispatcher, org.mockito.Mockito.times(1)).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null && "end-2".equals(ctx.node().id())
                        && ctx.eventType() == com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType.NODE_COMPLETE));
    }

    @Test
    @DisplayName("受控动作收敛续跑：外部拒绝失败时不触发 NODE_COMPLETE，确认回写成功时才触发一次 NODE_COMPLETE")
    void completeControlledActionAndResume_dispatchesNodeCompleteOnlyOnSuccess() {
        WorkflowEngine actionEngine = new WorkflowEngine(
                List.of(
                        stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of())),
                        stubExecutor(WorkflowNodeType.APPROVAL, ctx -> NodeExecutionResult.waitHuman(Map.of())),
                        stubExecutor(WorkflowNodeType.END, ctx -> NodeExecutionResult.completeWorkflow(Map.of()))
                ),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper
        );
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始"),
                        node("appr-action", WorkflowNodeType.APPROVAL, "受控动作审批"),
                        node("end", WorkflowNodeType.END, "结束")
                ),
                List.of(
                        edge("e1", "start", "appr-action", null),
                        edge("e2", "appr-action", "end", null)
                )
        );

        // 场景 1：外部拒绝回调 -> 节点与实例变为 FAILED，严禁触发 NODE_COMPLETE
        WfInstanceEntity failInst = buildInstance();
        failInst.setStatus(WorkflowInstanceStatus.WAITING_ACTION.name());
        failInst.setCurrentNodeIds("[\"appr-action\"]");
        WfNodeExecutionEntity failExec = new WfNodeExecutionEntity();
        failExec.setId(UUID.randomUUID());
        failExec.setInstanceId(failInst.getId());
        failExec.setNodeId("appr-action");
        failExec.setNodeName("受控动作审批");
        failExec.setStatus("WAITING_ACTION");
        failExec.setStartedAt(java.time.OffsetDateTime.now().minusSeconds(5));

        when(nodeExecutionMapper.selectById(failExec.getId())).thenReturn(failExec);
        actionEngine.resumeFromControlledAction(
                failInst, graph, failExec.getId(),
                new WorkflowEngine.ControlledActionResumeResult(false, "外部系统拒绝", Map.of()));
        assertEquals(WorkflowInstanceStatus.FAILED.name(), failInst.getStatus());
        verify(listenerDispatcher, never()).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null && "appr-action".equals(ctx.node().id())
                        && ctx.eventType() == com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType.NODE_COMPLETE));

        // 场景 2：外部确认且回写成功 -> 触发 appr-action 的 NODE_COMPLETE 一次并推进至 END
        WfInstanceEntity okInst = buildInstance();
        okInst.setStatus(WorkflowInstanceStatus.WAITING_ACTION.name());
        okInst.setCurrentNodeIds("[\"appr-action\"]");
        WfNodeExecutionEntity okExec = new WfNodeExecutionEntity();
        okExec.setId(UUID.randomUUID());
        okExec.setInstanceId(okInst.getId());
        okExec.setNodeId("appr-action");
        okExec.setNodeName("受控动作审批");
        okExec.setStatus("WAITING_ACTION");
        okExec.setStartedAt(java.time.OffsetDateTime.now().minusSeconds(5));

        when(nodeExecutionMapper.selectById(okExec.getId())).thenReturn(okExec);
        actionEngine.resumeFromControlledAction(
                okInst, graph, okExec.getId(),
                new WorkflowEngine.ControlledActionResumeResult(true, "已回写", Map.of("externalReceiptId", "rcpt-1")));
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), okInst.getStatus());
        verify(listenerDispatcher, org.mockito.Mockito.times(1)).dispatch(org.mockito.ArgumentMatchers.argThat(
                ctx -> ctx != null && "appr-action".equals(ctx.node().id())
                        && ctx.eventType() == com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType.NODE_COMPLETE));
    }

    private NodeExecutor stubExecutor(
            WorkflowNodeType type,
            java.util.function.Function<NodeExecutionContext, NodeExecutionResult> fn
    ) {
        return new NodeExecutor() {
            @Override
            public WorkflowNodeType supportedType() {
                return type;
            }

            @Override
            public NodeExecutionResult execute(NodeExecutionContext ctx) {
                return fn.apply(ctx);
            }
        };
    }

    private WorkflowGraph.WorkflowNode node(String id, WorkflowNodeType type, String label) {
        return new WorkflowGraph.WorkflowNode(id, type.name(), label, Map.of(), Map.of());
    }

    private WorkflowGraph.WorkflowEdge edge(String id, String source, String target, String handle) {
        return new WorkflowGraph.WorkflowEdge(id, source, target, handle, "");
    }

    private WfInstanceEntity buildInstance() {
        WfInstanceEntity instance = new WfInstanceEntity();
        instance.setId(UUID.randomUUID());
        instance.setTenantId("default");
        instance.setStatus(WorkflowInstanceStatus.RUNNING.name());
        instance.setStarterId("u-starter");
        instance.setStarterName("发起人");
        instance.setVariables("{}");
        instance.setCurrentNodeIds("[]");
        return instance;
    }
}
