package com.cudx.cloud.workflow.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.workflow.enums.AddSignMode;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.listener.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.TaskTimeoutAction;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowTaskQueryMode;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流人工审批任务协作者：负责待办/已办分页、办理审批（会签/或签/依次审批）、转办、加签与驳回退回。
 */
@Slf4j
@Component
public class WorkflowTaskActionSupport {

    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfTaskMapper taskMapper;
    private final WorkflowEngine workflowEngine;
    private final WorkflowFormService workflowFormService;
    private final WorkflowTaskControlledActionHelper controlledActionHelper;
    private final WorkflowTaskRejectAndAuditHelper rejectAndAuditHelper;
    private final WorkflowTaskSequenceAndLinkHelper sequenceAndLinkHelper;
    private WfControlledActionMapper controlledActionMapper;

    /**
     * 注入受控外部动作 Mapper（可选，兼容轻量单元测试）。
     *
     * @param controlledActionMapper 受控外部动作数据访问组件
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setControlledActionMapper(WfControlledActionMapper controlledActionMapper) {
        this.controlledActionMapper = controlledActionMapper;
    }

    /**
     * 构造方法，注入任务与实例数据访问组件、工作流引擎、表单服务、监听器与通知发送器。
     *
     * @param versionMapper       流程定义版本数据访问组件
     * @param instanceMapper      流程实例数据访问组件
     * @param nodeExecutionMapper 节点执行记录数据访问组件
     * @param taskMapper          审批任务数据访问组件
     * @param workflowEngine      工作流执行引擎
     * @param workflowFormService 工作流表单合并与校验服务
     * @param participantResolver 参与者显示名解析器
     * @param listenerDispatcher  监听器事件派发器
     * @param noticeSender        站内通知发送器
     * @param objectMapper        JSON 序列化器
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
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.taskMapper = taskMapper;
        this.workflowEngine = workflowEngine;
        this.workflowFormService = workflowFormService;
        this.controlledActionHelper = new WorkflowTaskControlledActionHelper(() -> this.controlledActionMapper);
        this.rejectAndAuditHelper = new WorkflowTaskRejectAndAuditHelper(
                versionMapper,
                instanceMapper,
                nodeExecutionMapper,
                taskMapper,
                workflowEngine,
                participantResolver,
                listenerDispatcher,
                noticeSender,
                objectMapper
        );
        this.sequenceAndLinkHelper = new WorkflowTaskSequenceAndLinkHelper(
                instanceMapper,
                nodeExecutionMapper,
                taskMapper,
                this.rejectAndAuditHelper
        );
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
                .eq(WfTaskEntity::getTenantId, rejectAndAuditHelper.normalizeTenant(user.tenantId()))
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

        WfDefinitionVersionEntity version =
                rejectAndAuditHelper.loadVersion(instance.getDefinitionId(), instance.getVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        OffsetDateTime now = OffsetDateTime.now();

        WorkflowGraph.WorkflowNode currentNode = graph.findNode(task.getNodeId());
        if (allowOverdueSystemApprove && (currentNode == null
                || !WorkflowNodeType.APPROVAL.name().equalsIgnoreCase(currentNode.type())
                || TaskTimeoutAction.parseOrDefault(currentNode.safeConfig().get("timeoutAction"))
                != TaskTimeoutAction.AUTO_APPROVE)) {
            // 该任务已处理或已失效
            throw BusinessException.of(WorkflowErrorCode.TASK_ALREADY_HANDLED_CONFLICT);
        }
        Map<String, Object> currentFormData = rejectAndAuditHelper.readJsonMap(instance.getFormData());
        WorkflowFormService.FormMergeResult mergeResult = workflowFormService.mergeAndValidateForApproval(
                new WorkflowFormService.ApprovalFormMergeCommand(
                        version.getFormSchema(),
                        graph,
                        task.getNodeId(),
                        currentFormData,
                        req.formData(),
                        true,
                        req.baseFormData()
                )
        );
        if (!mergeResult.changes().isEmpty()) {
            String formDataJson = rejectAndAuditHelper.writeJsonSafe(mergeResult.mergedFormData());
            Map<String, Object> variables = rejectAndAuditHelper.readJsonMap(instance.getVariables());
            Map<String, Object> startVars = new LinkedHashMap<>(mergeResult.mergedFormData());
            startVars.put("starterId", instance.getStarterId());
            startVars.put("starterName", instance.getStarterName());
            startVars.put("title", instance.getTitle());
            variables.put("start", startVars);
            // 同步独立纯表单命名空间，避免审批修改后存量同名字段被实例元数据覆盖
            variables.put("form", new LinkedHashMap<>(mergeResult.mergedFormData()));
            String variablesJson = rejectAndAuditHelper.writeJsonSafe(variables);
            instance.setFormData(formDataJson);
            instance.setVariables(variablesJson);
            instance.setUpdatedAt(now);
            // 定向局部更新表单与变量列并附带预期状态保护，严禁全实体 updateById 回写防止并发覆盖无关字段
            instanceMapper.update(
                    new LambdaUpdateWrapper<WfInstanceEntity>()
                            .eq(WfInstanceEntity::getId, instance.getId())
                            .eq(WfInstanceEntity::getStatus, WorkflowInstanceStatus.WAITING_HUMAN.name())
                            .set(WfInstanceEntity::getFormData, formDataJson,
                                    WorkflowTaskSequenceAndLinkHelper.JSONB_TYPE_HANDLER_MAPPING)
                            .set(WfInstanceEntity::getVariables, variablesJson,
                                    WorkflowTaskSequenceAndLinkHelper.JSONB_TYPE_HANDLER_MAPPING)
                            .set(WfInstanceEntity::getUpdatedAt, now)
            );
            rejectAndAuditHelper.recordFormChanges(task.getNodeExecutionId(), user, mergeResult.changes(), now);
        }

        boolean isStartNodeTask = rejectAndAuditHelper.isStartNode(graph, task.getNodeId());
        String comment = req.comment() != null ? req.comment().trim() : "";
        if (isStartNodeTask && comment.isBlank()) {
            comment = "重新提交";
        }
        int updatedTaskRows = taskMapper.update(
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getId, task.getId())
                        .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                        // 转人工不需要修改实例行，因此更新待办时仍要核对原截止时间。
                        .eq(allowOverdueSystemApprove, WfTaskEntity::getDueAt, task.getDueAt())
                        .isNull(allowOverdueSystemApprove, WfTaskEntity::getActionId)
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

        if (!isStartNodeTask && currentNode != null) {
            rejectAndAuditHelper.triggerNodeListenerAndPersistVars(
                    instance, currentNode, WorkflowListenerEventType.TASK_APPROVED,
                    new WorkflowTaskRejectAndAuditHelper.TaskListenerInput(task.getId(), user, comment));
        }

        boolean nodeCompleted = sequenceAndLinkHelper.advanceApprovalAndCheckCompleted(instance, graph, task, now);

        if (nodeCompleted) {
            if (task.getActionId() != null) {
                // 绑定受控外部动作的审批节点：审批通过后严禁提前推进下游或完结流程，
                // 必须挂起为 WAITING_ACTION，待外部写入确认生效且本地回写完成后由动作协调器续跑
                if (sequenceAndLinkHelper.transitionNodeToWaitingAction(task.getNodeExecutionId(), now)) {
                    controlledActionHelper.markControlledActionApprovedIfBound(task, user, now);
                    // 注意：节点此时刚进入 WAITING_ACTION（等待外部执行与本地回写），尚未真正完成，
                    // 严禁在此提前派发 NODE_COMPLETE，需待 WorkflowEngine.resumeFromControlledAction 成功收敛后再触发
                    workflowEngine.refreshWaitingStateForControlledAction(instance);
                    return instanceMapper.selectById(instance.getId());
                }
                return instanceMapper.selectById(instance.getId());
            }
            // 仅当原子抢占节点执行完结权成功后，才触发节点完成监听器并推进下游，防止并发审批重复推进
            if (sequenceAndLinkHelper.finishNodeExecution(
                    task.getNodeExecutionId(), WorkflowNodeExecutionStatus.COMPLETED.name(), now)) {
                if (currentNode != null) {
                    rejectAndAuditHelper.triggerNodeListenerAndPersistVars(
                            instance, currentNode, WorkflowListenerEventType.NODE_COMPLETE,
                            new WorkflowTaskRejectAndAuditHelper.TaskListenerInput(
                                    task.getId(), user, comment, task.getNodeExecutionId()));
                }
                workflowEngine.resumeAfterNode(instance, graph, task.getNodeId());
                WfInstanceEntity refreshed = instanceMapper.selectById(instance.getId());
                if (refreshed != null && WorkflowInstanceStatus.COMPLETED.name().equals(refreshed.getStatus())) {
                    rejectAndAuditHelper.notifyStarterResult(refreshed, true, comment);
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
        rejectAndAuditHelper.ensureNotStartNodeTask(task);
        if (req.targetUserId().trim().equals(task.getAssigneeId())) {
            // 不能转办给当前处理人自己
            throw BusinessException.of(WorkflowErrorCode.TASK_TRANSFER_TO_SELF_FORBIDDEN);
        }

        OffsetDateTime now = OffsetDateTime.now();
        String targetId = req.targetUserId().trim();
        String targetName = rejectAndAuditHelper.resolveVerifiedUserDisplayName(task.getTenantId(), targetId);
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

        WfTaskEntity newTask = sequenceAndLinkHelper.cloneTaskForAssignee(
                new WorkflowTaskSequenceAndLinkHelper.TaskCloneSpec(
                        task, targetId, targetName, task.getSequenceOrder(), WorkflowTaskStatus.PENDING.name(), now));
        taskMapper.insert(newTask);
        sequenceAndLinkHelper.migrateAddSignLinkOnTransfer(task.getNodeExecutionId(), task.getId(), newTask.getId());
        rejectAndAuditHelper.notifyAssignee(newTask,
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
        rejectAndAuditHelper.ensureNotStartNodeTask(task);
        AddSignMode mode = req.mode() != null ? req.mode() : AddSignMode.BEFORE;

        OffsetDateTime now = OffsetDateTime.now();
        String targetId = req.userId().trim();
        String targetName = rejectAndAuditHelper.resolveVerifiedUserDisplayName(task.getTenantId(), targetId);
        String comment = req.comment() != null ? req.comment().trim() : "";

        if (mode == AddSignMode.BEFORE) {
            int baseOrder = task.getSequenceOrder() != null ? task.getSequenceOrder() : 1;
            // 先将同节点中原本排在当前任务之后的 WAITING_TURN 任务序号整体后移 1 位，避免与后移后的当前任务撞号
            sequenceAndLinkHelper.shiftWaitingTurnOrders(task.getNodeExecutionId(), baseOrder + 1, task.getId());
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

            WfTaskEntity beforeTask = sequenceAndLinkHelper.cloneTaskForAssignee(
                    new WorkflowTaskSequenceAndLinkHelper.TaskCloneSpec(
                            task, targetId, targetName, baseOrder, WorkflowTaskStatus.PENDING.name(), now));
            taskMapper.insert(beforeTask);
            sequenceAndLinkHelper.recordAddSignLink(task.getNodeExecutionId(), beforeTask.getId(), task.getId());
            rejectAndAuditHelper.notifyAssignee(beforeTask,
                    "您收到一条前加签任务【" + task.getFlowName() + " - " + task.getNodeName() + "】，加签人：" + user.username());
        } else {
            int nextOrder = (task.getSequenceOrder() != null ? task.getSequenceOrder() : 1) + 1;
            // 先将同节点中原本 sequenceOrder >= nextOrder 的 WAITING_TURN 任务序号整体后移 1 位，保证 A -> C -> B 严格有序
            sequenceAndLinkHelper.shiftWaitingTurnOrders(task.getNodeExecutionId(), nextOrder, task.getId());
            WfTaskEntity afterTask = sequenceAndLinkHelper.cloneTaskForAssignee(
                    new WorkflowTaskSequenceAndLinkHelper.TaskCloneSpec(
                            task, targetId, targetName, nextOrder, WorkflowTaskStatus.WAITING_TURN.name(), now));
            afterTask.setComment("由 " + user.username() + " 后加签" + (comment.isBlank() ? "" : "：" + comment));
            taskMapper.insert(afterTask);
            sequenceAndLinkHelper.recordAddSignLink(task.getNodeExecutionId(), task.getId(), afterTask.getId());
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
        rejectAndAuditHelper.ensureNotStartNodeTask(task);
        WfInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());
        if (instance == null || !WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus())) {
            // 对应流程实例当前不在待审批状态
            throw BusinessException.of(WorkflowErrorCode.TASK_INSTANCE_NOT_WAITING_HUMAN);
        }
        // 严格遵守全局锁序 wf_instance -> wf_controlled_action：若同实例已有在途或已生效外部动作，禁止驳回退回
        if (controlledActionHelper.hasActiveControlledActionLocked(instance.getId())) {
            // 当前流程存在执行中或已确认生效的外部受控动作，禁止驳回退回，请先完成核对或人工对账
            throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_BLOCKED_BY_ACTIVE_ACTION);
        }

        WfDefinitionVersionEntity version =
                rejectAndAuditHelper.loadVersion(instance.getDefinitionId(), instance.getVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        String requestedTargetId = (req != null && req.targetNodeId() != null) ? req.targetNodeId().trim() : "";
        WorkflowGraph.WorkflowNode targetNode =
                rejectAndAuditHelper.resolveRejectTargetNode(instance, graph, task, requestedTargetId);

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
            rejectAndAuditHelper.triggerNodeListenerAndPersistVars(
                    instance, currentNode, WorkflowListenerEventType.TASK_REJECTED,
                    new WorkflowTaskRejectAndAuditHelper.TaskListenerInput(task.getId(), user, comment));
        }

        // 作废当前实例所有未完成待办
        sequenceAndLinkHelper.cancelAllPendingTasksByInstance(instance.getId(), now);
        sequenceAndLinkHelper.finishNodeExecution(
                task.getNodeExecutionId(), WorkflowNodeExecutionStatus.RETURNED.name(), now);
        controlledActionHelper.markControlledActionStatusIfBound(
                task.getActionId(), ControlledActionStatus.REJECTED, now);
        // 关闭同实例下其它尚未完结的并行审批或汇聚网关执行记录，避免跨轮次残留 WAITING / WAITING_JOIN / WAITING_ACTION
        sequenceAndLinkHelper.cancelOtherActiveExecutions(instance.getId(), task.getNodeExecutionId(), now);
        // 联动取消同实例其他分支尚未进入外部执行期的受控动作（含已 APPROVED 但尚未认领的动作）
        controlledActionHelper.cancelOtherUnexecutedControlledActions(instance.getId(), task.getActionId(),
                "流程已被驳回退回，取消同实例其他分支尚未执行的受控外部动作", now);
        sequenceAndLinkHelper.clearJoinVariables(instance, graph, now);

        if (WorkflowNodeType.START.name().equalsIgnoreCase(targetNode.type())) {
            rejectAndAuditHelper.createStarterResubmitTask(instance, targetNode, user, comment);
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
        if (controlledActionHelper.hasInFlightOrPendingWritebackActionLocked(task.getInstanceId())) {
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
        sequenceAndLinkHelper.cancelAllPendingTasksByInstance(task.getInstanceId(), now);
        sequenceAndLinkHelper.expireAllActiveExecutions(task.getInstanceId(), now);
        controlledActionHelper.markControlledActionStatusIfBound(
                task.getActionId(), ControlledActionStatus.EXPIRED, now);
        controlledActionHelper.cancelOtherUnexecutedControlledActions(task.getInstanceId(), task.getActionId(),
                "流程审批超时自动驳回，取消同实例其他尚未执行的受控外部动作", now);

        instanceMapper.update(
                new LambdaUpdateWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getId, task.getInstanceId())
                        .eq(WfInstanceEntity::getStatus, WorkflowInstanceStatus.WAITING_HUMAN.name())
                        .set(WfInstanceEntity::getStatus, WorkflowInstanceStatus.REJECTED.name())
                        .set(WfInstanceEntity::getCurrentNodeIds, "[]",
                                WorkflowTaskSequenceAndLinkHelper.JSONB_TYPE_HANDLER_MAPPING)
                        .set(WfInstanceEntity::getErrorMessage, safeReason)
                        .set(WfInstanceEntity::getFinishedAt, now)
                        .set(WfInstanceEntity::getUpdatedAt, now)
        );
        return true;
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
                        .eq(WfTaskEntity::getTenantId, rejectAndAuditHelper.normalizeTenant(user.tenantId()))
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
        // 扫描后可能已转人工或延期，锁前和锁后都要重新核实截止时间。
        if (allowOverdue && (task.getDueAt() == null || OffsetDateTime.now().isBefore(task.getDueAt()))) {
            // 该任务已处理或已失效
            throw BusinessException.of(WorkflowErrorCode.TASK_ALREADY_HANDLED_CONFLICT);
        }
        if (!allowOverdue && task.getDueAt() != null && !OffsetDateTime.now().isBefore(task.getDueAt())
                && rejectAndAuditHelper.isHardExpireTask(task)) {
            // 该审批任务已超时失效，禁止继续办理
            throw BusinessException.of(WorkflowErrorCode.TASK_EXPIRED);
        }
        if (!user.userId().equals(task.getAssigneeId()) && !rejectAndAuditHelper.isAdmin(user)) {
            // 您不是该任务的指定审批人
            throw BusinessException.of(WorkflowErrorCode.TASK_NOT_ASSIGNED_APPROVER);
        }
        return task;
    }
}
