package com.cudx.cloud.workflow.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;

import java.time.OffsetDateTime;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 工作流引擎实例状态与节点执行持久化协作者。
 * <p>
 * 负责实例等待态/终态落库、挂起状态推断、等待中节点与汇聚记录查询、
 * 失败输出附加待执行队列以及节点执行记录的插入与局部更新。
 */
final class WorkflowEngineStatePersistenceSupport {

    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=" + PgJsonbStringTypeHandler.class.getName();
    static final String OUTPUT_KEY_PENDING_QUEUE_NODES = "pendingQueueNodeIds";

    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WorkflowGraphRoundTopologySupport topologySupport;
    private final OptionalMapperSuppliers optionalMappers;

    /**
     * 可选 Mapper 动态读取器集合，兼容宿主引擎通过 setter 延迟注入 Mapper。
     *
     * @param taskMapper             审批任务 Mapper 读取器
     * @param controlledActionMapper 受控动作 Mapper 读取器
     */
    record OptionalMapperSuppliers(
            Supplier<WfTaskMapper> taskMapper,
            Supplier<WfControlledActionMapper> controlledActionMapper
    ) {
    }

    /**
     * 构造工作流引擎状态持久化协作者。
     *
     * @param instanceMapper      流程实例 Mapper
     * @param nodeExecutionMapper 节点执行记录 Mapper
     * @param topologySupport     拓扑与 JSON 读写协作者
     * @param optionalMappers     可选 Mapper 动态读取器集合
     */
    WorkflowEngineStatePersistenceSupport(
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WorkflowGraphRoundTopologySupport topologySupport,
            OptionalMapperSuppliers optionalMappers
    ) {
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.topologySupport = topologySupport;
        this.optionalMappers = optionalMappers;
    }

    /**
     * 保存流程实例挂起等待状态、当前活跃等待节点集合与最新上下文变量。
     *
     * @param instance     流程实例
     * @param waitingNodes 活跃等待节点 ID 集合
     * @param variables    流程上下文变量
     */
    void saveWaitingState(WfInstanceEntity instance, Set<String> waitingNodes, Map<String, Object> variables) {
        WorkflowInstanceStatus resolvedStatus = resolveWaitingInstanceStatus(instance.getId(), waitingNodes);
        instance.setStatus(resolvedStatus.name());
        instance.setFinishedAt(null);
        instance.setErrorMessage(null);
        instance.setCurrentNodeIds(topologySupport.writeJsonSafe(waitingNodes));
        instance.setVariables(topologySupport.writeJsonSafe(variables));
        persistInstanceState(instance);
    }

    /**
     * 根据剩余活跃挂起节点精确推导实例等待状态：
     * 并行场景下若仍有人工审批节点处于 WAITING，保留 WAITING_HUMAN（同时在 currentNodeIds 中保留 WAITING_ACTION 节点）；
     * 若仅剩受控动作等待节点，则标记为 WAITING_ACTION，避免把动作等待错误覆写为 WAITING_HUMAN。
     *
     * @param instanceId   流程实例 ID
     * @param waitingNodes 当前活跃挂起节点 ID 集合
     * @return 推导后的流程实例等待状态枚举
     */
    private WorkflowInstanceStatus resolveWaitingInstanceStatus(UUID instanceId, Set<String> waitingNodes) {
        if (instanceId == null || waitingNodes == null || waitingNodes.isEmpty()) {
            return WorkflowInstanceStatus.WAITING_HUMAN;
        }
        List<WfNodeExecutionEntity> activeWaiting = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .in(WfNodeExecutionEntity::getNodeId, waitingNodes)
                        .in(WfNodeExecutionEntity::getStatus, List.of(
                                WorkflowNodeExecutionStatus.WAITING.name(),
                                WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
        );
        if (activeWaiting == null || activeWaiting.isEmpty()) {
            return WorkflowInstanceStatus.WAITING_HUMAN;
        }
        boolean hasHumanWaiting = activeWaiting.stream()
                .anyMatch(e -> WorkflowNodeExecutionStatus.WAITING.name().equals(e.getStatus()));
        boolean hasActionWaiting = activeWaiting.stream()
                .anyMatch(e -> WorkflowNodeExecutionStatus.WAITING_ACTION.name().equals(e.getStatus()));
        if (!hasHumanWaiting && hasActionWaiting) {
            return WorkflowInstanceStatus.WAITING_ACTION;
        }
        return WorkflowInstanceStatus.WAITING_HUMAN;
    }

    /**
     * 完结前校验是否存在未收敛的并行汇聚节点（WAITING_JOIN）：
     * 若无任何剩余活跃待办/队列可再触发汇聚，则属于并行汇聚死锁/漏汇，必须将未收敛的汇聚节点标记为 FAILED
     * （确保失败重试入口可定位失败节点）并将实例收敛为 FAILED，而非错误 COMPLETED。
     *
     * @param instance  流程实例
     * @param variables 流程上下文变量
     */
    void completeOrFailIfUnjoined(WfInstanceEntity instance, Map<String, Object> variables) {
        if (hasActiveWaitingJoinExecution(instance.getId())) {
            String errMsg = "流程存在未收敛的并行汇聚节点（WAITING_JOIN），无法正常完结";
            OffsetDateTime now = OffsetDateTime.now();
            nodeExecutionMapper.update(
                    new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                            .eq(WfNodeExecutionEntity::getInstanceId, instance.getId())
                            .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.WAITING_JOIN.name())
                            .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.FAILED.name())
                            .set(WfNodeExecutionEntity::getErrorMessage, errMsg)
                            .set(WfNodeExecutionEntity::getFinishedAt, now)
            );
            failInstance(instance, errMsg, variables);
            return;
        }
        completeInstance(instance, variables);
    }

    /**
     * 将流程实例标记为已完成（COMPLETED），清空等待节点列表并持久化最终变量与完成时间。
     *
     * @param instance  流程实例
     * @param variables 最终上下文变量
     */
    private void completeInstance(WfInstanceEntity instance, Map<String, Object> variables) {
        OffsetDateTime now = OffsetDateTime.now();
        instance.setStatus(WorkflowInstanceStatus.COMPLETED.name());
        instance.setErrorMessage(null);
        instance.setCurrentNodeIds("[]");
        instance.setVariables(topologySupport.writeJsonSafe(variables));
        instance.setFinishedAt(now);
        persistInstanceState(instance);
    }

    /**
     * 将流程实例收敛为失败态（不覆盖原有变量快照）。
     *
     * @param instance     流程实例
     * @param errorMessage 失败原因说明
     */
    void failInstance(WfInstanceEntity instance, String errorMessage) {
        failInstance(instance, errorMessage, null);
    }

    /**
     * 将流程实例收敛为失败态，并同步取消同实例下未完成的并行待办、活跃节点及未执行受控动作。
     *
     * @param instance     流程实例
     * @param errorMessage 失败原因说明
     * @param variables    最新上下文变量（非 null 时一并持久化以支持失败重试）
     */
    void failInstance(WfInstanceEntity instance, String errorMessage, Map<String, Object> variables) {
        OffsetDateTime now = OffsetDateTime.now();
        WfTaskMapper taskMapper = optionalMappers.taskMapper().get();
        // 同步收敛同实例下并行分支遗留的待办、未完结节点与尚未执行的受控外部动作，防止孤儿待办滞留或超时覆写实例状态
        if (taskMapper != null && instance.getId() != null) {
            taskMapper.update(
                    new LambdaUpdateWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getInstanceId, instance.getId())
                            .in(WfTaskEntity::getStatus, List.of(
                                    WorkflowTaskStatus.PENDING.name(),
                                    WorkflowTaskStatus.WAITING_TURN.name()))
                            .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                            .set(WfTaskEntity::getHandledAt, now)
            );
        }
        if (instance.getId() != null) {
            nodeExecutionMapper.update(
                    new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                            .eq(WfNodeExecutionEntity::getInstanceId, instance.getId())
                            .in(WfNodeExecutionEntity::getStatus, List.of(
                                    WorkflowNodeExecutionStatus.RUNNING.name(),
                                    WorkflowNodeExecutionStatus.WAITING.name(),
                                    WorkflowNodeExecutionStatus.WAITING_JOIN.name(),
                                    WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
                            .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.CANCELLED.name())
                            .set(WfNodeExecutionEntity::getFinishedAt, now)
            );
        }
        WfControlledActionMapper controlledActionMapper = optionalMappers.controlledActionMapper().get();
        if (controlledActionMapper != null && instance.getId() != null) {
            controlledActionMapper.update(
                    new LambdaUpdateWrapper<WfControlledActionEntity>()
                            .eq(WfControlledActionEntity::getInstanceId, instance.getId())
                            .in(WfControlledActionEntity::getStatus, List.of(
                                    ControlledActionStatus.PENDING_APPROVAL.name(),
                                    ControlledActionStatus.APPROVED.name()))
                            .set(WfControlledActionEntity::getStatus, ControlledActionStatus.CANCELLED.name())
                            .set(WfControlledActionEntity::getExternalMessage,
                                    "流程执行失败，自动取消尚未执行的受控外部动作")
                            .set(WfControlledActionEntity::getUpdatedAt, now)
            );
        }
        instance.setStatus(WorkflowInstanceStatus.FAILED.name());
        instance.setCurrentNodeIds("[]");
        // 保留本轮已成功执行的同轮上游节点输出，确保下游故障恢复后重试仍可读取上游数据
        if (variables != null) {
            instance.setVariables(topologySupport.writeJsonSafe(variables));
        }
        instance.setErrorMessage(errorMessage);
        instance.setFinishedAt(now);
        persistInstanceState(instance);
    }

    /**
     * 查找指定并行汇聚节点当前活跃的 WAITING_JOIN 执行记录，用于多分支到达时复用同一轨迹。
     *
     * @param instanceId 流程实例 ID
     * @param nodeId     汇聚节点 ID
     * @return 活跃的 WAITING_JOIN 执行记录，不存在则返回 null
     */
    WfNodeExecutionEntity findActiveWaitingJoinExecution(UUID instanceId, String nodeId) {
        Page<WfNodeExecutionEntity> page = nodeExecutionMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getNodeId, nodeId)
                        .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.WAITING_JOIN.name())
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
        );
        if (page == null || page.getRecords() == null || page.getRecords().isEmpty()) {
            return null;
        }
        return page.getRecords().getFirst();
    }

    /**
     * 检查指定节点是否仍存在活跃的人工或受控动作等待执行记录（WAITING / WAITING_ACTION）。
     *
     * @param instanceId 流程实例 ID
     * @param nodeId     节点 ID
     * @return 存在活跃等待记录返回 true
     */
    boolean hasActiveWaitingExecution(UUID instanceId, String nodeId) {
        if (instanceId == null || nodeId == null || nodeId.isBlank()) {
            return false;
        }
        Long count = nodeExecutionMapper.selectCount(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getNodeId, nodeId)
                        .in(WfNodeExecutionEntity::getStatus, List.of(
                                WorkflowNodeExecutionStatus.WAITING.name(),
                                WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
        );
        return count != null && count > 0;
    }

    /**
     * 检查流程实例是否仍存在尚未收敛的并行汇聚节点（WAITING_JOIN）。
     *
     * @param instanceId 流程实例 ID
     * @return 存在未收敛汇聚节点返回 true
     */
    private boolean hasActiveWaitingJoinExecution(UUID instanceId) {
        if (instanceId == null) {
            return false;
        }
        Long count = nodeExecutionMapper.selectCount(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.WAITING_JOIN.name())
        );
        return count != null && count > 0;
    }

    /**
     * 将失败瞬间尚未出队的所有节点（含兄弟分支与已入队的 JOIN 节点）记录到失败节点的 {@code output_data} 中，
     * 避免并行分支或已入队的汇聚节点在失败返回时丢失。
     *
     * @param execution 当前失败的节点执行记录
     * @param queue     失败瞬间内存队列中尚未出队的节点 ID 队列
     */
    void attachPendingQueueToFailureOutput(
            WfNodeExecutionEntity execution,
            Deque<String> queue
    ) {
        if (execution == null || queue == null || queue.isEmpty()) {
            return;
        }
        Set<String> pendingNodeIds = new LinkedHashSet<>();
        for (String queuedId : queue) {
            if (queuedId == null || queuedId.isBlank() || queuedId.equals(execution.getNodeId())) {
                continue;
            }
            pendingNodeIds.add(queuedId);
        }
        if (pendingNodeIds.isEmpty()) {
            return;
        }
        Map<String, Object> output = topologySupport.readVariables(execution.getOutputData());
        output.put(OUTPUT_KEY_PENDING_QUEUE_NODES, List.copyOf(pendingNodeIds));
        execution.setOutputData(topologySupport.writeJsonSafe(output));
    }

    /**
     * 退回至开始节点时创建等待态开始节点执行记录，并将流程实例更新为 {@code WAITING_HUMAN}（显式清空失败信息与结束时间）。
     *
     * @param instance  流程实例
     * @param startNode 开始节点定义
     * @return 新建的开始节点执行记录（状态为 WAITING）
     */
    WfNodeExecutionEntity createPausedStartExecution(
            WfInstanceEntity instance,
            WorkflowGraph.WorkflowNode startNode
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        WfNodeExecutionEntity execution = new WfNodeExecutionEntity();
        execution.setId(UuidV7Util.nextId());
        execution.setTenantId(instance.getTenantId());
        execution.setInstanceId(instance.getId());
        execution.setNodeId(startNode.id());
        execution.setNodeName(startNode.label() != null && !startNode.label().isBlank() ? startNode.label() : "开始节点");
        execution.setNodeType(WorkflowNodeType.START.name());
        execution.setStatus(WorkflowNodeExecutionStatus.WAITING.name());
        execution.setInputData(instance.getVariables() != null ? instance.getVariables() : "{}");
        execution.setOutputData("{}");
        execution.setTokenUsage("{}");
        execution.setDurationMs(0L);
        execution.setStartedAt(now);
        nodeExecutionMapper.insert(execution);

        String currentNodesJson = topologySupport.writeJsonSafe(List.of(startNode.id()));
        instance.setStatus(WorkflowInstanceStatus.WAITING_HUMAN.name());
        instance.setErrorMessage(null);
        instance.setFinishedAt(null);
        instance.setCurrentNodeIds(currentNodesJson);
        instance.setUpdatedAt(now);
        // 显式清空 error_message 与 finished_at（避免 MyBatis-Plus updateById 默认忽略 null 字段导致旧值残留）
        instanceMapper.update(
                new LambdaUpdateWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getId, instance.getId())
                        .set(WfInstanceEntity::getStatus, WorkflowInstanceStatus.WAITING_HUMAN.name())
                        .set(WfInstanceEntity::getErrorMessage, null)
                        .set(WfInstanceEntity::getFinishedAt, null)
                        .set(WfInstanceEntity::getCurrentNodeIds, currentNodesJson, JSONB_TYPE_HANDLER_MAPPING)
                        .set(WfInstanceEntity::getUpdatedAt, now)
        );
        return execution;
    }

    /**
     * 跳转/重试推进前重置流程实例为 {@code RUNNING}，并显式清空 {@code error_message} 与 {@code finished_at}。
     *
     * @param instance 流程实例
     */
    void resetInstanceForJump(WfInstanceEntity instance) {
        instance.setCurrentNodeIds("[]");
        resumeRunning(instance);
    }

    /**
     * 恢复运行并清除失败终态，保留仍在等待的兄弟分支。
     *
     * @param instance 待恢复的实例
     */
    void resumeRunning(WfInstanceEntity instance) {
        instance.setStatus(WorkflowInstanceStatus.RUNNING.name());
        instance.setErrorMessage(null);
        instance.setFinishedAt(null);
        persistInstanceState(instance);
    }

    /**
     * 只保存引擎维护的状态与上下文，显式写入可空终态列，避免恢复后保留旧值。
     *
     * @param instance 已应用状态变更的实例
     */
    private void persistInstanceState(WfInstanceEntity instance) {
        instance.setUpdatedAt(OffsetDateTime.now());
        instanceMapper.update(new LambdaUpdateWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getId, instance.getId())
                .set(WfInstanceEntity::getStatus, instance.getStatus())
                .set(WfInstanceEntity::getErrorMessage, instance.getErrorMessage())
                .set(WfInstanceEntity::getFinishedAt, instance.getFinishedAt())
                .set(WfInstanceEntity::getCurrentNodeIds, instance.getCurrentNodeIds(), JSONB_TYPE_HANDLER_MAPPING)
                .set(instance.getVariables() != null, WfInstanceEntity::getVariables,
                        instance.getVariables(), JSONB_TYPE_HANDLER_MAPPING)
                .set(WfInstanceEntity::getUpdatedAt, instance.getUpdatedAt()));
    }

    /**
     * 创建运行中节点执行记录；非并行汇聚（JOIN）节点立即插入数据库，JOIN 节点延迟至执行结果确定后按需落库。
     *
     * @param instance  流程实例
     * @param node      流程图节点定义
     * @param nodeType  解析后的节点类型
     * @param variables 当前流程变量快照
     * @return 新建的运行中节点执行记录
     */
    WfNodeExecutionEntity createRunningExecution(
            WfInstanceEntity instance,
            WorkflowGraph.WorkflowNode node,
            WorkflowNodeType nodeType,
            Map<String, Object> variables
    ) {
        WfNodeExecutionEntity execution = new WfNodeExecutionEntity();
        execution.setId(UuidV7Util.nextId());
        execution.setTenantId(instance.getTenantId());
        execution.setInstanceId(instance.getId());
        execution.setNodeId(node.id());
        execution.setNodeName(node.label() != null ? node.label() : node.id());
        execution.setNodeType(nodeType.name());
        execution.setStatus(WorkflowNodeExecutionStatus.RUNNING.name());
        execution.setInputData(topologySupport.writeJsonSafe(variables));
        execution.setOutputData("{}");
        execution.setTokenUsage("{}");
        execution.setDurationMs(0L);
        execution.setStartedAt(OffsetDateTime.now());
        if (!topologySupport.isParallelJoinNode(node, nodeType)) {
            nodeExecutionMapper.insert(execution);
        }
        return execution;
    }

    /**
     * 持久化节点执行记录状态（按需新增或局部更新关键状态、输出与耗时字段）。
     *
     * @param execution    节点执行记录实体
     * @param shouldInsert 为 true 时执行插入，否则执行定向更新
     */
    void persistExecutionState(WfNodeExecutionEntity execution, boolean shouldInsert) {
        if (shouldInsert) {
            nodeExecutionMapper.insert(execution);
            return;
        }
        nodeExecutionMapper.update(
                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getId, execution.getId())
                        .set(WfNodeExecutionEntity::getStatus, execution.getStatus())
                        .set(WfNodeExecutionEntity::getOutputData, execution.getOutputData(), JSONB_TYPE_HANDLER_MAPPING)
                        .set(WfNodeExecutionEntity::getTokenUsage, execution.getTokenUsage(), JSONB_TYPE_HANDLER_MAPPING)
                        .set(WfNodeExecutionEntity::getDurationMs, execution.getDurationMs())
                        .set(WfNodeExecutionEntity::getErrorMessage, execution.getErrorMessage())
                        .set(WfNodeExecutionEntity::getFinishedAt, execution.getFinishedAt())
        );
    }
}
