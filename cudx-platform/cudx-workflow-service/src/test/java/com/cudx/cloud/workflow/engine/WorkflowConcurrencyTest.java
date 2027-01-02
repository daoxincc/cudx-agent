package com.cudx.cloud.workflow.engine;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.engine.executor.ParallelNodeExecutor;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.listener.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 工作流引擎高并发推进、PARALLEL FORK/JOIN（ALL & ANY）防重复触发与并行分支竞态收敛单元测试。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowConcurrencyTest {

    @Mock
    private WfInstanceMapper instanceMapper;
    @Mock
    private WfNodeExecutionMapper nodeExecutionMapper;
    @Mock
    private WorkflowListenerDispatcher listenerDispatcher;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initMybatisMeta() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, WfNodeExecutionEntity.class);
    }

    @Test
    @DisplayName("多实例高并发隔离：20 个虚拟线程并发推进各自流程实例，状态与输出变量互不串扰")
    void start_concurrentMultiInstancesRemainIsolated() throws Exception {
        AtomicInteger endExecCount = new AtomicInteger(0);
        WorkflowEngine engine = buildEngine(endExecCount, false);

        WorkflowGraph graph = new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始", Map.of()),
                        node("cond", WorkflowNodeType.CONDITION, "条件路由", Map.of()),
                        node("end-a", WorkflowNodeType.END, "路径A结束", Map.of()),
                        node("end-b", WorkflowNodeType.END, "路径B结束", Map.of())
                ),
                List.of(
                        edge("e1", "start", "cond", null),
                        edge("e2", "cond", "end-a", "even"),
                        edge("e3", "cond", "end-b", "odd")
                )
        );

        int concurrency = 20;
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<WfInstanceEntity>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < concurrency; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    WfInstanceEntity inst = buildInstance("tenant-" + (idx % 3),
                            "{\"start\":{\"index\":" + idx + "}}");
                    ready.countDown();
                    startGate.await(5, TimeUnit.SECONDS);
                    engine.start(inst, graph);
                    return inst;
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            startGate.countDown();

            for (int i = 0; i < concurrency; i++) {
                WfInstanceEntity finished = futures.get(i).get(10, TimeUnit.SECONDS);
                assertEquals(WorkflowInstanceStatus.COMPLETED.name(), finished.getStatus());
                String expectedBranch = (i % 2 == 0) ? "even" : "odd";
                assertTrue(finished.getVariables().contains("\"branch\":\"" + expectedBranch + "\""),
                        "实例 " + i + " 变量被串扰: " + finished.getVariables());
            }
        }
        assertEquals(concurrency, endExecCount.get());
    }

    @Test
    @DisplayName("PARALLEL FORK -> 双审批 -> JOIN(ALL) -> END：仅当全部并行分支完成后才汇聚放行且 END 仅执行一次")
    void parallelForkJoinAll_waitsForAllBranchesThenExecutesEndOnce() {
        List<WfNodeExecutionEntity> execStore = new CopyOnWriteArrayList<>();
        stubExecutionStore(execStore, "join-1");

        AtomicInteger endExecCount = new AtomicInteger(0);
        WorkflowEngine engine = buildEngine(endExecCount, true);
        WorkflowGraph graph = buildForkJoinGraph("ALL");
        WfInstanceEntity instance = buildInstance("tenant-a", "{}");

        // 1. 启动流程：FORK 广播到 approve-a 与 approve-b 后双双挂起
        engine.start(instance, graph);
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        assertTrue(instance.getCurrentNodeIds().contains("approve-a"));
        assertTrue(instance.getCurrentNodeIds().contains("approve-b"));
        assertEquals(0, endExecCount.get());

        // 2. 分支 A 完成，到达 JOIN(ALL) 时分支 B 尚未完成 -> 保持 WAITING_HUMAN，新建唯一一条 WAITING_JOIN 记录且无结束时间
        execStore.add(completedExec(instance.getId(), "approve-a"));
        engine.resumeAfterNode(instance, graph, "approve-a");
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());
        assertEquals(0, endExecCount.get());
        List<WfNodeExecutionEntity> joinExecsAfterFirst = execStore.stream()
                .filter(e -> "join-1".equals(e.getNodeId())).toList();
        assertEquals(1, joinExecsAfterFirst.size());
        assertEquals("WAITING_JOIN", joinExecsAfterFirst.getFirst().getStatus());
        assertEquals(null, joinExecsAfterFirst.getFirst().getFinishedAt());

        // 3. 分支 B 完成，到达 JOIN(ALL) 时复用并更新同一条汇聚记录为 COMPLETED -> 仅产生 1 条汇聚记录并执行 END 一次
        execStore.add(completedExec(instance.getId(), "approve-b"));
        engine.resumeAfterNode(instance, graph, "approve-b");
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        assertEquals(1, endExecCount.get());
        List<WfNodeExecutionEntity> joinExecsFinal = execStore.stream()
                .filter(e -> "join-1".equals(e.getNodeId())).toList();
        assertEquals(1, joinExecsFinal.size(), "同一轮次汇聚网关应合并为唯一一条记录");
        assertEquals("COMPLETED", joinExecsFinal.getFirst().getStatus());
        assertTrue(joinExecsFinal.getFirst().getFinishedAt() != null);
    }

    @Test
    @DisplayName("PARALLEL FORK -> 双审批 -> JOIN(ANY) -> END：先到达分支立即放行，后到达分支静默防重不二次触发 END")
    void parallelForkJoinAny_advancesOnFirstArrivalAndPreventsDuplicateTrigger() {
        List<WfNodeExecutionEntity> execStore = new CopyOnWriteArrayList<>();
        stubExecutionStore(execStore, "join-1");

        AtomicInteger endExecCount = new AtomicInteger(0);
        WorkflowEngine engine = buildEngine(endExecCount, true);
        WorkflowGraph graph = buildForkJoinGraph("ANY");
        WfInstanceEntity instance = buildInstance("tenant-a", "{}");

        engine.start(instance, graph);
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());

        // 分支 A 先到达 -> JOIN(ANY) 立即放行触发 END 一次（此时 approve-b 仍在挂起中）
        execStore.add(completedExec(instance.getId(), "approve-a"));
        engine.resumeAfterNode(instance, graph, "approve-a");
        assertEquals(1, endExecCount.get());
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instance.getStatus());

        // 分支 B 随后到达 -> JOIN 检测到 alreadyCompleted > 0，静默忽略，绝不重复触发 END 且不额外插入 WAITING_JOIN 记录
        execStore.add(completedExec(instance.getId(), "approve-b"));
        engine.resumeAfterNode(instance, graph, "approve-b");
        assertEquals(1, endExecCount.get(), "JOIN(ANY) 不应因第二个分支迟到而重复触发 END");
        assertEquals("[]", instance.getCurrentNodeIds());
        long joinRecordCount = execStore.stream().filter(e -> "join-1".equals(e.getNodeId())).count();
        assertEquals(1L, joinRecordCount, "JOIN(ANY) 迟到分支不应额外插入一条 WAITING_JOIN 记录");
    }

    @Test
    @DisplayName("双并行审批分支并发唤醒：在实例行锁串行保护下多线程同时提交审批，最终精确汇聚完成一次")
    void parallelBranches_concurrentResumeConvergesCleanlyUnderInstanceLock() throws Exception {
        List<WfNodeExecutionEntity> execStore = new CopyOnWriteArrayList<>();
        stubExecutionStore(execStore, "join-1");

        AtomicInteger endExecCount = new AtomicInteger(0);
        WorkflowEngine engine = buildEngine(endExecCount, true);
        WorkflowGraph graph = buildForkJoinGraph("ALL");
        WfInstanceEntity instance = buildInstance("tenant-a", "{}");
        engine.start(instance, graph);

        Object instanceRowLock = new Object();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch fire = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> f1 = pool.submit(() -> {
                ready.countDown();
                fire.await(5, TimeUnit.SECONDS);
                synchronized (instanceRowLock) {
                    execStore.add(completedExec(instance.getId(), "approve-a"));
                    engine.resumeAfterNode(instance, graph, "approve-a");
                }
                return null;
            });
            Future<?> f2 = pool.submit(() -> {
                ready.countDown();
                fire.await(5, TimeUnit.SECONDS);
                synchronized (instanceRowLock) {
                    execStore.add(completedExec(instance.getId(), "approve-b"));
                    engine.resumeAfterNode(instance, graph, "approve-b");
                }
                return null;
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            fire.countDown();
            f1.get(10, TimeUnit.SECONDS);
            f2.get(10, TimeUnit.SECONDS);
        }

        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instance.getStatus());
        assertEquals(1, endExecCount.get());
    }

    private void stubExecutionStore(List<WfNodeExecutionEntity> execStore, String joinNodeId) {
        when(nodeExecutionMapper.insert(any(WfNodeExecutionEntity.class))).thenAnswer(inv -> {
            WfNodeExecutionEntity e = inv.getArgument(0);
            execStore.add(e);
            return 1;
        });
        lenient().when(nodeExecutionMapper.selectPage(any(Page.class), any())).thenAnswer(inv -> {
            Page<WfNodeExecutionEntity> page = new Page<>(1, 1, false);
            List<WfNodeExecutionEntity> waitingJoins = execStore.stream()
                    .filter(e -> joinNodeId.equals(e.getNodeId()) && "WAITING_JOIN".equals(e.getStatus()))
                    .collect(Collectors.toList());
            page.setRecords(waitingJoins.isEmpty() ? List.of() : List.of(waitingJoins.getLast()));
            return page;
        });
        lenient().when(nodeExecutionMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(1);
        lenient().when(nodeExecutionMapper.selectList(any())).thenAnswer(inv ->
                execStore.stream()
                        .sorted((a, b) -> {
                            if (a.getStartedAt() != null && b.getStartedAt() != null) {
                                int cmp = b.getStartedAt().compareTo(a.getStartedAt());
                                if (cmp != 0) {
                                    return cmp;
                                }
                            }
                            if (a.getId() != null && b.getId() != null) {
                                return b.getId().compareTo(a.getId());
                            }
                            return 0;
                        })
                        .collect(Collectors.toList())
        );
    }

    private WorkflowEngine buildEngine(AtomicInteger endExecCount, boolean includeParallel) {
        NodeExecutor startExec = stubExecutor(WorkflowNodeType.START, ctx -> NodeExecutionResult.continueWith(Map.of()));
        NodeExecutor condExec = stubExecutor(WorkflowNodeType.CONDITION, ctx -> {
            Object startObj = ctx.variables().get("start");
            int idx = 0;
            if (startObj instanceof Map<?, ?> m && m.get("index") instanceof Number n) {
                idx = n.intValue();
            }
            String branch = (idx % 2 == 0) ? "even" : "odd";
            return NodeExecutionResult.continueBranch(branch, Map.of("branch", branch));
        });
        NodeExecutor approvalExec = stubExecutor(WorkflowNodeType.APPROVAL,
                ctx -> NodeExecutionResult.waitHuman(Map.of("waiting", true)));
        NodeExecutor endExec = stubExecutor(WorkflowNodeType.END, ctx -> {
            endExecCount.incrementAndGet();
            return NodeExecutionResult.completeWorkflow(Map.of("done", true));
        });

        List<NodeExecutor> executors = new ArrayList<>(List.of(startExec, condExec, approvalExec, endExec));
        if (includeParallel) {
            executors.add(new ParallelNodeExecutor(nodeExecutionMapper));
        }
        return new WorkflowEngine(executors, instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper);
    }

    private static WorkflowGraph buildForkJoinGraph(String joinStrategy) {
        return new WorkflowGraph(
                List.of(
                        node("start", WorkflowNodeType.START, "开始", Map.of()),
                        node("fork-1", WorkflowNodeType.PARALLEL, "并行分叉", Map.of("mode", "FORK")),
                        node("approve-a", WorkflowNodeType.APPROVAL, "法务审批", Map.of()),
                        node("approve-b", WorkflowNodeType.APPROVAL, "财务审批", Map.of()),
                        node("join-1", WorkflowNodeType.PARALLEL, "并行汇聚",
                                Map.of("mode", "JOIN", "joinStrategy", joinStrategy)),
                        node("end", WorkflowNodeType.END, "结束", Map.of())
                ),
                List.of(
                        edge("e1", "start", "fork-1", null),
                        edge("e2", "fork-1", "approve-a", null),
                        edge("e3", "fork-1", "approve-b", null),
                        edge("e4", "approve-a", "join-1", null),
                        edge("e5", "approve-b", "join-1", null),
                        edge("e6", "join-1", "end", null)
                )
        );
    }

    private static WfInstanceEntity buildInstance(String tenantId, String variables) {
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId(tenantId);
        inst.setDefinitionId(UUID.randomUUID());
        inst.setVersion(1);
        inst.setStatus(WorkflowInstanceStatus.RUNNING.name());
        inst.setVariables(variables);
        inst.setCurrentNodeIds("[]");
        return inst;
    }

    private static WfNodeExecutionEntity completedExec(UUID instanceId, String nodeId) {
        WfNodeExecutionEntity e = new WfNodeExecutionEntity();
        e.setId(UuidV7Util.nextId());
        e.setInstanceId(instanceId);
        e.setNodeId(nodeId);
        e.setStatus("COMPLETED");
        e.setStartedAt(OffsetDateTime.now().plusNanos(1_000_000));
        e.setFinishedAt(OffsetDateTime.now().plusNanos(2_000_000));
        return e;
    }

    private static WorkflowGraph.WorkflowNode node(String id, WorkflowNodeType type, String label,
                                                   Map<String, Object> config) {
        return new WorkflowGraph.WorkflowNode(id, type.name(), label, Map.of(), config);
    }

    private static WorkflowGraph.WorkflowEdge edge(String id, String source, String target, String sourceHandle) {
        return new WorkflowGraph.WorkflowEdge(id, source, target, sourceHandle, null);
    }

    private static NodeExecutor stubExecutor(WorkflowNodeType type,
                                             java.util.function.Function<NodeExecutionContext, NodeExecutionResult> fn) {
        return new NodeExecutor() {
            @Override
            public WorkflowNodeType supportedType() {
                return type;
            }

            @Override
            public NodeExecutionResult execute(NodeExecutionContext context) {
                return fn.apply(context);
            }
        };
    }
}
