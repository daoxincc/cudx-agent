package com.cudx.cloud.workflow.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.workflow.enums.ApprovalMode;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.engine.model.ApprovalNumericConfig;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.ParallelGatewayMode;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;

import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流审批任务序位与加签链路协作者：负责依次审批/会签/或签序位推进、加签链路记录与迁移、
 * 任务克隆、取消剩余任务、节点执行态切换与收口、并行汇聚变量清理及审批模式/通过率解析。
 */
final class WorkflowTaskSequenceAndLinkHelper {

    private static final String ADD_SIGN_LINKS_KEY = "addSignLinks";
    static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=" + PgJsonbStringTypeHandler.class.getName();

    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfTaskMapper taskMapper;
    private final WorkflowTaskRejectAndAuditHelper rejectAndAuditHelper;

    /**
     * 构造方法，注入实例/节点/任务数据访问组件及驳回与审计协作者。
     *
     * @param instanceMapper       流程实例数据访问组件
     * @param nodeExecutionMapper  节点执行记录数据访问组件
     * @param taskMapper           审批任务数据访问组件
     * @param rejectAndAuditHelper 驳回与审计协作者
     */
    WorkflowTaskSequenceAndLinkHelper(
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowTaskRejectAndAuditHelper rejectAndAuditHelper
    ) {
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.taskMapper = taskMapper;
        this.rejectAndAuditHelper = rejectAndAuditHelper;
    }

    /**
     * 任务克隆规格（含原任务快照、新经办人、顺位序号与初始状态）。
     *
     * @param origin        原审批任务实体
     * @param assigneeId    新审批人用户 ID
     * @param assigneeName  新审批人显示名
     * @param sequenceOrder 审批顺位序号
     * @param status        新任务初始状态
     * @param now           当前时间
     */
    record TaskCloneSpec(
            WfTaskEntity origin,
            String assigneeId,
            String assigneeName,
            int sequenceOrder,
            String status,
            OffsetDateTime now
    ) {}

    /**
     * 将同节点下所有 {@code sequenceOrder >= fromOrder} 的 {@code WAITING_TURN} 任务序号整体后移 1 位，
     * 确保前加签与后加签后依次审批顺序严格单调唯一。
     *
     * @param nodeExecutionId 节点执行记录 ID
     * @param fromOrder       起始需要后移的序号下界（含）
     * @param excludeTaskId   无需后移的排除任务 ID
     */
    void shiftWaitingTurnOrders(UUID nodeExecutionId, int fromOrder, UUID excludeTaskId) {
        if (nodeExecutionId == null) {
            return;
        }
        List<WfTaskEntity> trailingTasks = taskMapper.selectList(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getNodeExecutionId, nodeExecutionId)
                        .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.WAITING_TURN.name())
                        .ge(WfTaskEntity::getSequenceOrder, fromOrder)
                        .orderByDesc(WfTaskEntity::getSequenceOrder)
        );
        if (trailingTasks == null || trailingTasks.isEmpty()) {
            return;
        }
        for (WfTaskEntity trailing : trailingTasks) {
            if (trailing.getId() != null && trailing.getId().equals(excludeTaskId)) {
                continue;
            }
            int currentOrder = trailing.getSequenceOrder() != null ? trailing.getSequenceOrder() : fromOrder;
            int shiftedOrder = currentOrder + 1;
            taskMapper.update(
                    new LambdaUpdateWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getId, trailing.getId())
                            .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.WAITING_TURN.name())
                            .set(WfTaskEntity::getSequenceOrder, shiftedOrder)
            );
            trailing.setSequenceOrder(shiftedOrder);
        }
    }

    /**
     * 基于原任务快照克隆生成转办或加签后的新任务实体。
     *
     * @param spec 任务克隆规格（含新经办人、序号与初始状态）
     * @return 新建的审批任务实体
     */
    WfTaskEntity cloneTaskForAssignee(TaskCloneSpec spec) {
        WfTaskEntity origin = spec.origin();
        WfTaskEntity copy = new WfTaskEntity();
        copy.setId(UuidV7Util.nextId());
        copy.setTenantId(origin.getTenantId());
        copy.setOrgId(origin.getOrgId());
        copy.setInstanceId(origin.getInstanceId());
        copy.setNodeExecutionId(origin.getNodeExecutionId());
        copy.setFlowName(origin.getFlowName());
        copy.setInstanceTitle(origin.getInstanceTitle());
        copy.setStarterName(origin.getStarterName());
        copy.setNodeId(origin.getNodeId());
        copy.setNodeName(origin.getNodeName());
        copy.setAssigneeId(spec.assigneeId());
        copy.setAssigneeName(spec.assigneeName());
        copy.setApprovalMode(origin.getApprovalMode());
        copy.setSequenceOrder(spec.sequenceOrder());
        copy.setStatus(spec.status());
        copy.setComment("");
        copy.setActionId(origin.getActionId());
        copy.setRemindAt(origin.getRemindAt());
        copy.setDueAt(origin.getDueAt());
        return copy;
    }

    /**
     * 将下一顺位 WAITING_TURN 任务按主键与前置状态原子激活为 PENDING，激活成功后向对应审批人发送待办通知。
     *
     * @param nextTurn 待激活任务实体
     * @param instance 所属流程实例
     */
    void activateNextTurnTask(WfTaskEntity nextTurn, WfInstanceEntity instance) {
        int activated = taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getId, nextTurn.getId())
                        .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.WAITING_TURN.name())
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
        );
        if (activated > 0) {
            nextTurn.setStatus(WorkflowTaskStatus.PENDING.name());
            rejectAndAuditHelper.notifyAssignee(
                    nextTurn, "轮到您审批流程【" + instance.getFlowName() + " - " + nextTurn.getNodeName() + "】");
        }
    }

    /**
     * 按依次审批（SEQUENTIAL）顺序查找下一位待唤醒任务。
     *
     * @param siblingTasks 同节点执行记录下的全部审批任务列表
     * @return 下一位待唤醒的 WAITING_TURN 任务，不存在时返回 null
     */
    WfTaskEntity findNextSequentialWaitingTurn(List<WfTaskEntity> siblingTasks) {
        return siblingTasks.stream()
                .filter(t -> WorkflowTaskStatus.WAITING_TURN.name().equals(t.getStatus()))
                .min(Comparator.comparingInt((WfTaskEntity t) -> t.getSequenceOrder() != null ? t.getSequenceOrder() : Integer.MAX_VALUE)
                        .thenComparing(WfTaskEntity::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .orElse(null);
    }

    /**
     * 查找当前任务在加签链中的直接后继 WAITING_TURN 任务。
     * <p>若节点执行记录中维护了 {@code addSignLinks}，则严格按前驱任务 ID 精确匹配直接后继，
     * 防止或签/会签中其他并行审批人提前唤醒无关审批链的挂起任务。</p>
     *
     * @param currentTask  当前刚刚通过的审批任务
     * @param siblingTasks 同节点执行记录下的全部审批任务列表
     * @return 直接后继 WAITING_TURN 任务，不存在时返回 null
     */
    WfTaskEntity findLinkedWaitingTurnTask(WfTaskEntity currentTask, List<WfTaskEntity> siblingTasks) {
        if (currentTask == null || currentTask.getId() == null) {
            return null;
        }
        Map<String, String> links = loadAddSignLinks(currentTask.getNodeExecutionId());
        if (!links.isEmpty()) {
            String nextTaskId = links.get(currentTask.getId().toString());
            if (nextTaskId == null || nextTaskId.isBlank()) {
                return null;
            }
            return siblingTasks.stream()
                    .filter(t -> t.getId() != null && nextTaskId.equals(t.getId().toString()))
                    .filter(t -> WorkflowTaskStatus.WAITING_TURN.name().equals(t.getStatus()))
                    .findFirst()
                    .orElse(null);
        }
        // 兼容升级前未写入 addSignLinks 的历史单链数据：仅当不存在其他并行 PENDING 任务时才允许兜底唤醒
        boolean hasOtherPending = siblingTasks.stream()
                .anyMatch(t -> !currentTask.getId().equals(t.getId())
                        && WorkflowTaskStatus.PENDING.name().equals(t.getStatus()));
        if (hasOtherPending) {
            return null;
        }
        return findNextSequentialWaitingTurn(siblingTasks);
    }

    /**
     * 在节点执行记录 {@code outputData.addSignLinks} 中登记 {@code predecessorId -> successorId} 的加签唤醒链。
     *
     * @param nodeExecutionId 节点执行记录 ID
     * @param predecessorId   前驱任务 ID
     * @param successorId     后继任务 ID
     */
    void recordAddSignLink(UUID nodeExecutionId, UUID predecessorId, UUID successorId) {
        if (nodeExecutionId == null || predecessorId == null || successorId == null) {
            return;
        }
        WfNodeExecutionEntity execution = nodeExecutionMapper.selectById(nodeExecutionId);
        if (execution == null) {
            return;
        }
        Map<String, Object> outputMap = rejectAndAuditHelper.readJsonMap(execution.getOutputData());
        Map<String, String> links = extractAddSignLinks(outputMap);
        String predKey = predecessorId.toString();
        String succKey = successorId.toString();
        String existingNext = links.get(predKey);
        if (existingNext != null && !existingNext.isBlank() && !existingNext.equals(succKey)) {
            links.put(succKey, existingNext);
        }
        links.put(predKey, succKey);
        outputMap.put(ADD_SIGN_LINKS_KEY, links);
        String serialized = rejectAndAuditHelper.writeJsonSafe(outputMap);
        execution.setOutputData(serialized);
        nodeExecutionMapper.update(
                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getId, nodeExecutionId)
                        .set(WfNodeExecutionEntity::getOutputData, serialized, JSONB_TYPE_HANDLER_MAPPING)
        );
    }

    /**
     * 任务转办时同步迁移 {@code addSignLinks} 中的前驱/后继任务 ID，确保转办后依然能精准唤醒后续加签人。
     *
     * @param nodeExecutionId 节点执行记录 ID
     * @param oldTaskId       原审批任务 ID
     * @param newTaskId       转办后新建的审批任务 ID
     */
    void migrateAddSignLinkOnTransfer(UUID nodeExecutionId, UUID oldTaskId, UUID newTaskId) {
        if (nodeExecutionId == null || oldTaskId == null || newTaskId == null) {
            return;
        }
        WfNodeExecutionEntity execution = nodeExecutionMapper.selectById(nodeExecutionId);
        if (execution == null) {
            return;
        }
        Map<String, Object> outputMap = rejectAndAuditHelper.readJsonMap(execution.getOutputData());
        Map<String, String> links = extractAddSignLinks(outputMap);
        if (links.isEmpty()) {
            return;
        }
        String oldKey = oldTaskId.toString();
        String newKey = newTaskId.toString();
        boolean changed = false;
        if (links.containsKey(oldKey)) {
            String target = links.remove(oldKey);
            links.put(newKey, target);
            changed = true;
        }
        for (Map.Entry<String, String> entry : links.entrySet()) {
            if (oldKey.equals(entry.getValue())) {
                entry.setValue(newKey);
                changed = true;
            }
        }
        if (!changed) {
            return;
        }
        outputMap.put(ADD_SIGN_LINKS_KEY, links);
        String serialized = rejectAndAuditHelper.writeJsonSafe(outputMap);
        execution.setOutputData(serialized);
        nodeExecutionMapper.update(
                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getId, nodeExecutionId)
                        .set(WfNodeExecutionEntity::getOutputData, serialized, JSONB_TYPE_HANDLER_MAPPING)
        );
    }

    /**
     * 从节点执行记录输出中加载加签前驱到后继任务 ID 的唤醒映射。
     *
     * @param nodeExecutionId 节点执行记录 ID
     * @return 加签唤醒链映射（前驱 taskId -> 后继 taskId）
     */
    private Map<String, String> loadAddSignLinks(UUID nodeExecutionId) {
        if (nodeExecutionId == null) {
            return Map.of();
        }
        WfNodeExecutionEntity execution = nodeExecutionMapper.selectById(nodeExecutionId);
        if (execution == null) {
            return Map.of();
        }
        return extractAddSignLinks(rejectAndAuditHelper.readJsonMap(execution.getOutputData()));
    }

    /**
     * 从节点输出映射中提取并复制 {@code addSignLinks} 字符串键值映射。
     *
     * @param outputMap 节点输出映射
     * @return 加签唤醒链映射
     */
    private Map<String, String> extractAddSignLinks(Map<String, Object> outputMap) {
        Map<String, String> links = new LinkedHashMap<>();
        if (outputMap == null) {
            return links;
        }
        Object raw = outputMap.get(ADD_SIGN_LINKS_KEY);
        if (raw instanceof Map<?, ?> rawMap) {
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    links.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                }
            }
        }
        return links;
    }

    /**
     * 解析会签节点配置的通过比例（1~100，未配置或格式非法时默认 100%）。
     *
     * @param graph  流程定义图模型
     * @param nodeId 审批节点 ID
     * @return 会签通过比例百分比
     */
    int resolvePassRatio(WorkflowGraph graph, String nodeId) {
        WorkflowGraph.WorkflowNode node = graph != null ? graph.findNode(nodeId) : null;
        Object raw = node == null ? null : node.safeConfig().get("passRatio");
        int value = ApprovalNumericConfig.parseInteger(raw).orElse(ApprovalNumericConfig.FULL_PERCENT);
        return Math.clamp(value, 1, ApprovalNumericConfig.FULL_PERCENT);
    }

    /**
     * 解析审批模式枚举，为空或非法时默认返回 ANY（或签）。
     *
     * @param raw 原始审批模式字符串
     * @return 审批模式枚举
     */
    ApprovalMode parseApprovalMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return ApprovalMode.ANY;
        }
        try {
            return ApprovalMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return ApprovalMode.ANY;
        }
    }

    /**
     * 取消同一节点执行下除当前已完成任务外的其余未办待办（PENDING / WAITING_TURN）。
     *
     * @param siblings  同节点所有任务列表
     * @param excludeId 需保留的当前任务 ID
     * @param now       取消时间
     */
    void cancelRemainingTasks(List<WfTaskEntity> siblings, UUID excludeId, OffsetDateTime now) {
        for (WfTaskEntity sibling : siblings) {
            if (sibling.getId().equals(excludeId)) {
                continue;
            }
            if (WorkflowTaskStatus.PENDING.name().equals(sibling.getStatus())
                    || WorkflowTaskStatus.WAITING_TURN.name().equals(sibling.getStatus())) {
                int cancelled = taskMapper.update(
                        new LambdaUpdateWrapper<WfTaskEntity>()
                                .eq(WfTaskEntity::getId, sibling.getId())
                                .in(WfTaskEntity::getStatus, List.of(
                                        WorkflowTaskStatus.PENDING.name(),
                                        WorkflowTaskStatus.WAITING_TURN.name()))
                                .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                                .set(WfTaskEntity::getHandledAt, now)
                );
                if (cancelled > 0) {
                    sibling.setStatus(WorkflowTaskStatus.CANCELLED.name());
                    sibling.setHandledAt(now);
                }
            }
        }
    }

    /**
     * 原子将审批节点执行记录由 RUNNING/WAITING 推进至 WAITING_ACTION（等待外部受控动作闭环）。
     *
     * @param nodeExecutionId 节点执行记录 ID
     * @param now             当前时间
     * @return 成功抢占状态流转返回 {@code true}
     */
    boolean transitionNodeToWaitingAction(UUID nodeExecutionId, OffsetDateTime now) {
        if (nodeExecutionId == null) {
            return true;
        }
        return nodeExecutionMapper.update(
                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getId, nodeExecutionId)
                        .in(WfNodeExecutionEntity::getStatus, List.of(
                                WorkflowNodeExecutionStatus.RUNNING.name(),
                                WorkflowNodeExecutionStatus.WAITING.name()))
                        .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.WAITING_ACTION.name())
        ) > 0;
    }

    /**
     * 原子完结节点执行记录并记录耗时，防止并发审批重复推进下游节点。
     *
     * @param nodeExecutionId 节点执行记录 ID
     * @param status          目标终态（COMPLETED / RETURNED）
     * @param now             完结时间
     * @return 成功抢占完结权返回 {@code true}
     */
    boolean finishNodeExecution(UUID nodeExecutionId, String status, OffsetDateTime now) {
        if (nodeExecutionId == null) {
            return true;
        }
        WfNodeExecutionEntity exec = nodeExecutionMapper.selectById(nodeExecutionId);
        LambdaUpdateWrapper<WfNodeExecutionEntity> wrapper = new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                .eq(WfNodeExecutionEntity::getId, nodeExecutionId)
                .in(WfNodeExecutionEntity::getStatus, List.of(
                        WorkflowNodeExecutionStatus.RUNNING.name(),
                        WorkflowNodeExecutionStatus.WAITING.name()))
                .set(WfNodeExecutionEntity::getStatus, status)
                .set(WfNodeExecutionEntity::getFinishedAt, now);
        if (exec != null && exec.getStartedAt() != null) {
            long durationMs = Math.max(0L, now.toInstant().toEpochMilli() - exec.getStartedAt().toInstant().toEpochMilli());
            wrapper.set(WfNodeExecutionEntity::getDurationMs, durationMs);
        }
        return nodeExecutionMapper.update(wrapper) > 0;
    }

    /**
     * 取消同流程实例下除指定记录外的其他活跃节点执行记录（防止驳回后残留并行分支状态）。
     *
     * @param instanceId         流程实例 ID
     * @param excludeExecutionId 需排除的当前节点执行 ID
     * @param now                取消时间
     */
    void cancelOtherActiveExecutions(UUID instanceId, UUID excludeExecutionId, OffsetDateTime now) {
        LambdaUpdateWrapper<WfNodeExecutionEntity> wrapper = new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                .in(WfNodeExecutionEntity::getStatus, List.of(
                        WorkflowNodeExecutionStatus.RUNNING.name(),
                        WorkflowNodeExecutionStatus.WAITING.name(),
                        WorkflowNodeExecutionStatus.WAITING_JOIN.name(),
                        WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
                .set(WfNodeExecutionEntity::getStatus, WorkflowNodeExecutionStatus.CANCELLED.name())
                .set(WfNodeExecutionEntity::getFinishedAt, now);
        if (excludeExecutionId != null) {
            wrapper.ne(WfNodeExecutionEntity::getId, excludeExecutionId);
        }
        nodeExecutionMapper.update(wrapper);
    }

    /**
     * 按当前审批任务的审批模式（依次审批/或签/会签）推进同节点序位或加签链，并返回当前审批节点是否已满足完成条件。
     *
     * @param instance 流程实例实体
     * @param graph    流程定义图模型
     * @param task     刚刚审批通过的任务实体
     * @param now      审批处理时间
     * @return 当前审批节点已满足完成条件返回 {@code true}，否则返回 {@code false}
     */
    boolean advanceApprovalAndCheckCompleted(
            WfInstanceEntity instance,
            WorkflowGraph graph,
            WfTaskEntity task,
            OffsetDateTime now
    ) {
        List<WfTaskEntity> siblingTasks = taskMapper.selectList(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getNodeExecutionId, task.getNodeExecutionId())
                        .orderByAsc(WfTaskEntity::getSequenceOrder)
        );
        ApprovalMode mode = parseApprovalMode(task.getApprovalMode());
        if (mode == ApprovalMode.SEQUENTIAL) {
            WfTaskEntity nextWaitingTurn = findNextSequentialWaitingTurn(siblingTasks);
            if (nextWaitingTurn != null) {
                activateNextTurnTask(nextWaitingTurn, instance);
                return false;
            }
            return true;
        }
        // 非依次审批（ANY / ALL）模式下，仅唤醒明确挂接在当前任务加签链上的直接后继，
        // 严禁另一条并行分支（如或签/会签中的审批人 B）跨链唤醒 A 的前/后加签待办
        WfTaskEntity linkedWaitingTurn = findLinkedWaitingTurnTask(task, siblingTasks);
        if (linkedWaitingTurn != null) {
            activateNextTurnTask(linkedWaitingTurn, instance);
            return false;
        }
        if (mode == ApprovalMode.ANY) {
            cancelRemainingTasks(siblingTasks, task.getId(), now);
            return true;
        }
        if (mode == ApprovalMode.ALL) {
            int passRatio = resolvePassRatio(graph, task.getNodeId());
            List<WfTaskEntity> validTasks = siblingTasks.stream()
                    .filter(t -> !WorkflowTaskStatus.TRANSFERRED.name().equals(t.getStatus())
                            && !WorkflowTaskStatus.CANCELLED.name().equals(t.getStatus()))
                    .toList();
            long approvedCount = validTasks.stream()
                    .filter(t -> WorkflowTaskStatus.APPROVED.name().equals(t.getStatus()))
                    .count();
            int totalCount = Math.max(1, validTasks.size());
            if (approvedCount * ApprovalNumericConfig.FULL_PERCENT >= (long) totalCount * passRatio) {
                cancelRemainingTasks(siblingTasks, task.getId(), now);
                return true;
            }
        }
        return false;
    }

    /**
     * 作废指定流程实例下所有尚未完成的审批待办（PENDING / WAITING_TURN）。
     *
     * @param instanceId 流程实例 ID
     * @param now        作废时间
     */
    void cancelAllPendingTasksByInstance(UUID instanceId, OffsetDateTime now) {
        taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, instanceId)
                        .in(WfTaskEntity::getStatus, List.of(
                                WorkflowTaskStatus.PENDING.name(),
                                WorkflowTaskStatus.WAITING_TURN.name()))
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                        .set(WfTaskEntity::getHandledAt, now)
        );
    }

    /**
     * 将指定流程实例下所有仍处于活跃状态的节点执行记录统一置为 EXPIRED。
     *
     * @param instanceId 流程实例 ID
     * @param now        超时失效时间
     */
    void expireAllActiveExecutions(UUID instanceId, OffsetDateTime now) {
        nodeExecutionMapper.update(
                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .in(WfNodeExecutionEntity::getStatus, List.of(
                                WorkflowNodeExecutionStatus.RUNNING.name(),
                                WorkflowNodeExecutionStatus.WAITING.name(),
                                WorkflowNodeExecutionStatus.WAITING_JOIN.name(),
                                WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
                        .set(WfNodeExecutionEntity::getStatus, WorkflowTaskStatus.EXPIRED.name())
                        .set(WfNodeExecutionEntity::getFinishedAt, now)
        );
    }

    /**
     * 清理流程实例变量中各并行汇聚（JOIN）节点的到达计数状态，避免驳回重跑时跨轮次误判已汇聚。
     *
     * @param instance 流程实例实体
     * @param graph    流程定义图模型
     * @param now      当前时间
     */
    void clearJoinVariables(WfInstanceEntity instance, WorkflowGraph graph, OffsetDateTime now) {
        if (instance == null || graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
            return;
        }
        Map<String, Object> variables = rejectAndAuditHelper.readJsonMap(instance.getVariables());
        if (variables.isEmpty()) {
            return;
        }
        boolean removed = false;
        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node == null || !WorkflowNodeType.PARALLEL.name().equalsIgnoreCase(node.type())) {
                continue;
            }
            if (ParallelGatewayMode.parseOrDefault(node.safeConfig().get("mode")) == ParallelGatewayMode.JOIN
                    && variables.remove(node.id()) != null) {
                removed = true;
            }
        }
        if (removed) {
            instance.setVariables(rejectAndAuditHelper.writeJsonSafe(variables));
            // 退回时只移除汇聚变量，避免回写旧的流程状态或表单快照。
            instanceMapper.update(new LambdaUpdateWrapper<WfInstanceEntity>()
                    .eq(WfInstanceEntity::getId, instance.getId())
                    .set(WfInstanceEntity::getVariables, instance.getVariables(), JSONB_TYPE_HANDLER_MAPPING)
                    .set(WfInstanceEntity::getUpdatedAt, now));
        }
    }
}
