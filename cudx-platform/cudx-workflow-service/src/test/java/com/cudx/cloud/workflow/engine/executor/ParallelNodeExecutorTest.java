package com.cudx.cloud.workflow.engine.executor;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.mybatis.handler.PostgresOffsetDateTimeTypeHandler;
import com.cudx.cloud.common.mybatis.handler.PostgresUuidTypeHandler;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link ParallelNodeExecutor} 并行分叉与汇聚网关单元测试，重点验证驳回重跑跨轮次隔离、防抢跑与防误判 ALREADY_JOINED。
 */
@ExtendWith(MockitoExtension.class)
class ParallelNodeExecutorTest {

    @Mock
    private WfNodeExecutionMapper nodeExecutionMapper;

    private ParallelNodeExecutor executor;

    @BeforeAll
    static void initMybatisMeta() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.getTypeHandlerRegistry().register(UUID.class, new PostgresUuidTypeHandler());
        configuration.getTypeHandlerRegistry().register(OffsetDateTime.class, new PostgresOffsetDateTimeTypeHandler());
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, WfNodeExecutionEntity.class);
    }

    @BeforeEach
    void setUp() {
        executor = new ParallelNodeExecutor(nodeExecutionMapper);
    }

    @Test
    @DisplayName("FORK 模式统计下游分支数并继续推进")
    void fork_returnsBranchCountAndContinues() {
        WorkflowGraph graph = forkJoinGraph("ALL");
        WfInstanceEntity instance = sampleInstance();
        WfNodeExecutionEntity current = exec(instance.getId(), "fork_1", "RUNNING", OffsetDateTime.now());

        NodeExecutionResult res = executor.execute(new NodeExecutionContext(
                instance, graph, graph.findNode("fork_1"), current, new LinkedHashMap<>()));

        assertEquals(NodeExecutionResult.Action.CONTINUE, res.action());
        assertEquals("FORK", res.output().get("mode"));
        assertEquals(2, res.output().get("branchCount"));
    }

    @Test
    @DisplayName("驳回重跑场景：第1轮分支A已完成、第2轮仅分支B完成时，JOIN(ALL)不得跨轮串数抢跑")
    void joinAll_afterRejectAndRefork_doesNotCountStaleFirstRoundBranch() {
        WorkflowGraph graph = forkJoinGraph("ALL");
        WfInstanceEntity instance = sampleInstance();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(5);

        // 按 started_at DESC 排列（模拟 SQL ORDER BY started_at DESC, id DESC）
        List<WfNodeExecutionEntity> history = List.of(
                exec(instance.getId(), "branch_b", "COMPLETED", t0.plusSeconds(120)),
                exec(instance.getId(), "branch_a", "WAITING", t0.plusSeconds(110)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(100)),
                exec(instance.getId(), "branch_b", "RETURNED", t0.plusSeconds(60)),
                exec(instance.getId(), "join_1", "CANCELLED", t0.plusSeconds(40)),
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(20)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        );
        when(nodeExecutionMapper.selectList(any())).thenReturn(history);

        WfNodeExecutionEntity current = exec(instance.getId(), "join_1", "RUNNING", t0.plusSeconds(121));
        NodeExecutionResult res = executor.execute(new NodeExecutionContext(
                instance, graph, graph.findNode("join_1"), current, new LinkedHashMap<>()));

        assertEquals(NodeExecutionResult.Action.WAIT_JOIN, res.action());
        assertEquals(1, res.output().get("arrivedBranches"));
        assertEquals(2, res.output().get("requiredBranches"));

        // 即使第2轮分支A尚未插入 WAITING 记录（如自动节点竞态），第1轮 branch_a 早于第2轮 fork_1，也绝不能被计入
        List<WfNodeExecutionEntity> raceHistory = List.of(
                exec(instance.getId(), "branch_b", "COMPLETED", t0.plusSeconds(120)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(100)),
                exec(instance.getId(), "branch_b", "RETURNED", t0.plusSeconds(60)),
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(20)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        );
        when(nodeExecutionMapper.selectList(any())).thenReturn(raceHistory);

        NodeExecutionResult raceRes = executor.execute(new NodeExecutionContext(
                instance, graph, graph.findNode("join_1"), current, new LinkedHashMap<>()));
        assertEquals(NodeExecutionResult.Action.WAIT_JOIN, raceRes.action());
        assertEquals(1, raceRes.output().get("arrivedBranches"));

        // 当第2轮分支A也完成后，两条分支均满足本轮条件，正常汇聚放行
        List<WfNodeExecutionEntity> bothDoneHistory = List.of(
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(130)),
                exec(instance.getId(), "branch_b", "COMPLETED", t0.plusSeconds(120)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(100)),
                exec(instance.getId(), "branch_b", "RETURNED", t0.plusSeconds(60)),
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(20)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        );
        when(nodeExecutionMapper.selectList(any())).thenReturn(bothDoneHistory);

        NodeExecutionResult doneRes = executor.execute(new NodeExecutionContext(
                instance, graph, graph.findNode("join_1"), current, new LinkedHashMap<>()));
        assertEquals(NodeExecutionResult.Action.CONTINUE, doneRes.action());
        assertEquals(2, doneRes.output().get("arrivedBranches"));
    }

    @Test
    @DisplayName("第1轮 JOIN 已完成后下游驳回重跑，第2轮进入 JOIN 不应误判 ALREADY_JOINED 卡死")
    void joinAll_afterPreviousJoinCompletedAndDownstreamReturned_allowsSecondRound() {
        WorkflowGraph graph = forkJoinGraph("ALL");
        WfInstanceEntity instance = sampleInstance();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(5);

        List<WfNodeExecutionEntity> history = List.of(
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(120)),
                exec(instance.getId(), "branch_b", "WAITING", t0.plusSeconds(110)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(100)),
                exec(instance.getId(), "after_join", "RETURNED", t0.plusSeconds(80)),
                exec(instance.getId(), "join_1", "COMPLETED", t0.plusSeconds(50)),
                exec(instance.getId(), "branch_b", "COMPLETED", t0.plusSeconds(40)),
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(30)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        );
        when(nodeExecutionMapper.selectList(any())).thenReturn(history);

        WfNodeExecutionEntity current = exec(instance.getId(), "join_1", "RUNNING", t0.plusSeconds(121));
        NodeExecutionResult res = executor.execute(new NodeExecutionContext(
                instance, graph, graph.findNode("join_1"), current, new LinkedHashMap<>()));

        assertEquals(NodeExecutionResult.Action.WAIT_JOIN, res.action());
        assertEquals(1, res.output().get("arrivedBranches"));
        assertEquals(2, res.output().get("requiredBranches"));
    }

    @Test
    @DisplayName("JOIN(ANY) 同一轮次已有分支汇聚放行后，迟到分支仍返回 ALREADY_JOINED 静默忽略")
    void joinAny_sameRoundLateBranch_returnsAlreadyJoined() {
        WorkflowGraph graph = forkJoinGraph("ANY");
        WfInstanceEntity instance = sampleInstance();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(2);

        List<WfNodeExecutionEntity> history = List.of(
                exec(instance.getId(), "branch_b", "COMPLETED", t0.plusSeconds(40)),
                exec(instance.getId(), "join_1", "COMPLETED", t0.plusSeconds(30)),
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(20)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        );
        when(nodeExecutionMapper.selectList(any())).thenReturn(history);

        WfNodeExecutionEntity current = exec(instance.getId(), "join_1", "RUNNING", t0.plusSeconds(41));
        NodeExecutionResult res = executor.execute(new NodeExecutionContext(
                instance, graph, graph.findNode("join_1"), current, new LinkedHashMap<>()));

        assertEquals(NodeExecutionResult.Action.WAIT_JOIN, res.action());
        assertEquals("ALREADY_JOINED", res.output().get("status"));
    }

    @Test
    @DisplayName("下游直接驳回至单条并行分支（未重新经过 FORK）时，该分支重新完成后可正常汇聚放行")
    void joinAll_downstreamReturnedToSingleBranch_continuesWhenBranchCompletes() {
        WorkflowGraph graph = forkJoinGraph("ALL");
        WfInstanceEntity instance = sampleInstance();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(3);

        List<WfNodeExecutionEntity> history = List.of(
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(100)),
                exec(instance.getId(), "after_join", "RETURNED", t0.plusSeconds(80)),
                exec(instance.getId(), "join_1", "COMPLETED", t0.plusSeconds(50)),
                exec(instance.getId(), "branch_b", "COMPLETED", t0.plusSeconds(40)),
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(30)),
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        );
        when(nodeExecutionMapper.selectList(any())).thenReturn(history);

        WfNodeExecutionEntity current = exec(instance.getId(), "join_1", "RUNNING", t0.plusSeconds(101));
        NodeExecutionResult res = executor.execute(new NodeExecutionContext(
                instance, graph, graph.findNode("join_1"), current, new LinkedHashMap<>()));

        assertEquals(NodeExecutionResult.Action.CONTINUE, res.action());
        assertEquals(2, res.output().get("arrivedBranches"));
    }

    @Test
    @DisplayName("嵌套并行场景：外层分支 A 先于内层 FORK 完成，内层汇聚完成后外层 JOIN(ALL) 仍准确计入 2/2 并放行")
    void nestedParallel_outerJoinCountsBranchCompletedBeforeInnerFork() {
        WorkflowGraph nestedGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", WorkflowNodeType.START.name(), "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("outer_fork", WorkflowNodeType.PARALLEL.name(), "外层分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", WorkflowNodeType.APPROVAL.name(), "外层分支A",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("inner_fork", WorkflowNodeType.PARALLEL.name(), "内层分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("inner_b1", WorkflowNodeType.APPROVAL.name(), "内层分支B1",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("inner_b2", WorkflowNodeType.APPROVAL.name(), "内层分支B2",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("inner_join", WorkflowNodeType.PARALLEL.name(), "内层汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL")),
                        new WorkflowGraph.WorkflowNode("outer_join", WorkflowNodeType.PARALLEL.name(), "外层汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL"))
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start", "outer_fork", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "outer_fork", "branch_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "outer_fork", "inner_fork", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "inner_fork", "inner_b1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "inner_fork", "inner_b2", null, ""),
                        new WorkflowGraph.WorkflowEdge("e6", "inner_b1", "inner_join", null, ""),
                        new WorkflowGraph.WorkflowEdge("e7", "inner_b2", "inner_join", null, ""),
                        new WorkflowGraph.WorkflowEdge("e8", "branch_a", "outer_join", null, ""),
                        new WorkflowGraph.WorkflowEdge("e9", "inner_join", "outer_join", null, "")
                )
        );
        WfInstanceEntity instance = sampleInstance();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(2);

        // 外层分支 A 在 t0+20s 先完成，内层 FORK 在 t0+30s 才执行并完成内层汇聚
        List<WfNodeExecutionEntity> history = List.of(
                exec(instance.getId(), "inner_join", "COMPLETED", t0.plusSeconds(60)),
                exec(instance.getId(), "inner_b2", "COMPLETED", t0.plusSeconds(50)),
                exec(instance.getId(), "inner_b1", "COMPLETED", t0.plusSeconds(40)),
                exec(instance.getId(), "inner_fork", "COMPLETED", t0.plusSeconds(30)),
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(20)),
                exec(instance.getId(), "outer_fork", "COMPLETED", t0.plusSeconds(10))
        );
        when(nodeExecutionMapper.selectList(any())).thenReturn(history);

        WfNodeExecutionEntity current = exec(instance.getId(), "outer_join", "RUNNING", t0.plusSeconds(61));
        NodeExecutionResult res = executor.execute(new NodeExecutionContext(
                instance, nestedGraph, nestedGraph.findNode("outer_join"), current, new LinkedHashMap<>()));

        assertEquals(NodeExecutionResult.Action.CONTINUE, res.action());
        assertEquals(2, res.output().get("arrivedBranches"));
        assertEquals(2, res.output().get("requiredBranches"));
    }

    @Test
    @DisplayName("条件分支未命中通往 JOIN(ALL) 的出口时，不得将其 COMPLETED 记录误计为已到达")
    void joinAll_ignoresConditionBranchWhenOtherBranchMatched() {
        WorkflowGraph condJoinGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", WorkflowNodeType.START.name(), "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", WorkflowNodeType.PARALLEL.name(), "分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", WorkflowNodeType.APPROVAL.name(), "分支A",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", WorkflowNodeType.CONDITION.name(), "条件判断",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("other_node", WorkflowNodeType.END.name(), "旁路结束",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_1", WorkflowNodeType.PARALLEL.name(), "汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL"))
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "branch_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "branch_a", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "cond_1", "join_1", "branch_yes", "走汇聚"),
                        new WorkflowGraph.WorkflowEdge("e6", "cond_1", "other_node", "branch_no", "走旁路")
                )
        );
        WfInstanceEntity instance = sampleInstance();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(1);

        // 条件节点走了 branch_no（未走入 join_1），尽管其状态为 COMPLETED，但不得计入汇聚
        WfNodeExecutionEntity condMissed = exec(instance.getId(), "cond_1", "COMPLETED", t0.plusSeconds(20));
        condMissed.setOutputData("{\"matchedBranchId\":\"branch_no\"}");
        when(nodeExecutionMapper.selectList(any())).thenReturn(List.of(
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(30)),
                condMissed,
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        ));

        WfNodeExecutionEntity current = exec(instance.getId(), "join_1", "RUNNING", t0.plusSeconds(31));
        NodeExecutionResult missedRes = executor.execute(new NodeExecutionContext(
                instance, condJoinGraph, condJoinGraph.findNode("join_1"), current, new LinkedHashMap<>()));

        assertEquals(NodeExecutionResult.Action.WAIT_JOIN, missedRes.action());
        assertEquals(1, missedRes.output().get("arrivedBranches"));
        assertEquals(2, missedRes.output().get("requiredBranches"));

        // 条件节点真正命中 branch_yes 时，才计入 2/2 并放行
        WfNodeExecutionEntity condHit = exec(instance.getId(), "cond_1", "COMPLETED", t0.plusSeconds(20));
        condHit.setOutputData("{\"matchedBranchId\":\"branch_yes\"}");
        when(nodeExecutionMapper.selectList(any())).thenReturn(List.of(
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(30)),
                condHit,
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        ));

        NodeExecutionResult hitRes = executor.execute(new NodeExecutionContext(
                instance, condJoinGraph, condJoinGraph.findNode("join_1"), current, new LinkedHashMap<>()));

        assertEquals(NodeExecutionResult.Action.CONTINUE, hitRes.action());
        assertEquals(2, hitRes.output().get("arrivedBranches"));
        assertEquals(2, hitRes.output().get("requiredBranches"));
    }

    @Test
    @DisplayName("同一条件节点的两条互斥出口均连向同一个 JOIN(ALL) 时，命中任一出口且兄弟分支完成即计为 2/2 放行")
    void joinAll_mutuallyExclusiveConditionBranchesToSameJoinCountsAsSingleBranch() {
        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", WorkflowNodeType.START.name(), "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", WorkflowNodeType.PARALLEL.name(), "分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", WorkflowNodeType.APPROVAL.name(), "分支A",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", WorkflowNodeType.CONDITION.name(), "条件判断",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_1", WorkflowNodeType.PARALLEL.name(), "汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL"))
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "branch_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "branch_a", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "cond_1", "join_1", "branch_high", "高额直通"),
                        new WorkflowGraph.WorkflowEdge("e6", "cond_1", "join_1", "branch_low", "低额直通")
                )
        );
        WfInstanceEntity instance = sampleInstance();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(1);

        WfNodeExecutionEntity condHit = exec(instance.getId(), "cond_1", "COMPLETED", t0.plusSeconds(20));
        condHit.setOutputData("{\"matchedBranchId\":\"branch_high\"}");
        when(nodeExecutionMapper.selectList(any())).thenReturn(List.of(
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(30)),
                condHit,
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        ));

        WfNodeExecutionEntity current = exec(instance.getId(), "join_1", "RUNNING", t0.plusSeconds(31));
        NodeExecutionResult res = executor.execute(new NodeExecutionContext(
                instance, graph, graph.findNode("join_1"), current, new LinkedHashMap<>()));

        assertEquals(NodeExecutionResult.Action.CONTINUE, res.action());
        assertEquals(2, res.output().get("arrivedBranches"));
        assertEquals(2, res.output().get("requiredBranches"));
    }

    @Test
    @DisplayName("JOIN(ALL) 条件入边：空配置条件节点沿带 sourceHandle 边到达时必须计入，已配置条件走别处时无句柄边不得误计")
    void joinAll_conditionEdgeMatchesEngineRoutingSemantics() {
        WfInstanceEntity instance = sampleInstance();
        OffsetDateTime t0 = OffsetDateTime.now().minusMinutes(1);

        // 场景 1：空配置条件节点（无 matchedBranchId）经带 sourceHandle 的边连向 JOIN(ALL) -> 实际已走过，必须计为 2/2
        WorkflowGraph emptyCondGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", WorkflowNodeType.START.name(), "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", WorkflowNodeType.PARALLEL.name(), "分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", WorkflowNodeType.APPROVAL.name(), "分支A",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_empty", WorkflowNodeType.CONDITION.name(), "空条件",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_1", WorkflowNodeType.PARALLEL.name(), "汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL"))
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "branch_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "cond_empty", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "branch_a", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "cond_empty", "join_1", "legacy_handle", "")
                )
        );
        WfNodeExecutionEntity emptyCondExec = exec(instance.getId(), "cond_empty", "COMPLETED", t0.plusSeconds(20));
        emptyCondExec.setOutputData("{\"matchedBranch\":\"\",\"reason\":\"no branches configured\"}");
        when(nodeExecutionMapper.selectList(any())).thenReturn(List.of(
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(30)),
                emptyCondExec,
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        ));
        WfNodeExecutionEntity current1 = exec(instance.getId(), "join_1", "RUNNING", t0.plusSeconds(31));
        NodeExecutionResult res1 = executor.execute(new NodeExecutionContext(
                instance, emptyCondGraph, emptyCondGraph.findNode("join_1"), current1, new LinkedHashMap<>()));
        assertEquals(NodeExecutionResult.Action.CONTINUE, res1.action());
        assertEquals(2, res1.output().get("arrivedBranches"));
        assertEquals(2, res1.output().get("requiredBranches"));

        // 场景 2：已配置条件节点命中了通往别处的 other_branch，指向 JOIN(ALL) 的入边无 sourceHandle -> 不得误计，仍为 1/2
        WorkflowGraph configuredCondGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", WorkflowNodeType.START.name(), "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", WorkflowNodeType.PARALLEL.name(), "分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", WorkflowNodeType.APPROVAL.name(), "分支A",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_cfg", WorkflowNodeType.CONDITION.name(), "条件",
                                Map.of(), Map.of("branches", List.of(Map.of("id", "other_branch", "isDefault", true)))),
                        new WorkflowGraph.WorkflowNode("join_1", WorkflowNodeType.PARALLEL.name(), "汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", "ALL"))
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "branch_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "cond_cfg", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "branch_a", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "cond_cfg", "join_1", null, "")
                )
        );
        WfNodeExecutionEntity condHitOther = exec(instance.getId(), "cond_cfg", "COMPLETED", t0.plusSeconds(20));
        condHitOther.setOutputData("{\"matchedBranchId\":\"other_branch\"}");
        when(nodeExecutionMapper.selectList(any())).thenReturn(List.of(
                exec(instance.getId(), "branch_a", "COMPLETED", t0.plusSeconds(30)),
                condHitOther,
                exec(instance.getId(), "fork_1", "COMPLETED", t0.plusSeconds(10))
        ));
        WfNodeExecutionEntity current2 = exec(instance.getId(), "join_1", "RUNNING", t0.plusSeconds(31));
        NodeExecutionResult res2 = executor.execute(new NodeExecutionContext(
                instance, configuredCondGraph, configuredCondGraph.findNode("join_1"), current2, new LinkedHashMap<>()));
        assertEquals(NodeExecutionResult.Action.WAIT_JOIN, res2.action());
        assertEquals(1, res2.output().get("arrivedBranches"));
        assertEquals(2, res2.output().get("requiredBranches"));
    }

    private WorkflowGraph forkJoinGraph(String joinStrategy) {
        return new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start", WorkflowNodeType.START.name(), "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", WorkflowNodeType.PARALLEL.name(), "分叉",
                                Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("branch_a", WorkflowNodeType.APPROVAL.name(), "分支A",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("branch_b", WorkflowNodeType.APPROVAL.name(), "分支B",
                                Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_1", WorkflowNodeType.PARALLEL.name(), "汇聚",
                                Map.of(), Map.of("mode", "JOIN", "joinStrategy", joinStrategy)),
                        new WorkflowGraph.WorkflowNode("after_join", WorkflowNodeType.APPROVAL.name(), "汇总审批",
                                Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "branch_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "branch_b", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "branch_a", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "branch_b", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e6", "join_1", "after_join", null, "")
                )
        );
    }

    private WfInstanceEntity sampleInstance() {
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UuidV7Util.nextId());
        inst.setTenantId("default");
        return inst;
    }

    private WfNodeExecutionEntity exec(UUID instanceId, String nodeId, String status, OffsetDateTime startedAt) {
        WfNodeExecutionEntity entity = new WfNodeExecutionEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setInstanceId(instanceId);
        entity.setNodeId(nodeId);
        entity.setStatus(status);
        entity.setStartedAt(startedAt);
        if ("COMPLETED".equals(status) || "RETURNED".equals(status) || "CANCELLED".equals(status)) {
            entity.setFinishedAt(startedAt.plusSeconds(1));
        }
        return entity;
    }
}
