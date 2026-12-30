package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.api.workflow.enums.AddSignMode;
import com.cudx.cloud.api.workflow.enums.ApprovalMode;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.RejectStrategy;
import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.ParallelGatewayMode;
import com.cudx.cloud.workflow.enums.TaskTimeoutAction;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowTaskQueryMode;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.form.FormFieldChange;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 工作流人工审批任务协作者：负责待办/已办分页、办理审批（会签/或签/依次审批）、转办、加签与驳回退回。
 */
@Slf4j
@Component
public class WorkflowTaskActionSupport {

    private static final String ADD_SIGN_LINKS_KEY = "addSignLinks";
    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=" + PgJsonbStringTypeHandler.class.getName();

    private final WfDefinitionVersionMapper versionMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfTaskMapper taskMapper;
    private final WorkflowEngine workflowEngine;
    private final WorkflowFormService workflowFormService;
    private final WorkflowParticipantResolver participantResolver;
    private final WorkflowListenerDispatcher listenerDispatcher;
    private final NoticeSender noticeSender;
    private final ObjectMapper objectMapper;
    private WfControlledActionMapper controlledActionMapper;

    /** 注入受控外部动作 Mapper（可选，兼容轻量单元测试）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setControlledActionMapper(WfControlledActionMapper controlledActionMapper) {
        this.controlledActionMapper = controlledActionMapper;
    }

    /**
     * 构造方法，注入任务与实例数据访问组件、工作流引擎、表单服务、监听器与通知发送器。
     */
    public WorkflowTaskActionSupport(
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            WorkflowParticipantResolver participantResolver,
            WorkflowListenerDispatcher listenerDispatcher,
            NoticeSender noticeSender,
            ObjectMapper objectMapper
    ) {
        this.versionMapper = versionMapper;
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.taskMapper = taskMapper;
        this.workflowEngine = workflowEngine;
        this.workflowFormService = workflowFormService;
        this.participantResolver = participantResolver;
        this.listenerDispatcher = listenerDispatcher;
        this.noticeSender = noticeSender;
        this.objectMapper = objectMapper;
    }

    /**
     * 分页查询当前用户的待办或已办任务。
     *
     * @param user  当前登录用户上下文
     * @param mode  查询模式（TODO / DONE）
     * @param query 分页与筛选参数
     * @return 审批任务分页结果
     */
    public PageResult<WfTaskEntity> pageMyTasks(UserContext user, String mode, WorkflowPageQuery query) {
        boolean isDone = WorkflowTaskQueryMode.DONE.name().equalsIgnoreCase(mode);
        LambdaQueryWrapper<WfTaskEntity> wrapper = new LambdaQueryWrapper<WfTaskEntity>()
                .eq(WfTaskEntity::getTenantId, normalizeTenant(user.tenantId()))
                .eq(WfTaskEntity::getAssigneeId, user.userId());
        if (isDone) {
            wrapper.in(WfTaskEntity::getStatus, List.of(
                    WorkflowTaskStatus.APPROVED.name(),
                    WorkflowTaskStatus.REJECTED.name(),
                    WorkflowTaskStatus.TRANSFERRED.name()))
                    .orderByDesc(WfTaskEntity::getHandledAt);
        } else {
            wrapper.eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                    .orderByDesc(WfTaskEntity::getCreatedAt);
        }
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(WfTaskEntity::getInstanceTitle, kw)
                    .or()
                    .like(WfTaskEntity::getFlowName, kw)
                    .or()
                    .like(WfTaskEntity::getNodeName, kw));
        }
        Page<WfTaskEntity> page = taskMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    /**
     * 办理审批任务（同意或发起人重新提交），按会签/或签/依次审批策略推进流程。
     *
     * @param user   当前审批人上下文
     * @param taskId 审批任务 ID
     * @param req    办理请求
     * @return 更新后的流程实例
     */
    @Transactional(rollbackFor = Exception.class)
    public WfInstanceEntity handleTask(UserContext user, UUID taskId, HandleTaskRequest req) {
        return handleTaskInternal(user, taskId, req, false);
    }

    /**
     * 系统超时调度自动通过指定已到期的普通审批任务（不适用于绑定受控外部动作的任务）。
     *
     * @param systemUser 系统调度上下文
     * @param taskId     审批任务 ID
     * @param comment    超时自动通过意见
     * @return 更新后的流程实例
     */
    @Transactional(rollbackFor = Exception.class)
    public WfInstanceEntity autoApproveOverdueTask(UserContext systemUser, UUID taskId, String comment) {
        String safeComment = (comment != null && !comment.isBlank()) ? comment.trim() : "审批超时，系统自动通过";
        return handleTaskInternal(systemUser, taskId,
                new HandleTaskRequest(TaskHandleAction.APPROVE, safeComment, null), true);
    }

    /**
     * 办理审批任务的内部核心实现：加实例排他锁、校验合并表单、更新任务状态，并按审批模式（依次/或签/会签）推进节点与受控动作挂起。
     *
     * @param user                      当前审批人或系统上下文
     * @param taskId                    审批任务 ID
     * @param req                       办理请求
     * @param allowOverdueSystemApprove 是否允许系统超时自动通过已逾期任务
     * @return 更新后的流程实例
     */
    private WfInstanceEntity handleTaskInternal(
            UserContext user,
            UUID taskId,
            HandleTaskRequest req,
            boolean allowOverdueSystemApprove
    ) {
        if (req == null || req.action() == null) {
            // 审批动作不能为空
            throw BusinessException.of(WorkflowErrorCode.TASK_ACTION_REQUIRED);
        }
        TaskHandleAction action = req.action();
        if (action == TaskHandleAction.REJECT) {
            // 审批人无权中止流程，请使用驳回（退回至指定节点）操作
            throw BusinessException.of(WorkflowErrorCode.TASK_TERMINATE_BY_APPROVER_FORBIDDEN);
        }
        if (action != TaskHandleAction.APPROVE) {
            // 审批动作仅支持 APPROVE
            throw BusinessException.of(WorkflowErrorCode.TASK_ACTION_ONLY_APPROVE);
        }

        // 先定位所属实例并获取实例级排他锁，拿锁后重读 task 与 instance 校验最新状态，防止并发会签或并行分支覆盖实例状态
        WfTaskEntity preTask = requirePendingTask(user, taskId, allowOverdueSystemApprove);
        if (allowOverdueSystemApprove && preTask.getActionId() != null) {
            // 受控写动作任务禁止超时自动通过
            throw BusinessException.of(WorkflowErrorCode.TASK_EXPIRED);
        }
        instanceMapper.lockInstanceExclusive(preTask.getInstanceId());
        WfTaskEntity task = requirePendingTask(user, taskId, allowOverdueSystemApprove);
        if (allowOverdueSystemApprove && task.getActionId() != null) {
            // 受控写动作任务禁止超时自动通过
            throw BusinessException.of(WorkflowErrorCode.TASK_EXPIRED);
        }
        WfInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());
        if (instance == null || !WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus())) {
            // 对应流程实例当前不在待审批状态
            throw BusinessException.of(WorkflowErrorCode.TASK_INSTANCE_NOT_WAITING_HUMAN);
        }

        WfDefinitionVersionEntity version = loadVersion(instance.getDefinitionId(), instance.getVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        OffsetDateTime now = OffsetDateTime.now();

        Map<String, Object> currentFormData = readJsonMap(instance.getFormData());
        WorkflowFormService.FormMergeResult mergeResult = workflowFormService.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        version.getFormSchema(),
                        graph,
                        task.getNodeId(),
                        currentFormData,
                        req.formData(),
                        true
                )
        );
        if (!mergeResult.changes().isEmpty()) {
            instance.setFormData(writeJsonSafe(mergeResult.mergedFormData()));
            Map<String, Object> variables = readJsonMap(instance.getVariables());
            Map<String, Object> startVars = new LinkedHashMap<>(mergeResult.mergedFormData());
            startVars.put("starterId", instance.getStarterId());
            startVars.put("starterName", instance.getStarterName());
            startVars.put("title", instance.getTitle());
            variables.put("start", startVars);
            instance.setVariables(writeJsonSafe(variables));
            instanceMapper.updateById(instance);
            recordFormChanges(task.getNodeExecutionId(), user, mergeResult.changes(), now);
        }

        boolean isStartNodeTask = isStartNode(graph, task.getNodeId());
        String comment = req.comment() != null ? req.comment().trim() : "";
        if (isStartNodeTask && comment.isBlank()) {
            comment = "重新提交";
        }
        int updatedTaskRows = taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getId, task.getId())
                        .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.APPROVED.name())
                        .set(WfTaskEntity::getComment, comment)
                        .set(WfTaskEntity::getHandledAt, now)
        );
        if (updatedTaskRows == 0) {
            // 该任务已处理或已失效
            throw BusinessException.of(WorkflowErrorCode.TASK_ALREADY_HANDLED_CONFLICT);
        }
        task.setStatus(WorkflowTaskStatus.APPROVED.name());
        task.setComment(comment);
        task.setHandledAt(now);

        WorkflowGraph.WorkflowNode currentNode = graph.findNode(task.getNodeId());
        if (!isStartNodeTask && currentNode != null) {
            triggerNodeListenerAndPersistVars(instance, currentNode, WorkflowListenerEventType.TASK_APPROVED,
                    new TaskListenerInput(task.getId(), user, comment));
        }

        List<WfTaskEntity> siblingTasks = taskMapper.selectList(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getNodeExecutionId, task.getNodeExecutionId())
                        .orderByAsc(WfTaskEntity::getSequenceOrder)
        );

        ApprovalMode mode = parseApprovalMode(task.getApprovalMode());
        boolean nodeCompleted = false;

        if (mode == ApprovalMode.SEQUENTIAL) {
            WfTaskEntity nextWaitingTurn = findNextSequentialWaitingTurn(siblingTasks);
            if (nextWaitingTurn != null) {
                activateNextTurnTask(nextWaitingTurn, instance);
            } else {
                nodeCompleted = true;
            }
        } else {
            // 非依次审批（ANY / ALL）模式下，仅唤醒明确挂接在当前任务加签链上的直接后继，
            // 严禁另一条并行分支（如或签/会签中的审批人 B）跨链唤醒 A 的前/后加签待办
            WfTaskEntity linkedWaitingTurn = findLinkedWaitingTurnTask(task, siblingTasks);
            if (linkedWaitingTurn != null) {
                activateNextTurnTask(linkedWaitingTurn, instance);
            } else if (mode == ApprovalMode.ANY) {
                cancelRemainingTasks(siblingTasks, task.getId(), now);
                nodeCompleted = true;
            } else if (mode == ApprovalMode.ALL) {
                int passRatio = resolvePassRatio(graph, task.getNodeId());
                List<WfTaskEntity> validTasks = siblingTasks.stream()
                        .filter(t -> !WorkflowTaskStatus.TRANSFERRED.name().equals(t.getStatus())
                                && !WorkflowTaskStatus.CANCELLED.name().equals(t.getStatus()))
                        .toList();
                long approvedCount = validTasks.stream()
                        .filter(t -> WorkflowTaskStatus.APPROVED.name().equals(t.getStatus()))
                        .count();
                int totalCount = Math.max(1, validTasks.size());
                if (approvedCount * 100 >= (long) totalCount * passRatio) {
                    cancelRemainingTasks(siblingTasks, task.getId(), now);
                    nodeCompleted = true;
                }
            }
        }

        if (nodeCompleted) {
            if (task.getActionId() != null) {
                // 绑定受控外部动作的审批节点：审批通过后严禁提前推进下游或完结流程，
                // 必须挂起为 WAITING_ACTION，待外部写入确认生效且本地回写完成后由动作协调器续跑
                if (transitionNodeToWaitingAction(task.getNodeExecutionId(), now)) {
                    markControlledActionApprovedIfBound(task, user, now);
                    // 注意：节点此时刚进入 WAITING_ACTION（等待外部执行与本地回写），尚未真正完成，
                    // 严禁在此提前派发 NODE_COMPLETE，需待 WorkflowEngine.resumeFromControlledAction 成功收敛后再触发
                    workflowEngine.refreshWaitingStateForControlledAction(instance);
                    return instanceMapper.selectById(instance.getId());
                }
                return instanceMapper.selectById(instance.getId());
            }
            // 仅当原子抢占节点执行完结权成功后，才触发节点完成监听器并推进下游，防止并发审批重复推进
            if (finishNodeExecution(task.getNodeExecutionId(), WorkflowNodeExecutionStatus.COMPLETED.name(), now)) {
                if (currentNode != null) {
                    triggerNodeListenerAndPersistVars(instance, currentNode, WorkflowListenerEventType.NODE_COMPLETE,
                            new TaskListenerInput(task.getId(), user, comment, task.getNodeExecutionId()));
                }
                workflowEngine.resumeAfterNode(instance, graph, task.getNodeId());
                WfInstanceEntity refreshed = instanceMapper.selectById(instance.getId());
                if (refreshed != null && WorkflowInstanceStatus.COMPLETED.name().equals(refreshed.getStatus())) {
                    notifyStarterResult(refreshed, true, comment);
                }
                return refreshed;
            }
        }

        return instanceMapper.selectById(instance.getId());
    }

    /**
     * 将待办审批任务转办给指定接收人。
     *
     * @param user   当前操作人上下文
     * @param taskId 审批任务 ID
     * @param req    转办请求
     */
    @Transactional(rollbackFor = Exception.class)
    public void transferTask(UserContext user, UUID taskId, TransferTaskRequest req) {
        if (req == null || req.targetUserId() == null || req.targetUserId().isBlank()) {
            // 请选择转办接收人
            throw BusinessException.of(WorkflowErrorCode.TASK_TRANSFER_TARGET_REQUIRED);
        }
        WfTaskEntity preTask = requirePendingTask(user, taskId);
        instanceMapper.lockInstanceExclusive(preTask.getInstanceId());
        WfTaskEntity task = requirePendingTask(user, taskId);
        ensureNotStartNodeTask(task);
        if (req.targetUserId().trim().equals(task.getAssigneeId())) {
            // 不能转办给当前处理人自己
            throw BusinessException.of(WorkflowErrorCode.TASK_TRANSFER_TO_SELF_FORBIDDEN);
        }

        OffsetDateTime now = OffsetDateTime.now();
        String targetId = req.targetUserId().trim();
        String targetName = resolveVerifiedUserDisplayName(task.getTenantId(), targetId);
        String comment = req.comment() != null ? req.comment().trim() : "";

        String transferComment = "转办给 " + targetName + (comment.isBlank() ? "" : "：" + comment);
        int updatedTaskRows = taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getId, task.getId())
                        .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.TRANSFERRED.name())
                        .set(WfTaskEntity::getComment, transferComment)
                        .set(WfTaskEntity::getHandledAt, now)
        );
        if (updatedTaskRows == 0) {
            // 该任务已处理或已失效
            throw BusinessException.of(WorkflowErrorCode.TASK_ALREADY_HANDLED_CONFLICT);
        }
        task.setStatus(WorkflowTaskStatus.TRANSFERRED.name());
        task.setComment(transferComment);
        task.setHandledAt(now);

        WfTaskEntity newTask = cloneTaskForAssignee(new TaskCloneSpec(
                task, targetId, targetName, task.getSequenceOrder(), WorkflowTaskStatus.PENDING.name(), now));
        taskMapper.insert(newTask);
        migrateAddSignLinkOnTransfer(task.getNodeExecutionId(), task.getId(), newTask.getId());
        notifyAssignee(newTask,
                "您收到一条转办审批任务【" + task.getFlowName() + " - " + task.getNodeName() + "】，转办人：" + user.username());
    }

    /**
     * 对待办审批任务执行前加签或后加签。
     *
     * @param user   当前操作人上下文
     * @param taskId 审批任务 ID
     * @param req    加签请求
     */
    @Transactional(rollbackFor = Exception.class)
    public void addSignTask(UserContext user, UUID taskId, AddSignTaskRequest req) {
        if (req == null || req.userId() == null || req.userId().isBlank()) {
            // 请选择被加签人
            throw BusinessException.of(WorkflowErrorCode.TASK_ADD_SIGN_TARGET_REQUIRED);
        }
        WfTaskEntity preTask = requirePendingTask(user, taskId);
        instanceMapper.lockInstanceExclusive(preTask.getInstanceId());
        WfTaskEntity task = requirePendingTask(user, taskId);
        ensureNotStartNodeTask(task);
        AddSignMode mode = req.mode() != null ? req.mode() : AddSignMode.BEFORE;

        OffsetDateTime now = OffsetDateTime.now();
        String targetId = req.userId().trim();
        String targetName = resolveVerifiedUserDisplayName(task.getTenantId(), targetId);
        String comment = req.comment() != null ? req.comment().trim() : "";

        if (mode == AddSignMode.BEFORE) {
            int baseOrder = task.getSequenceOrder() != null ? task.getSequenceOrder() : 1;
            // 先将同节点中原本排在当前任务之后的 WAITING_TURN 任务序号整体后移 1 位，避免与后移后的当前任务撞号
            shiftWaitingTurnOrders(task.getNodeExecutionId(), baseOrder + 1, task.getId());
            String addSignComment = "前加签给 " + targetName + (comment.isBlank() ? "" : "：" + comment);
            int updatedTaskRows = taskMapper.update(
                    new LambdaUpdateWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getId, task.getId())
                            .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                            .set(WfTaskEntity::getStatus, WorkflowTaskStatus.WAITING_TURN.name())
                            .set(WfTaskEntity::getSequenceOrder, baseOrder + 1)
                            .set(WfTaskEntity::getComment, addSignComment)
            );
            if (updatedTaskRows == 0) {
                // 该任务已处理或已失效
                throw BusinessException.of(WorkflowErrorCode.TASK_ALREADY_HANDLED_CONFLICT);
            }
            task.setStatus(WorkflowTaskStatus.WAITING_TURN.name());
            task.setSequenceOrder(baseOrder + 1);
            task.setComment(addSignComment);

            WfTaskEntity beforeTask = cloneTaskForAssignee(new TaskCloneSpec(
                    task, targetId, targetName, baseOrder, WorkflowTaskStatus.PENDING.name(), now));
            taskMapper.insert(beforeTask);
            recordAddSignLink(task.getNodeExecutionId(), beforeTask.getId(), task.getId());
            notifyAssignee(beforeTask,
                    "您收到一条前加签任务【" + task.getFlowName() + " - " + task.getNodeName() + "】，加签人：" + user.username());
        } else {
            int nextOrder = (task.getSequenceOrder() != null ? task.getSequenceOrder() : 1) + 1;
            // 先将同节点中原本 sequenceOrder >= nextOrder 的 WAITING_TURN 任务序号整体后移 1 位，保证 A -> C -> B 严格有序
            shiftWaitingTurnOrders(task.getNodeExecutionId(), nextOrder, task.getId());
            WfTaskEntity afterTask = cloneTaskForAssignee(new TaskCloneSpec(
                    task, targetId, targetName, nextOrder, WorkflowTaskStatus.WAITING_TURN.name(), now));
            afterTask.setComment("由 " + user.username() + " 后加签" + (comment.isBlank() ? "" : "：" + comment));
            taskMapper.insert(afterTask);
            recordAddSignLink(task.getNodeExecutionId(), task.getId(), afterTask.getId());
        }
    }

    /**
     * 驳回并退回指定审批任务至策略允许的目标节点（支持退回发起人重提）。
     *
     * @param user   当前操作人上下文
     * @param taskId 审批任务 ID
     * @param req    驳回请求
     * @return 更新后的流程实例
     */
    @Transactional(rollbackFor = Exception.class)
    public WfInstanceEntity returnTask(UserContext user, UUID taskId, ReturnTaskRequest req) {
        String comment = (req != null && req.comment() != null) ? req.comment().trim() : "";
        if (comment.isBlank()) {
            // 驳回时请填写驳回意见
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_COMMENT_REQUIRED);
        }
        WfTaskEntity preTask = requirePendingTask(user, taskId);
        instanceMapper.lockInstanceExclusive(preTask.getInstanceId());
        WfTaskEntity task = requirePendingTask(user, taskId);
        ensureNotStartNodeTask(task);
        WfInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());
        if (instance == null || !WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus())) {
            // 对应流程实例当前不在待审批状态
            throw BusinessException.of(WorkflowErrorCode.TASK_INSTANCE_NOT_WAITING_HUMAN);
        }
        // 严格遵守全局锁序 wf_instance -> wf_controlled_action：若同实例已有在途或已生效外部动作，禁止驳回退回
        if (hasActiveControlledActionLocked(instance.getId())) {
            // 当前流程存在执行中或已确认生效的外部受控动作，禁止驳回退回，请先完成核对或人工对账
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_BLOCKED_BY_ACTIVE_ACTION);
        }

        WfDefinitionVersionEntity version = loadVersion(instance.getDefinitionId(), instance.getVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        String requestedTargetId = (req != null && req.targetNodeId() != null) ? req.targetNodeId().trim() : "";
        WorkflowGraph.WorkflowNode targetNode = resolveRejectTargetNode(instance, graph, task, requestedTargetId);

        OffsetDateTime now = OffsetDateTime.now();
        String targetLabel = (targetNode.label() != null && !targetNode.label().isBlank())
                ? targetNode.label()
                : targetNode.id();
        String rejectComment = "驳回至[" + targetLabel + "]：" + comment;
        int updatedTaskRows = taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getId, task.getId())
                        .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.REJECTED.name())
                        .set(WfTaskEntity::getComment, rejectComment)
                        .set(WfTaskEntity::getHandledAt, now)
        );
        if (updatedTaskRows == 0) {
            // 该任务已处理或已失效
            throw BusinessException.of(WorkflowErrorCode.TASK_ALREADY_HANDLED_CONFLICT);
        }
        task.setStatus(WorkflowTaskStatus.REJECTED.name());
        task.setComment(rejectComment);
        task.setHandledAt(now);

        WorkflowGraph.WorkflowNode currentNode = graph.findNode(task.getNodeId());
        if (currentNode != null) {
            triggerNodeListenerAndPersistVars(instance, currentNode, WorkflowListenerEventType.TASK_REJECTED,
                    new TaskListenerInput(task.getId(), user, comment));
        }

        // 作废当前实例所有未完成待办
        taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, instance.getId())
                        .in(WfTaskEntity::getStatus, List.of(
                                WorkflowTaskStatus.PENDING.name(),
                                WorkflowTaskStatus.WAITING_TURN.name()))
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                        .set(WfTaskEntity::getHandledAt, now)
        );
        finishNodeExecution(task.getNodeExecutionId(), WorkflowNodeExecutionStatus.RETURNED.name(), now);
        markControlledActionStatusIfBound(task.getActionId(), ControlledActionStatus.REJECTED, now);
        // 关闭同实例下其它尚未完结的并行审批或汇聚网关执行记录，避免跨轮次残留 WAITING / WAITING_JOIN / WAITING_ACTION
        cancelOtherActiveExecutions(instance.getId(), task.getNodeExecutionId(), now);
        // 联动取消同实例其他分支尚未进入外部执行期的受控动作（含已 APPROVED 但尚未认领的动作）
        cancelOtherUnexecutedControlledActions(instance.getId(), task.getActionId(),
                "流程已被驳回退回，取消同实例其他分支尚未执行的受控外部动作", now);
        clearJoinVariables(instance, graph, now);

        if (WorkflowNodeType.START.name().equalsIgnoreCase(targetNode.type())) {
            createStarterResubmitTask(instance, targetNode, user, comment);
        } else {
            workflowEngine.jumpToNode(instance, graph, targetNode.id());
        }
        return instanceMapper.selectById(instance.getId());
    }

    /**
     * 系统超时自动驳回并失效指定待办任务（由 {@code WorkflowTaskTimeoutJob} 调用，不依赖 {@code handleTask(REJECT)}）。
     *
     * @param taskId 超时待办 ID
     * @param reason 超时失效说明
     * @return 若成功收敛返回 {@code true}；若任务已被处理或尚未到期返回 {@code false}
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean expireAndRejectTask(UUID taskId, String reason) {
        WfTaskEntity preTask = taskMapper.selectById(taskId);
        if (preTask == null || !WorkflowTaskStatus.PENDING.name().equals(preTask.getStatus())) {
            return false;
        }
        instanceMapper.lockInstanceExclusive(preTask.getInstanceId());
        WfTaskEntity task = taskMapper.selectById(taskId);
        OffsetDateTime now = OffsetDateTime.now();
        if (task == null || !WorkflowTaskStatus.PENDING.name().equals(task.getStatus())) {
            return false;
        }
        if (task.getDueAt() == null || now.isBefore(task.getDueAt())) {
            return false;
        }
        // 前置实例与节点状态守卫：若实例已不在 WAITING_HUMAN（例如已 FAILED/COMPLETED/CANCELLED），严禁超时覆写为 REJECTED
        WfInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());
        WfNodeExecutionEntity nodeExec = task.getNodeExecutionId() != null
                ? nodeExecutionMapper.selectById(task.getNodeExecutionId())
                : null;
        boolean instanceWaitingHuman = instance != null
                && WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus());
        boolean nodeWaiting = nodeExec == null || WorkflowNodeExecutionStatus.WAITING.name().equals(nodeExec.getStatus());
        if (!instanceWaitingHuman || !nodeWaiting) {
            taskMapper.update(
                    new LambdaUpdateWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getId, task.getId())
                            .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                            .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                            .set(WfTaskEntity::getHandledAt, now)
            );
            return false;
        }
        // 若同实例仍有在途、结果未知或尚未完成本地回写的受控动作，暂跳过超时自动驳回，避免打断未收口的外部写入；
        // 已 CONFIRMED/RECONCILED_CONFIRMED 且 writebackStatus=DONE 的历史动作已完成落账，且超时自动驳回直接终结实例不会重跑上游，应放行收敛。
        if (hasInFlightOrPendingWritebackActionLocked(task.getInstanceId())) {
            log.warn("跳过超时自动驳回任务 {}（instanceId={}）：同实例存在在途或待本地回写的受控外部动作",
                    task.getId(), task.getInstanceId());
            return false;
        }
        String safeReason = (reason != null && !reason.isBlank()) ? reason.trim() : "审批超时，系统自动驳回";
        int updated = taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getId, task.getId())
                        .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.EXPIRED.name())
                        .set(WfTaskEntity::getComment, safeReason)
                        .set(WfTaskEntity::getHandledAt, now)
        );
        if (updated == 0) {
            return false;
        }
        taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, task.getInstanceId())
                        .in(WfTaskEntity::getStatus, List.of(
                                WorkflowTaskStatus.PENDING.name(),
                                WorkflowTaskStatus.WAITING_TURN.name()))
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                        .set(WfTaskEntity::getHandledAt, now)
        );
        nodeExecutionMapper.update(
                new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, task.getInstanceId())
                        .in(WfNodeExecutionEntity::getStatus, List.of(
                                WorkflowNodeExecutionStatus.RUNNING.name(),
                                WorkflowNodeExecutionStatus.WAITING.name(),
                                WorkflowNodeExecutionStatus.WAITING_JOIN.name(),
                                WorkflowNodeExecutionStatus.WAITING_ACTION.name()))
                        .set(WfNodeExecutionEntity::getStatus, WorkflowTaskStatus.EXPIRED.name())
                        .set(WfNodeExecutionEntity::getFinishedAt, now)
        );
        markControlledActionStatusIfBound(task.getActionId(), ControlledActionStatus.EXPIRED, now);
        cancelOtherUnexecutedControlledActions(task.getInstanceId(), task.getActionId(),
                "流程审批超时自动驳回，取消同实例其他尚未执行的受控外部动作", now);

        instanceMapper.update(
                new LambdaUpdateWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getId, task.getInstanceId())
                        .eq(WfInstanceEntity::getStatus, WorkflowInstanceStatus.WAITING_HUMAN.name())
                        .set(WfInstanceEntity::getStatus, WorkflowInstanceStatus.REJECTED.name())
                        .set(WfInstanceEntity::getCurrentNodeIds, "[]", JSONB_TYPE_HANDLER_MAPPING)
                        .set(WfInstanceEntity::getErrorMessage, safeReason)
                        .set(WfInstanceEntity::getFinishedAt, now)
                        .set(WfInstanceEntity::getUpdatedAt, now)
        );
        return true;
    }

    /**
     * 将同节点下所有 {@code sequenceOrder >= fromOrder} 的 {@code WAITING_TURN} 任务序号整体后移 1 位，
     * 确保前加签与后加签后依次审批顺序严格单调唯一。
     *
     * @param nodeExecutionId 节点执行记录 ID
     * @param fromOrder       起始需要后移的序号下界（含）
     * @param excludeTaskId   无需后移的排除任务 ID
     */
    private void shiftWaitingTurnOrders(UUID nodeExecutionId, int fromOrder, UUID excludeTaskId) {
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
     * 在已持有 {@code wf_instance} 排他锁的前提下，按固定锁序加锁检查同实例是否存在在途或已确认生效的外部受控动作
     * （供驳回退回重提使用，防止退回后重跑已生效动作）。
     *
     * @param instanceId 流程实例 ID
     * @return 存在在途或已确认生效的外部受控动作返回 true，否则返回 false
     */
    private boolean hasActiveControlledActionLocked(UUID instanceId) {
        if (controlledActionMapper == null || instanceId == null) {
            return false;
        }
        List<WfControlledActionEntity> lockedActions =
                controlledActionMapper.lockAllByInstanceIdForUpdate(instanceId);
        if (lockedActions == null || lockedActions.isEmpty()) {
            return false;
        }
        for (WfControlledActionEntity act : lockedActions) {
            String st = act != null ? act.getStatus() : null;
            if (ControlledActionStatus.EXECUTING.name().equals(st)
                    || ControlledActionStatus.ACCEPTED.name().equals(st)
                    || ControlledActionStatus.CONFIRMED.name().equals(st)
                    || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(st)
                    || ControlledActionStatus.RESULT_UNKNOWN.name().equals(st)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在已持有 {@code wf_instance} 排他锁的前提下，按固定锁序加锁检查同实例是否存在仍在途、结果未知
     * 或本地回写尚未完成的受控外部动作（供超时自动驳回使用）。
     * <p>
     * 已经 {@code CONFIRMED / RECONCILED_CONFIRMED} 且 {@code writebackStatus == DONE} 的历史动作已完成落账，
     * 不会因为后续审批节点超时终结为 {@code REJECTED} 而被重复执行或破坏一致性，因此不予阻塞。
     *
     * @param instanceId 流程实例 ID
     * @return 存在在途、结果未知或待本地回写的受控动作返回 true，否则返回 false
     */
    private boolean hasInFlightOrPendingWritebackActionLocked(UUID instanceId) {
        if (controlledActionMapper == null || instanceId == null) {
            return false;
        }
        List<WfControlledActionEntity> lockedActions =
                controlledActionMapper.lockAllByInstanceIdForUpdate(instanceId);
        if (lockedActions == null || lockedActions.isEmpty()) {
            return false;
        }
        for (WfControlledActionEntity act : lockedActions) {
            if (act == null) {
                continue;
            }
            String st = act.getStatus();
            if (ControlledActionStatus.EXECUTING.name().equals(st)
                    || ControlledActionStatus.ACCEPTED.name().equals(st)
                    || ControlledActionStatus.RESULT_UNKNOWN.name().equals(st)) {
                return true;
            }
            if ((ControlledActionStatus.CONFIRMED.name().equals(st)
                    || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(st))
                    && !ControlledActionWritebackStatus.DONE.name().equalsIgnoreCase(act.getWritebackStatus())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 取消同实例下尚未进入外部执行期的其他受控外部动作（含 {@code PENDING_APPROVAL} 与已 {@code APPROVED} 未认领动作）。
     *
     * @param instanceId      流程实例 ID
     * @param excludeActionId 无需取消的排除受控动作 ID（可为 null）
     * @param reason          取消原因说明
     * @param now             取消时间
     */
    private void cancelOtherUnexecutedControlledActions(
            UUID instanceId,
            UUID excludeActionId,
            String reason,
            OffsetDateTime now
    ) {
        if (controlledActionMapper == null || instanceId == null) {
            return;
        }
        LambdaUpdateWrapper<WfControlledActionEntity> wrapper = new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getInstanceId, instanceId)
                .in(WfControlledActionEntity::getStatus, List.of(
                        ControlledActionStatus.PENDING_APPROVAL.name(),
                        ControlledActionStatus.APPROVED.name()))
                .set(WfControlledActionEntity::getStatus, ControlledActionStatus.CANCELLED.name())
                .set(WfControlledActionEntity::getExternalMessage, reason)
                .set(WfControlledActionEntity::getUpdatedAt, now);
        if (excludeActionId != null) {
            wrapper.ne(WfControlledActionEntity::getId, excludeActionId);
        }
        controlledActionMapper.update(wrapper);
    }

    /**
     * 若审批任务绑定了待审批受控外部动作，则将其状态原子推进为 APPROVED 并记录审批人与审批时间。
     *
     * @param task 审批任务实体
     * @param user 当前审批人上下文
     * @param now  审批通过时间
     */
    private void markControlledActionApprovedIfBound(WfTaskEntity task, UserContext user, OffsetDateTime now) {
        if (controlledActionMapper == null || task.getActionId() == null) {
            return;
        }
        controlledActionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getId, task.getActionId())
                .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.PENDING_APPROVAL.name())
                .set(WfControlledActionEntity::getStatus, ControlledActionStatus.APPROVED.name())
                .set(WfControlledActionEntity::getApproverId, user != null ? user.userId() : null)
                .set(WfControlledActionEntity::getApprovedAt, now)
                .set(WfControlledActionEntity::getUpdatedAt, now));
    }

    /**
     * 若绑定了待审批受控外部动作，则将其状态原子更新为指定目标状态（如 REJECTED 或 EXPIRED）。
     *
     * @param actionId     受控动作 ID
     * @param targetStatus 目标状态
     * @param now          更新时间
     */
    private void markControlledActionStatusIfBound(UUID actionId, ControlledActionStatus targetStatus, OffsetDateTime now) {
        if (controlledActionMapper == null || actionId == null) {
            return;
        }
        controlledActionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getId, actionId)
                .eq(WfControlledActionEntity::getStatus, ControlledActionStatus.PENDING_APPROVAL.name())
                .set(WfControlledActionEntity::getStatus, targetStatus.name())
                .set(WfControlledActionEntity::getUpdatedAt, now));
    }

    /**
     * 查询并校验指定任务处于可人工办理的 PENDING 状态（不允许办理已硬截止的逾期任务）。
     *
     * @param user   当前操作人上下文
     * @param taskId 审批任务 ID
     * @return 校验通过的待办任务实体
     */
    private WfTaskEntity requirePendingTask(UserContext user, UUID taskId) {
        return requirePendingTask(user, taskId, false);
    }

    /**
     * 查询并校验指定任务处于 PENDING 状态、未超硬截止期限且操作人为指定审批人或管理员。
     *
     * @param user         当前操作人上下文
     * @param taskId       审批任务 ID
     * @param allowOverdue 是否允许逾期待办通过校验（仅系统自动通过场景为 {@code true}）
     * @return 校验通过的待办任务实体
     */
    private WfTaskEntity requirePendingTask(UserContext user, UUID taskId, boolean allowOverdue) {
        WfTaskEntity task = taskMapper.selectOne(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfTaskEntity::getId, taskId)
        );
        if (task == null) {
            // 审批任务不存在
            throw BusinessException.of(WorkflowErrorCode.TASK_NOT_FOUND);
        }
        if (!WorkflowTaskStatus.PENDING.name().equals(task.getStatus())) {
            // 该任务已处理或已失效
            throw BusinessException.of(WorkflowErrorCode.TASK_ALREADY_HANDLED);
        }
        if (!allowOverdue && task.getDueAt() != null && OffsetDateTime.now().isAfter(task.getDueAt())
                && isHardExpireTask(task)) {
            // 该审批任务已超时失效，禁止继续办理
            throw BusinessException.of(WorkflowErrorCode.TASK_EXPIRED);
        }
        if (!user.userId().equals(task.getAssigneeId()) && !isAdmin(user)) {
            // 您不是该任务的指定审批人
            throw BusinessException.of(WorkflowErrorCode.TASK_NOT_ASSIGNED_APPROVER);
        }
        return task;
    }

    /**
     * 判断当前逾期待办是否属于硬截止失效策略：
     * 受控写动作任务一律硬截止；普通审批节点仅在配置 AUTO_REJECT / AUTO_APPROVE 时硬截止，
     * 配置为 REMIND（仅催办）时允许审批人在逾期后继续人工办理。
     *
     * @param task 审批任务实体
     * @return 属于硬截止失效策略返回 true，否则返回 false
     */
    private boolean isHardExpireTask(WfTaskEntity task) {
        if (task.getActionId() != null) {
            return true;
        }
        WfInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());
        if (instance == null || instance.getDefinitionId() == null || instance.getVersion() == null) {
            return false;
        }
        WfDefinitionVersionEntity version = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, instance.getDefinitionId())
                        .eq(WfDefinitionVersionEntity::getVersion, instance.getVersion())
        );
        if (version == null || version.getGraphJson() == null) {
            return false;
        }
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        WorkflowGraph.WorkflowNode node = graph != null ? graph.findNode(task.getNodeId()) : null;
        if (node == null) {
            return false;
        }
        TaskTimeoutAction timeoutAction = TaskTimeoutAction.parseOrDefault(node.safeConfig().get("timeoutAction"));
        return timeoutAction == TaskTimeoutAction.AUTO_REJECT || timeoutAction == TaskTimeoutAction.AUTO_APPROVE;
    }

    private record TaskCloneSpec(
            WfTaskEntity origin,
            String assigneeId,
            String assigneeName,
            int sequenceOrder,
            String status,
            OffsetDateTime now
    ) {}

    /**
     * 基于原任务快照克隆生成转办或加签后的新任务实体。
     *
     * @param spec 任务克隆规格（含新经办人、序号与初始状态）
     * @return 新建的审批任务实体
     */
    private WfTaskEntity cloneTaskForAssignee(TaskCloneSpec spec) {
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
     * 将下一顺位 WAITING_TURN 任务激活为 PENDING 并向对应审批人发送待办通知。
     *
     * @param nextTurn 待激活任务实体
     * @param instance 所属流程实例
     */
    private void activateNextTurnTask(WfTaskEntity nextTurn, WfInstanceEntity instance) {
        nextTurn.setStatus(WorkflowTaskStatus.PENDING.name());
        taskMapper.updateById(nextTurn);
        notifyAssignee(nextTurn, "轮到您审批流程【" + instance.getFlowName() + " - " + nextTurn.getNodeName() + "】");
    }

    /**
     * 按依次审批（SEQUENTIAL）顺序查找下一位待唤醒任务。
     *
     * @param siblingTasks 同节点执行记录下的全部审批任务列表
     * @return 下一位待唤醒的 WAITING_TURN 任务，不存在时返回 null
     */
    private WfTaskEntity findNextSequentialWaitingTurn(List<WfTaskEntity> siblingTasks) {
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
    private WfTaskEntity findLinkedWaitingTurnTask(WfTaskEntity currentTask, List<WfTaskEntity> siblingTasks) {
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
    private void recordAddSignLink(UUID nodeExecutionId, UUID predecessorId, UUID successorId) {
        if (nodeExecutionId == null || predecessorId == null || successorId == null) {
            return;
        }
        WfNodeExecutionEntity execution = nodeExecutionMapper.selectById(nodeExecutionId);
        if (execution == null) {
            return;
        }
        Map<String, Object> outputMap = readJsonMap(execution.getOutputData());
        Map<String, String> links = extractAddSignLinks(outputMap);
        String predKey = predecessorId.toString();
        String succKey = successorId.toString();
        String existingNext = links.get(predKey);
        if (existingNext != null && !existingNext.isBlank() && !existingNext.equals(succKey)) {
            links.put(succKey, existingNext);
        }
        links.put(predKey, succKey);
        outputMap.put(ADD_SIGN_LINKS_KEY, links);
        String serialized = writeJsonSafe(outputMap);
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
    private void migrateAddSignLinkOnTransfer(UUID nodeExecutionId, UUID oldTaskId, UUID newTaskId) {
        if (nodeExecutionId == null || oldTaskId == null || newTaskId == null) {
            return;
        }
        WfNodeExecutionEntity execution = nodeExecutionMapper.selectById(nodeExecutionId);
        if (execution == null) {
            return;
        }
        Map<String, Object> outputMap = readJsonMap(execution.getOutputData());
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
        String serialized = writeJsonSafe(outputMap);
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
        return extractAddSignLinks(readJsonMap(execution.getOutputData()));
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
    private int resolvePassRatio(WorkflowGraph graph, String nodeId) {
        WorkflowGraph.WorkflowNode node = graph != null ? graph.findNode(nodeId) : null;
        if (node == null || node.config() == null) {
            return 100;
        }
        Object raw = node.config().get("passRatio");
        if (raw == null) {
            return 100;
        }
        try {
            int val = Integer.parseInt(String.valueOf(raw).trim());
            return Math.max(1, Math.min(val, 100));
        } catch (NumberFormatException ex) {
            return 100;
        }
    }

    /**
     * 向任务指定审批人发送站内待办通知，发送失败仅记录告警不阻断主流程。
     *
     * @param task    审批任务实体
     * @param content 通知正文
     */
    private void notifyAssignee(WfTaskEntity task, String content) {
        try {
            NoticeSendCommand command = new NoticeSendCommand(
                    task.getTenantId(),
                    task.getOrgId(),
                    "wf-task-op-" + task.getId(),
                    NoticeCategory.APPROVAL,
                    NoticeLevel.INFO,
                    NoticeChannel.INBOX,
                    "待审批：" + task.getInstanceTitle(),
                    content,
                    List.of(task.getAssigneeId()),
                    "WORKFLOW_TASK",
                    task.getInstanceId().toString(),
                    "/workflow/tasks",
                    "system",
                    "工作流引擎",
                    Map.of("taskId", task.getId().toString(), "instanceId", task.getInstanceId().toString())
            );
            noticeSender.send(command);
        } catch (Exception ex) {
            log.warn("发送工作流审批任务通知失败，assigneeId={}，原因：{}", task.getAssigneeId(), ex.getMessage());
        }
    }

    /**
     * 取消同一节点执行下除当前已完成任务外的其余未办待办（PENDING / WAITING_TURN）。
     *
     * @param siblings  同节点所有任务列表
     * @param excludeId 需保留的当前任务 ID
     * @param now       取消时间
     */
    private void cancelRemainingTasks(List<WfTaskEntity> siblings, UUID excludeId, OffsetDateTime now) {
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
    private boolean transitionNodeToWaitingAction(UUID nodeExecutionId, OffsetDateTime now) {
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
    private boolean finishNodeExecution(UUID nodeExecutionId, String status, OffsetDateTime now) {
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
    private void cancelOtherActiveExecutions(UUID instanceId, UUID excludeExecutionId, OffsetDateTime now) {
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
     * 清理流程实例变量中各并行汇聚（JOIN）节点的到达计数状态，避免驳回重跑时跨轮次误判已汇聚。
     *
     * @param instance 流程实例实体
     * @param graph    流程定义图模型
     * @param now      当前时间
     */
    private void clearJoinVariables(WfInstanceEntity instance, WorkflowGraph graph, OffsetDateTime now) {
        if (instance == null || graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
            return;
        }
        Map<String, Object> variables = readJsonMap(instance.getVariables());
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
            instance.setVariables(writeJsonSafe(variables));
            instanceMapper.updateById(instance);
        }
    }

    /**
     * 向流程发起人发送审批结果站内通知，发送失败仅记录告警不阻断流程完结。
     *
     * @param instance 流程实例实体
     * @param approved 是否审批通过
     * @param comment  审批意见
     */
    private void notifyStarterResult(WfInstanceEntity instance, boolean approved, String comment) {
        try {
            String title = (approved ? "审批已通过：" : "审批已驳回：") + instance.getTitle();
            String content = approved
                    ? "您发起的流程【" + instance.getFlowName() + "】已全部审批通过并归档。"
                    : "您发起的流程【" + instance.getFlowName() + "】已被驳回。" + (comment.isBlank() ? "" : "意见：" + comment);
            NoticeSendCommand command = new NoticeSendCommand(
                    instance.getTenantId(),
                    instance.getOrgId(),
                    "wf-result-" + instance.getId(),
                    NoticeCategory.APPROVAL,
                    approved ? NoticeLevel.INFO : NoticeLevel.WARNING,
                    NoticeChannel.INBOX,
                    title,
                    content,
                    List.of(instance.getStarterId()),
                    "WORKFLOW_INSTANCE",
                    instance.getId().toString(),
                    "/workflow/tasks",
                    "system",
                    "工作流引擎",
                    Map.of("instanceId", instance.getId().toString(), "status", instance.getStatus())
            );
            noticeSender.send(command);
        } catch (Exception ex) {
            log.warn("发送流程结果通知给发起人失败，instanceId={}，原因：{}", instance.getId(), ex.getMessage());
        }
    }

    /**
     * 按流程定义 ID 与版本号加载发布版本快照，不存在时抛出业务异常。
     *
     * @param definitionId 流程定义 ID
     * @param version      版本号
     * @return 流程定义版本快照实体
     */
    private WfDefinitionVersionEntity loadVersion(UUID definitionId, Integer version) {
        WfDefinitionVersionEntity entity = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, definitionId)
                        .eq(WfDefinitionVersionEntity::getVersion, version)
        );
        if (entity == null) {
            // 流程发布版本快照不存在
            throw BusinessException.of(WorkflowErrorCode.VERSION_SNAPSHOT_NOT_FOUND);
        }
        return entity;
    }

    /**
     * 解析审批模式枚举，为空或非法时默认返回 ANY（或签）。
     *
     * @param raw 原始审批模式字符串
     * @return 审批模式枚举
     */
    private ApprovalMode parseApprovalMode(String raw) {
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
     * 强制通过用户中心核实目标接收人存在且有效，严禁轻信前端传入的显示名称或对不存在的用户静默回退派单。
     *
     * @param tenantId 租户 ID
     * @param userId   目标接收人用户 ID
     * @return 经用户中心核实后的展示名称
     */
    private String resolveVerifiedUserDisplayName(String tenantId, String userId) {
        Map<String, String> map = participantResolver.resolveUserDisplayNames(tenantId, List.of(userId));
        String resolved = map != null ? map.get(userId) : null;
        if (resolved == null || resolved.isBlank()) {
            // 指定的接收人不存在或不可用，无法派发审批任务
            throw BusinessException.of(WorkflowErrorCode.TASK_TARGET_USER_NOT_FOUND);
        }
        return resolved.trim();
    }

    /**
     * 解析用户展示名（优先使用有效的已提供名称，缺失或与 userId 相同时查询参与者解析器兜底）。
     *
     * @param tenantId     租户 ID
     * @param userId       用户 ID
     * @param providedName 已知展示名
     * @return 用户展示名
     */
    private String resolveDisplayNameOrFallback(String tenantId, String userId, String providedName) {
        if (providedName != null && !providedName.isBlank() && !providedName.trim().equals(userId)) {
            return providedName.trim();
        }
        Map<String, String> map = participantResolver.resolveUserDisplayNames(tenantId, List.of(userId));
        String resolved = map.get(userId);
        return (resolved != null && !resolved.isBlank()) ? resolved : userId;
    }

    /**
     * 将审批过程中产生的表单字段变更记录追加写入节点执行记录的 {@code outputData.formChanges}。
     *
     * @param nodeExecutionId 节点执行记录 ID
     * @param user            当前审批人上下文
     * @param changes         表单字段变更明细列表
     * @param now             变更时间
     */
    private void recordFormChanges(
            UUID nodeExecutionId,
            UserContext user,
            List<FormFieldChange> changes,
            OffsetDateTime now
    ) {
        WfNodeExecutionEntity exec = nodeExecutionMapper.selectById(nodeExecutionId);
        if (exec == null) {
            return;
        }
        Map<String, Object> output = readJsonMap(exec.getOutputData());
        List<Object> history = new ArrayList<>();
        Object existing = output.get("formChanges");
        if (existing instanceof List<?> list) {
            history.addAll(list);
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("operatorId", user.userId());
        entry.put("operatorName", user.username() != null && !user.username().isBlank() ? user.username() : user.userId());
        entry.put("handledAt", now.toString());
        entry.put("changes", changes);
        history.add(entry);
        output.put("formChanges", history);
        exec.setOutputData(writeJsonSafe(output));
        nodeExecutionMapper.updateById(exec);
    }

    /**
     * 在流程驳回至开始节点时暂停于 START 节点，为发起人创建重新提交待办并发送通知。
     *
     * @param instance  流程实例实体
     * @param startNode 开始节点定义
     * @param operator  执行驳回的审批人上下文
     * @param comment   驳回原因
     */
    private void createStarterResubmitTask(
            WfInstanceEntity instance,
            WorkflowGraph.WorkflowNode startNode,
            UserContext operator,
            String comment
    ) {
        WfNodeExecutionEntity startExec = workflowEngine.pauseAtStartNode(instance, startNode);
        OffsetDateTime now = OffsetDateTime.now();
        String starterName = resolveDisplayNameOrFallback(
                instance.getTenantId(), instance.getStarterId(), instance.getStarterName());
        String nodeLabel = (startNode.label() != null && !startNode.label().isBlank())
                ? startNode.label()
                : "开始节点";

        WfTaskEntity starterTask = new WfTaskEntity();
        starterTask.setId(UuidV7Util.nextId());
        starterTask.setTenantId(instance.getTenantId());
        starterTask.setOrgId(instance.getOrgId());
        starterTask.setInstanceId(instance.getId());
        starterTask.setNodeExecutionId(startExec.getId());
        starterTask.setNodeId(startNode.id());
        starterTask.setNodeName(nodeLabel);
        starterTask.setFlowName(instance.getFlowName());
        starterTask.setInstanceTitle(instance.getTitle());
        starterTask.setAssigneeId(instance.getStarterId());
        starterTask.setAssigneeName(starterName);
        starterTask.setApprovalMode(ApprovalMode.ANY.name());
        starterTask.setSequenceOrder(1);
        starterTask.setStatus(WorkflowTaskStatus.PENDING.name());
        taskMapper.insert(starterTask);

        String operatorName = (operator.username() != null && !operator.username().isBlank())
                ? operator.username()
                : operator.userId();
        notifyAssignee(starterTask,
                "您发起的流程【" + instance.getTitle() + "】已被 " + operatorName
                        + " 驳回，请修改申请表单后重新提交。驳回原因：" + comment);
    }

    /**
     * 按当前审批节点定义的驳回策略（PREVIOUS / START / SPECIFIC / USER_SELECT）解析并强校验目标节点。
     *
     * @param instance          流程实例实体
     * @param graph             流程 DAG 图
     * @param task              当前待驳回的审批任务
     * @param requestedTargetId 审批人请求指定的目标节点 ID（可为空）
     * @return 校验通过的驳回目标节点定义
     */
    private WorkflowGraph.WorkflowNode resolveRejectTargetNode(
            WfInstanceEntity instance,
            WorkflowGraph graph,
            WfTaskEntity task,
            String requestedTargetId
    ) {
        WorkflowGraph.WorkflowNode currentNode = graph.findNode(task.getNodeId());
        Map<String, Object> config = (currentNode != null && currentNode.config() != null)
                ? currentNode.config()
                : Map.of();
        RejectStrategy strategy = RejectStrategy.parseOrDefault(config.get("rejectStrategy"));

        if (strategy == RejectStrategy.START) {
            WorkflowGraph.WorkflowNode startNode = graph.findStartNode();
            if (startNode == null) {
                // 流程定义中未找到起始节点
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_START_NODE_MISSING);
            }
            return startNode;
        }

        if (strategy == RejectStrategy.PREVIOUS) {
            return resolvePreviousRejectNode(instance, graph, task);
        }

        if (strategy == RejectStrategy.SPECIFIC) {
            Object rawTarget = config.get("rejectTargetNodeId");
            String specificId = rawTarget != null ? String.valueOf(rawTarget).trim() : "";
            if (specificId.isBlank()) {
                // 当前节点配置了驳回到指定节点，但未指定目标节点
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_FIXED_TARGET_UNCONFIGURED);
            }
            if (specificId.equals(task.getNodeId())) {
                // 驳回目标节点不能是当前审批节点自身
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_TARGET_IS_SELF);
            }
            Set<String> ancestors = graph.findAncestorNodeIds(task.getNodeId());
            if (!ancestors.contains(specificId)) {
                // 配置的指定驳回节点必须是当前节点的上游节点
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_FIXED_TARGET_NOT_UPSTREAM);
            }
            WorkflowGraph.WorkflowNode specificNode = graph.findNode(specificId);
            if (specificNode == null) {
                // 配置的指定驳回节点在当前流程版本中不存在
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_FIXED_TARGET_NOT_FOUND);
            }
            return specificNode;
        }

        if (requestedTargetId == null || requestedTargetId.isBlank()) {
            // 请选择驳回退回的目标节点
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_TARGET_REQUIRED);
        }
        if (requestedTargetId.equals(task.getNodeId())) {
            // 驳回目标节点不能是当前审批节点自身
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_TARGET_IS_SELF);
        }
        Set<String> ancestors = graph.findAncestorNodeIds(task.getNodeId());
        if (!ancestors.contains(requestedTargetId)) {
            // 驳回目标只能是当前节点的上游节点
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_TARGET_NOT_UPSTREAM);
        }
        WorkflowGraph.WorkflowNode targetNode = graph.findNode(requestedTargetId);
        if (targetNode == null) {
            // 目标节点在当前流程版本中不存在
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_TARGET_NOT_FOUND);
        }
        Set<String> allowedIds = extractStringIdSet(config.get("rejectSelectableNodeIds"));
        if (!allowedIds.isEmpty() && !allowedIds.contains(requestedTargetId)) {
            // 当前审批节点不允许驳回至该目标节点
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_TARGET_NOT_ALLOWED);
        }
        return targetNode;
    }

    /**
     * 按实际执行轨迹查找当前审批节点之前的最近一个人工或开始节点（找不到时回退到 START 节点）。
     *
     * @param instance 流程实例实体
     * @param graph    流程定义图模型
     * @param task     当前审批任务实体
     * @return 上一级可退回的目标节点
     */
    private WorkflowGraph.WorkflowNode resolvePreviousRejectNode(
            WfInstanceEntity instance,
            WorkflowGraph graph,
            WfTaskEntity task
    ) {
        List<WfNodeExecutionEntity> executions = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instance.getId())
                        .orderByAsc(WfNodeExecutionEntity::getStartedAt)
        );
        String prevNodeId = null;
        for (WfNodeExecutionEntity exec : executions) {
            if (task.getNodeExecutionId() != null && task.getNodeExecutionId().equals(exec.getId())) {
                break;
            }
            if (task.getNodeId().equals(exec.getNodeId())) {
                continue;
            }
            if (WorkflowNodeType.START.name().equalsIgnoreCase(exec.getNodeType())
                    || WorkflowNodeType.APPROVAL.name().equalsIgnoreCase(exec.getNodeType())) {
                prevNodeId = exec.getNodeId();
            }
        }
        if (prevNodeId != null) {
            WorkflowGraph.WorkflowNode prevNode = graph.findNode(prevNodeId);
            if (prevNode != null) {
                return prevNode;
            }
        }
        WorkflowGraph.WorkflowNode startNode = graph.findStartNode();
        if (startNode == null) {
            // 未找到可驳回的上一级节点
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_PREVIOUS_NOT_FOUND);
        }
        return startNode;
    }

    /**
     * 将可迭代配置项安全转换为去重且去除首尾空白的字符串集合。
     *
     * @param raw 原始配置对象
     * @return 字符串 ID 集合
     */
    private Set<String> extractStringIdSet(Object raw) {
        Set<String> result = new LinkedHashSet<>();
        if (raw instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    result.add(String.valueOf(item).trim());
                }
            }
        }
        return result;
    }

    /**
     * 校验当前任务不属于退回给发起人的 START 重提任务（重提任务禁止转办、加签或再次驳回）。
     *
     * @param task 审批任务实体
     */
    private void ensureNotStartNodeTask(WfTaskEntity task) {
        WfNodeExecutionEntity exec = nodeExecutionMapper.selectById(task.getNodeExecutionId());
        if (exec != null && WorkflowNodeType.START.name().equalsIgnoreCase(exec.getNodeType())) {
            // 当前为退回给发起人的重新提交任务，不支持转办、加签或再次驳回
            throw BusinessException.of(WorkflowErrorCode.TASK_RESUBMIT_UNSUPPORTED_OPERATION);
        }
    }

    private record TaskListenerInput(UUID taskId, UserContext user, String comment, UUID executionScopeId) {
        /**
         * 便捷构造方法，默认以 {@code taskId} 作为监听器执行作用域标识。
         *
         * @param taskId  审批任务 ID
         * @param user    操作人上下文
         * @param comment 审批意见
         */
        private TaskListenerInput(UUID taskId, UserContext user, String comment) {
            this(taskId, user, comment, taskId);
        }
    }

    /**
     * 派发节点/任务监听器事件，并在存在变量回写时持久化更新流程实例变量。
     *
     * @param instance  流程实例实体
     * @param node      当前流程节点
     * @param eventType 监听器事件类型
     * @param input     监听器触发入参
     */
    private void triggerNodeListenerAndPersistVars(
            WfInstanceEntity instance,
            WorkflowGraph.WorkflowNode node,
            WorkflowListenerEventType eventType,
            TaskListenerInput input
    ) {
        Map<String, Object> variables = readJsonMap(instance.getVariables());
        UserContext user = input.user();
        String operatorName = (user.username() != null && !user.username().isBlank())
                ? user.username() : user.userId();
        String scopeKey = input.executionScopeId() != null ? input.executionScopeId().toString() : null;
        Map<String, Object> writeBack = listenerDispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        instance, node, eventType, input.taskId(), user.userId(), operatorName, input.comment(),
                        variables, scopeKey));
        if (!writeBack.isEmpty()) {
            variables.putAll(writeBack);
            instance.setVariables(writeJsonSafe(variables));
            instanceMapper.updateById(instance);
        }
    }

    /**
     * 将 JSON 字符串安全解析为有序键值映射，解析失败时记录告警并返回空映射。
     *
     * @param json JSON 字符串
     * @return 有序键值映射
     */
    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("解析工作流 JSON 映射失败，原因：{}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 将对象安全序列化为 JSON 字符串。
     *
     * @param value 待序列化对象
     * @return JSON 字符串
     */
    private String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }

    /**
     * 判断指定节点是否为流程开始（START）节点。
     *
     * @param graph  流程定义图模型
     * @param nodeId 节点 ID
     * @return 为开始节点返回 {@code true}
     */
    private boolean isStartNode(WorkflowGraph graph, String nodeId) {
        if (graph == null || nodeId == null || nodeId.isBlank()) {
            return false;
        }
        WorkflowGraph.WorkflowNode node = graph.findNode(nodeId);
        return node != null && WorkflowNodeType.START.name().equalsIgnoreCase(node.type());
    }

    /**
     * 判断当前用户是否拥有系统内置管理员角色。
     *
     * @param user 当前登录用户上下文
     * @return 拥有管理员角色返回 {@code true}
     */
    private boolean isAdmin(UserContext user) {
        return user != null && user.roles() != null
                && user.roles().stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase);
    }

    /**
     * 规范化租户标识，为空时回退至默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
    }
}
