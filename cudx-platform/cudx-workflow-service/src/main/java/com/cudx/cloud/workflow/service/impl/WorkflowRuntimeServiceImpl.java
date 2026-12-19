package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.api.workflow.enums.AddSignMode;
import com.cudx.cloud.api.workflow.enums.ApprovalMode;
import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.api.workflow.enums.RejectStrategy;
import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.form.FormFieldChange;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfCcRecordMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.service.WorkflowRuntimeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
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
 * 流程运行实例与人工审批任务服务实现。
 */
@Slf4j
@Service
public class WorkflowRuntimeServiceImpl implements WorkflowRuntimeService {

    private final WfDefinitionMapper definitionMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfTaskMapper taskMapper;
    private final WfCcRecordMapper ccRecordMapper;
    private final WorkflowEngine workflowEngine;
    private final WorkflowFormService workflowFormService;
    private final WorkflowParticipantResolver participantResolver;
    private final WorkflowListenerDispatcher listenerDispatcher;
    private final NoticeSender noticeSender;
    private final ObjectMapper objectMapper;

    public WorkflowRuntimeServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WfCcRecordMapper ccRecordMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            WorkflowParticipantResolver participantResolver,
            WorkflowListenerDispatcher listenerDispatcher,
            NoticeSender noticeSender,
            ObjectMapper objectMapper
    ) {
        this.definitionMapper = definitionMapper;
        this.versionMapper = versionMapper;
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.taskMapper = taskMapper;
        this.ccRecordMapper = ccRecordMapper;
        this.workflowEngine = workflowEngine;
        this.workflowFormService = workflowFormService;
        this.participantResolver = participantResolver;
        this.listenerDispatcher = listenerDispatcher;
        this.noticeSender = noticeSender;
        this.objectMapper = objectMapper;
    }

    @Override
    public WorkflowStartMetaVO getStartMeta(String tenantId, UUID definitionId) {
        WfDefinitionEntity def = definitionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getTenantId, normalizeTenant(tenantId))
                        .eq(WfDefinitionEntity::getId, definitionId)
                        .eq(WfDefinitionEntity::getDeleted, false)
        );
        if (def == null) {
            throw new BusinessException(404, "流程定义不存在");
        }
        if (!"PUBLISHED".equals(def.getStatus()) || def.getCurrentVersion() == null || def.getCurrentVersion() <= 0) {
            throw new BusinessException(400, "该流程尚未发布或已停用，无法发起");
        }
        WfDefinitionVersionEntity version = loadVersion(def.getId(), def.getCurrentVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        Map<String, String> startPerms = workflowFormService.resolveStartPermissionNames(version.getFormSchema(), graph);
        return new WorkflowStartMetaVO(
                def.getId(),
                def.getFlowCode(),
                def.getFlowName(),
                version.getVersion(),
                version.getFormSchema(),
                startPerms
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("发起工作流实例")
    public WfInstanceEntity startInstance(UserContext user, StartInstanceRequest req) {
        if (req == null || req.definitionId() == null) {
            throw new BusinessException(400, "流程定义 ID 不能为空");
        }
        String tenantId = normalizeTenant(user.tenantId());
        WfDefinitionEntity def = definitionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionEntity>()
                        .eq(WfDefinitionEntity::getTenantId, tenantId)
                        .eq(WfDefinitionEntity::getId, req.definitionId())
                        .eq(WfDefinitionEntity::getDeleted, false)
        );
        if (def == null) {
            throw new BusinessException(404, "流程定义不存在");
        }
        if (!"PUBLISHED".equals(def.getStatus()) || def.getCurrentVersion() == null || def.getCurrentVersion() <= 0) {
            throw new BusinessException(400, "该流程尚未发布或已停用，无法发起");
        }

        WfDefinitionVersionEntity version = loadVersion(def.getId(), def.getCurrentVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        Map<String, Object> formMap = workflowFormService.filterAndValidateForStart(
                version.getFormSchema(), graph, req.formData());
        Map<String, Object> rootVariables = new LinkedHashMap<>();
        rootVariables.put("start", formMap);

        String starterName = (user.username() != null && !user.username().isBlank()) ? user.username() : user.userId();
        String title = (req.title() != null && !req.title().isBlank())
                ? req.title().trim()
                : starterName + " 发起的「" + def.getFlowName() + "」";

        OffsetDateTime now = OffsetDateTime.now();
        WfInstanceEntity instance = new WfInstanceEntity();
        instance.setId(UuidV7Util.nextId());
        instance.setTenantId(tenantId);
        instance.setOrgId(user.activeOrgUuid());
        instance.setDefinitionId(def.getId());
        instance.setVersion(version.getVersion());
        instance.setFlowCode(def.getFlowCode());
        instance.setFlowName(def.getFlowName());
        instance.setTitle(title);
        instance.setBizKey(req.bizKey() != null ? req.bizKey().trim() : "");
        instance.setStarterId(user.userId());
        instance.setStarterName(starterName);
        instance.setStatus(WorkflowInstanceStatus.RUNNING.name());
        instance.setCurrentNodeIds("[]");
        instance.setFormData(writeJsonSafe(formMap));
        instance.setVariables(writeJsonSafe(rootVariables));
        instance.setStartedAt(now);
        instance.setUpdatedAt(now);
        instanceMapper.insert(instance);

        workflowEngine.start(instance, graph);
        return instanceMapper.selectById(instance.getId());
    }

    @Override
    public PageResult<WfInstanceEntity> pageInstances(String tenantId, WorkflowPageQuery query) {
        LambdaQueryWrapper<WfInstanceEntity> wrapper = new LambdaQueryWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getTenantId, normalizeTenant(tenantId))
                .orderByDesc(WfInstanceEntity::getStartedAt);
        applyInstanceFilter(wrapper, query);
        Page<WfInstanceEntity> page = instanceMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    @Override
    public PageResult<WfInstanceEntity> pageMyStarted(UserContext user, WorkflowPageQuery query) {
        LambdaQueryWrapper<WfInstanceEntity> wrapper = new LambdaQueryWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                .eq(WfInstanceEntity::getStarterId, user.userId())
                .orderByDesc(WfInstanceEntity::getStartedAt);
        applyInstanceFilter(wrapper, query);
        Page<WfInstanceEntity> page = instanceMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    @Override
    public WorkflowInstanceDetailVO getInstanceDetail(UserContext user, UUID instanceId, UUID taskId) {
        WfInstanceEntity instance = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfInstanceEntity::getId, instanceId)
        );
        if (instance == null) {
            throw new BusinessException(404, "流程实例不存在");
        }
        WfDefinitionVersionEntity version = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, instance.getDefinitionId())
                        .eq(WfDefinitionVersionEntity::getVersion, instance.getVersion())
        );
        List<WfNodeExecutionEntity> executions = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .orderByAsc(WfNodeExecutionEntity::getStartedAt)
        );
        List<WfTaskEntity> tasks = taskMapper.selectList(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, instanceId)
                        .orderByAsc(WfTaskEntity::getCreatedAt)
                        .orderByAsc(WfTaskEntity::getSequenceOrder)
        );
        String graphJson = version != null ? version.getGraphJson() : "{\"nodes\":[],\"edges\":[]}";
        String formSchema = version != null ? version.getFormSchema() : "[]";
        WorkflowGraph graph = workflowEngine.parseGraph(graphJson);

        Map<String, String> fieldPermissions = resolveDetailFieldPermissions(
                user, instance, taskId, new DetailPermissionContext(formSchema, graph, executions, tasks));

        Map<String, Object> rawFormData = readJsonMap(instance.getFormData());
        Map<String, Object> maskedFormData = workflowFormService.maskHiddenFields(rawFormData, fieldPermissions);
        instance.setFormData(writeJsonSafe(maskedFormData));
        maskHiddenExecutionFormChanges(executions, fieldPermissions);
        enrichTaskAssigneeNames(instance.getTenantId(), tasks);

        return new WorkflowInstanceDetailVO(
                instance,
                graphJson,
                formSchema,
                fieldPermissions,
                executions,
                tasks
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("终止工作流实例")
    public void terminateInstance(UserContext user, UUID instanceId, String reason) {
        WfInstanceEntity instance = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfInstanceEntity::getId, instanceId)
        );
        if (instance == null) {
            throw new BusinessException(404, "流程实例不存在");
        }
        boolean isStarter = user.userId() != null && user.userId().equals(instance.getStarterId());
        if (!isStarter && !isAdmin(user)) {
            throw new BusinessException(403, "仅发起人或管理员可终止该流程实例");
        }
        if (!WorkflowInstanceStatus.RUNNING.name().equals(instance.getStatus())
                && !WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus())) {
            throw new BusinessException(400, "当前流程实例已结束，无需终止");
        }

        OffsetDateTime now = OffsetDateTime.now();
        taskMapper.update(
                null,
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, instanceId)
                        .in(WfTaskEntity::getStatus, List.of(
                                WorkflowTaskStatus.PENDING.name(),
                                WorkflowTaskStatus.WAITING_TURN.name()))
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                        .set(WfTaskEntity::getHandledAt, now)
        );

        instance.setStatus(WorkflowInstanceStatus.CANCELLED.name());
        instance.setCurrentNodeIds("[]");
        instance.setErrorMessage(reason != null && !reason.isBlank() ? reason.trim() : "已由 " + user.username() + " 终止");
        instance.setFinishedAt(now);
        instance.setUpdatedAt(now);
        instanceMapper.updateById(instance);
    }

    @Override
    public PageResult<WfTaskEntity> pageMyTasks(UserContext user, String mode, WorkflowPageQuery query) {
        boolean isDone = "DONE".equalsIgnoreCase(mode);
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

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("办理工作流审批任务")
    public WfInstanceEntity handleTask(UserContext user, UUID taskId, HandleTaskRequest req) {
        if (req == null || req.action() == null) {
            throw new BusinessException(400, "审批动作不能为空");
        }
        TaskHandleAction action = req.action();
        if (action == TaskHandleAction.REJECT) {
            throw new BusinessException(400, "审批人无权中止流程，请使用驳回（退回至指定节点）操作");
        }
        if (action != TaskHandleAction.APPROVE) {
            throw new BusinessException(400, "审批动作仅支持 APPROVE");
        }

        WfTaskEntity task = taskMapper.selectOne(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfTaskEntity::getId, taskId)
        );
        if (task == null) {
            throw new BusinessException(404, "审批任务不存在");
        }
        if (!WorkflowTaskStatus.PENDING.name().equals(task.getStatus())) {
            throw new BusinessException(400, "该任务已处理或已失效");
        }
        if (!user.userId().equals(task.getAssigneeId()) && !isAdmin(user)) {
            throw new BusinessException(403, "您不是该任务的指定审批人");
        }

        WfInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());
        if (instance == null || !WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus())) {
            throw new BusinessException(400, "对应流程实例当前不在待审批状态");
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
                        action == TaskHandleAction.APPROVE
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
            instance.setUpdatedAt(now);
            instanceMapper.updateById(instance);
            recordFormChanges(task.getNodeExecutionId(), user, mergeResult.changes(), now);
        }

        boolean isStartNodeTask = isStartNode(graph, task.getNodeId());
        String comment = req.comment() != null ? req.comment().trim() : "";
        if (isStartNodeTask && comment.isBlank()) {
            comment = "重新提交";
        }
        task.setStatus(WorkflowTaskStatus.APPROVED.name());
        task.setComment(comment);
        task.setHandledAt(now);
        taskMapper.updateById(task);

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
        // 优先检查是否存在由“前加签 / 后加签”产生的待唤醒任务
        WfTaskEntity nextWaitingTurn = siblingTasks.stream()
                .filter(t -> WorkflowTaskStatus.WAITING_TURN.name().equals(t.getStatus()))
                .min(Comparator.comparingInt(WfTaskEntity::getSequenceOrder))
                .orElse(null);

        if (mode == ApprovalMode.SEQUENTIAL) {
            if (nextWaitingTurn != null) {
                activateNextTurnTask(nextWaitingTurn, instance);
            } else {
                nodeCompleted = true;
            }
        } else if (nextWaitingTurn != null) {
            // 非依次审批但存在加签产生的后续任务，唤醒之
            activateNextTurnTask(nextWaitingTurn, instance);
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

        if (nodeCompleted) {
            if (currentNode != null) {
                triggerNodeListenerAndPersistVars(instance, currentNode, WorkflowListenerEventType.NODE_COMPLETE,
                        new TaskListenerInput(task.getId(), user, comment));
            }
            finishNodeExecution(task.getNodeExecutionId(), "COMPLETED", now);
            workflowEngine.resumeAfterNode(instance, graph, task.getNodeId());
            WfInstanceEntity refreshed = instanceMapper.selectById(instance.getId());
            if (refreshed != null && WorkflowInstanceStatus.COMPLETED.name().equals(refreshed.getStatus())) {
                notifyStarterResult(refreshed, true, comment);
            }
            return refreshed;
        }

        return instanceMapper.selectById(instance.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("转办工作流审批任务")
    public void transferTask(UserContext user, UUID taskId, TransferTaskRequest req) {
        if (req == null || req.targetUserId() == null || req.targetUserId().isBlank()) {
            throw new BusinessException(400, "请选择转办接收人");
        }
        WfTaskEntity task = requirePendingTask(user, taskId);
        ensureNotStartNodeTask(task);
        if (req.targetUserId().trim().equals(task.getAssigneeId())) {
            throw new BusinessException(400, "不能转办给当前处理人自己");
        }

        OffsetDateTime now = OffsetDateTime.now();
        String targetId = req.targetUserId().trim();
        String targetName = resolveDisplayNameOrFallback(
                task.getTenantId(), targetId, req.targetUserName());
        String comment = req.comment() != null ? req.comment().trim() : "";

        task.setStatus(WorkflowTaskStatus.TRANSFERRED.name());
        task.setComment("转办给 " + targetName + (comment.isBlank() ? "" : "：" + comment));
        task.setHandledAt(now);
        taskMapper.updateById(task);

        WfTaskEntity newTask = cloneTaskForAssignee(new TaskCloneSpec(
                task, targetId, targetName, task.getSequenceOrder(), WorkflowTaskStatus.PENDING.name(), now));
        taskMapper.insert(newTask);
        notifyAssignee(newTask, "您收到一条转办审批任务【" + task.getFlowName() + " - " + task.getNodeName() + "】，转办人：" + user.username());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("加签工作流审批任务")
    public void addSignTask(UserContext user, UUID taskId, AddSignTaskRequest req) {
        if (req == null || req.userId() == null || req.userId().isBlank()) {
            throw new BusinessException(400, "请选择被加签人");
        }
        WfTaskEntity task = requirePendingTask(user, taskId);
        ensureNotStartNodeTask(task);
        AddSignMode mode = req.mode() != null ? req.mode() : AddSignMode.BEFORE;

        OffsetDateTime now = OffsetDateTime.now();
        String targetId = req.userId().trim();
        String targetName = resolveDisplayNameOrFallback(
                task.getTenantId(), targetId, req.userName());
        String comment = req.comment() != null ? req.comment().trim() : "";

        if (mode == AddSignMode.BEFORE) {
            // 前加签：原任务挂起等待，新加签任务优先待办
            int baseOrder = task.getSequenceOrder() != null ? task.getSequenceOrder() : 1;
            task.setStatus(WorkflowTaskStatus.WAITING_TURN.name());
            task.setSequenceOrder(baseOrder + 1);
            task.setComment("前加签给 " + targetName + (comment.isBlank() ? "" : "：" + comment));
            taskMapper.updateById(task);

            WfTaskEntity beforeTask = cloneTaskForAssignee(new TaskCloneSpec(
                    task, targetId, targetName, baseOrder, WorkflowTaskStatus.PENDING.name(), now));
            taskMapper.insert(beforeTask);
            notifyAssignee(beforeTask, "您收到一条前加签任务【" + task.getFlowName() + " - " + task.getNodeName() + "】，加签人：" + user.username());
        } else {
            // 后加签：原任务保持待办，插入排在后面的等待任务
            int nextOrder = (task.getSequenceOrder() != null ? task.getSequenceOrder() : 1) + 1;
            WfTaskEntity afterTask = cloneTaskForAssignee(new TaskCloneSpec(
                    task, targetId, targetName, nextOrder, WorkflowTaskStatus.WAITING_TURN.name(), now));
            afterTask.setComment("由 " + user.username() + " 后加签" + (comment.isBlank() ? "" : "：" + comment));
            taskMapper.insert(afterTask);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("驳回并退回工作流审批任务")
    public WfInstanceEntity returnTask(UserContext user, UUID taskId, ReturnTaskRequest req) {
        String comment = (req != null && req.comment() != null) ? req.comment().trim() : "";
        if (comment.isBlank()) {
            throw new BusinessException(400, "驳回时请填写驳回意见");
        }
        WfTaskEntity task = requirePendingTask(user, taskId);
        ensureNotStartNodeTask(task);
        WfInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());
        if (instance == null || !WorkflowInstanceStatus.WAITING_HUMAN.name().equals(instance.getStatus())) {
            throw new BusinessException(400, "对应流程实例当前不在待审批状态");
        }

        WfDefinitionVersionEntity version = loadVersion(instance.getDefinitionId(), instance.getVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        String requestedTargetId = (req != null && req.targetNodeId() != null) ? req.targetNodeId().trim() : "";
        WorkflowGraph.WorkflowNode targetNode = resolveRejectTargetNode(instance, graph, task, requestedTargetId);

        OffsetDateTime now = OffsetDateTime.now();
        String targetLabel = (targetNode.label() != null && !targetNode.label().isBlank())
                ? targetNode.label()
                : targetNode.id();
        task.setStatus(WorkflowTaskStatus.REJECTED.name());
        task.setComment("驳回至[" + targetLabel + "]：" + comment);
        task.setHandledAt(now);
        taskMapper.updateById(task);

        WorkflowGraph.WorkflowNode currentNode = graph.findNode(task.getNodeId());
        if (currentNode != null) {
            triggerNodeListenerAndPersistVars(instance, currentNode, WorkflowListenerEventType.TASK_REJECTED,
                    new TaskListenerInput(task.getId(), user, comment));
        }

        // 作废当前实例所有未完成待办
        taskMapper.update(
                null,
                new LambdaUpdateWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, instance.getId())
                        .in(WfTaskEntity::getStatus, List.of(
                                WorkflowTaskStatus.PENDING.name(),
                                WorkflowTaskStatus.WAITING_TURN.name()))
                        .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.name())
                        .set(WfTaskEntity::getHandledAt, now)
        );
        finishNodeExecution(task.getNodeExecutionId(), "RETURNED", now);

        if (WorkflowNodeType.START.name().equalsIgnoreCase(targetNode.type())) {
            createStarterResubmitTask(instance, targetNode, user, comment);
        } else {
            workflowEngine.jumpToNode(instance, graph, targetNode.id());
        }
        return instanceMapper.selectById(instance.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("重试失败工作流实例")
    public WfInstanceEntity retryFailedInstance(UserContext user, UUID instanceId) {
        WfInstanceEntity instance = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfInstanceEntity::getId, instanceId)
        );
        if (instance == null) {
            throw new BusinessException(404, "流程实例不存在");
        }
        if (!WorkflowInstanceStatus.FAILED.name().equals(instance.getStatus())) {
            throw new BusinessException(400, "仅执行失败（FAILED）状态的流程实例支持重试");
        }
        List<WfNodeExecutionEntity> failedExecs = nodeExecutionMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getStatus, "FAILED")
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
        ).getRecords();
        WfNodeExecutionEntity failedExec = failedExecs.isEmpty() ? null : failedExecs.get(0);
        if (failedExec == null) {
            throw new BusinessException(400, "未找到可重试的失败节点记录");
        }

        WfDefinitionVersionEntity version = loadVersion(instance.getDefinitionId(), instance.getVersion());
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        workflowEngine.jumpToNode(instance, graph, failedExec.getNodeId());
        return instanceMapper.selectById(instanceId);
    }

    @Override
    public PageResult<WfCcRecordEntity> pageMyCc(UserContext user, WorkflowPageQuery query) {
        LambdaQueryWrapper<WfCcRecordEntity> wrapper = new LambdaQueryWrapper<WfCcRecordEntity>()
                .eq(WfCcRecordEntity::getTenantId, normalizeTenant(user.tenantId()))
                .eq(WfCcRecordEntity::getUserId, user.userId())
                .orderByAsc(WfCcRecordEntity::getRead)
                .orderByDesc(WfCcRecordEntity::getCreatedAt);
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(WfCcRecordEntity::getInstanceTitle, kw)
                    .or()
                    .like(WfCcRecordEntity::getFlowName, kw));
        }
        Page<WfCcRecordEntity> page = ccRecordMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markCcRead(UserContext user, UUID ccId) {
        ccRecordMapper.update(
                null,
                new LambdaUpdateWrapper<WfCcRecordEntity>()
                        .eq(WfCcRecordEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfCcRecordEntity::getUserId, user.userId())
                        .eq(WfCcRecordEntity::getId, ccId)
                        .set(WfCcRecordEntity::getRead, true)
                        .set(WfCcRecordEntity::getReadAt, OffsetDateTime.now())
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markAllCcRead(UserContext user) {
        ccRecordMapper.update(
                null,
                new LambdaUpdateWrapper<WfCcRecordEntity>()
                        .eq(WfCcRecordEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfCcRecordEntity::getUserId, user.userId())
                        .eq(WfCcRecordEntity::getRead, false)
                        .set(WfCcRecordEntity::getRead, true)
                        .set(WfCcRecordEntity::getReadAt, OffsetDateTime.now())
        );
    }

    private WfTaskEntity requirePendingTask(UserContext user, UUID taskId) {
        WfTaskEntity task = taskMapper.selectOne(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfTaskEntity::getId, taskId)
        );
        if (task == null) {
            throw new BusinessException(404, "审批任务不存在");
        }
        if (!WorkflowTaskStatus.PENDING.name().equals(task.getStatus())) {
            throw new BusinessException(400, "该任务已处理或已失效");
        }
        if (!user.userId().equals(task.getAssigneeId()) && !isAdmin(user)) {
            throw new BusinessException(403, "您不是该任务的指定审批人");
        }
        return task;
    }

    /**
     * 审批任务克隆参数。
     */
    private record TaskCloneSpec(
            WfTaskEntity origin,
            String assigneeId,
            String assigneeName,
            int sequenceOrder,
            String status,
            OffsetDateTime now
    ) {
    }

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
        copy.setDueAt(origin.getDueAt());
        copy.setCreatedAt(spec.now());
        return copy;
    }

    private void activateNextTurnTask(WfTaskEntity nextTurn, WfInstanceEntity instance) {
        nextTurn.setStatus(WorkflowTaskStatus.PENDING.name());
        taskMapper.updateById(nextTurn);
        notifyAssignee(nextTurn, "轮到您审批流程【" + instance.getFlowName() + " - " + nextTurn.getNodeName() + "】");
    }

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
            log.warn("Failed to notify workflow task assignee {}: {}", task.getAssigneeId(), ex.getMessage());
        }
    }

    private void cancelRemainingTasks(List<WfTaskEntity> siblings, UUID excludeId, OffsetDateTime now) {
        for (WfTaskEntity sibling : siblings) {
            if (sibling.getId().equals(excludeId)) {
                continue;
            }
            if (WorkflowTaskStatus.PENDING.name().equals(sibling.getStatus())
                    || WorkflowTaskStatus.WAITING_TURN.name().equals(sibling.getStatus())) {
                sibling.setStatus(WorkflowTaskStatus.CANCELLED.name());
                sibling.setHandledAt(now);
                taskMapper.updateById(sibling);
            }
        }
    }

    private void finishNodeExecution(UUID nodeExecutionId, String status, OffsetDateTime now) {
        WfNodeExecutionEntity exec = nodeExecutionMapper.selectById(nodeExecutionId);
        if (exec != null) {
            exec.setStatus(status);
            exec.setFinishedAt(now);
            if (exec.getStartedAt() != null) {
                exec.setDurationMs(Math.max(0L, now.toInstant().toEpochMilli() - exec.getStartedAt().toInstant().toEpochMilli()));
            }
            nodeExecutionMapper.updateById(exec);
        }
    }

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
            log.warn("Failed to notify starter for workflow instance {}: {}", instance.getId(), ex.getMessage());
        }
    }

    private WfDefinitionVersionEntity loadVersion(UUID definitionId, Integer version) {
        WfDefinitionVersionEntity entity = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, definitionId)
                        .eq(WfDefinitionVersionEntity::getVersion, version)
        );
        if (entity == null) {
            throw new BusinessException(404, "流程发布版本快照不存在");
        }
        return entity;
    }

    private void applyInstanceFilter(LambdaQueryWrapper<WfInstanceEntity> wrapper, WorkflowPageQuery query) {
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(WfInstanceEntity::getTitle, kw)
                    .or()
                    .like(WfInstanceEntity::getFlowName, kw)
                    .or()
                    .like(WfInstanceEntity::getStarterName, kw));
        }
        if (query.status() != null && !query.status().isBlank()) {
            wrapper.eq(WfInstanceEntity::getStatus, query.status().trim().toUpperCase(Locale.ROOT));
        }
    }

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

    private record DetailPermissionContext(
            String formSchema,
            WorkflowGraph graph,
            List<WfNodeExecutionEntity> executions,
            List<WfTaskEntity> tasks
    ) {}

    /**
     * 按查看身份与节点解析表单字段权限：
     * 1. 传入了当前用户（或管理员）的任务 taskId（我的待办 / 我已处理）：
     *    - 待办（PENDING）按该节点原始权限（支持 EDIT/REQUIRED/READONLY/HIDDEN）；
     *    - 已办/历史任务按该节点可见性权限（严格保留 HIDDEN，其余降级为 READONLY）。
     * 2. 未传 taskId（流程查看页面：我发起的 / 抄送我的 / 流程监控）：
     *    - 按已流转完成的历史表单节点（START / APPROVAL 且 status = COMPLETED）取字段可见/可编辑并集，全部渲染为 READONLY；
     *      在所有历史已完成节点中均为 HIDDEN 的字段保持隐藏并脱敏。
     */
    private Map<String, String> resolveDetailFieldPermissions(
            UserContext user,
            WfInstanceEntity instance,
            UUID taskId,
            DetailPermissionContext ctx
    ) {
        if (taskId != null && ctx.tasks() != null) {
            for (WfTaskEntity task : ctx.tasks()) {
                if (taskId.equals(task.getId())
                        && instance.getId().equals(task.getInstanceId())
                        && (user.userId().equals(task.getAssigneeId()) || isAdmin(user))) {
                    FieldPermission defaultPerm = isStartNode(ctx.graph(), task.getNodeId())
                            ? FieldPermission.EDIT
                            : FieldPermission.READONLY;
                    Map<String, String> perms = workflowFormService.resolvePermissionNames(
                            ctx.formSchema(), ctx.graph(), task.getNodeId(), defaultPerm);
                    boolean isPending = WorkflowTaskStatus.PENDING.name().equals(task.getStatus());
                    return isPending ? perms : downgradeNonHiddenToReadonly(perms);
                }
            }
        }

        return resolveCompletedNodesUnionPermissions(ctx);
    }

    /**
     * 计算所有历史已完成表单节点（START / APPROVAL 且 status = COMPLETED）配置为“可见/可编辑”的字段并集，
     * 并将结果统一降级为 READONLY（未开放字段保持 HIDDEN）。
     */
    private Map<String, String> resolveCompletedNodesUnionPermissions(DetailPermissionContext ctx) {
        Set<String> completedFormNodeIds = new LinkedHashSet<>();
        if (ctx.executions() != null) {
            for (WfNodeExecutionEntity exec : ctx.executions()) {
                if (!"COMPLETED".equalsIgnoreCase(exec.getStatus())) {
                    continue;
                }
                if (WorkflowNodeType.START.name().equalsIgnoreCase(exec.getNodeType())
                        || WorkflowNodeType.APPROVAL.name().equalsIgnoreCase(exec.getNodeType())) {
                    if (exec.getNodeId() != null && !exec.getNodeId().isBlank()) {
                        completedFormNodeIds.add(exec.getNodeId());
                    }
                }
            }
        }
        if (completedFormNodeIds.isEmpty()) {
            Map<String, String> startPerms = workflowFormService.resolveStartPermissionNames(
                    ctx.formSchema(), ctx.graph());
            return downgradeNonHiddenToReadonly(startPerms);
        }

        Map<String, String> unionPerms = new LinkedHashMap<>();
        for (String nodeId : completedFormNodeIds) {
            FieldPermission defaultPerm = isStartNode(ctx.graph(), nodeId)
                    ? FieldPermission.EDIT
                    : FieldPermission.READONLY;
            Map<String, String> nodePerms = workflowFormService.resolvePermissionNames(
                    ctx.formSchema(), ctx.graph(), nodeId, defaultPerm);
            for (Map.Entry<String, String> entry : nodePerms.entrySet()) {
                String field = entry.getKey();
                boolean visible = !FieldPermission.HIDDEN.name().equalsIgnoreCase(entry.getValue());
                if (visible) {
                    unionPerms.put(field, FieldPermission.READONLY.name());
                } else {
                    unionPerms.putIfAbsent(field, FieldPermission.HIDDEN.name());
                }
            }
        }
        return unionPerms;
    }

    private Map<String, String> downgradeNonHiddenToReadonly(Map<String, String> perms) {
        Map<String, String> result = new LinkedHashMap<>();
        if (perms == null) {
            return result;
        }
        for (Map.Entry<String, String> entry : perms.entrySet()) {
            String val = entry.getValue();
            if (FieldPermission.HIDDEN.name().equalsIgnoreCase(val)) {
                result.put(entry.getKey(), FieldPermission.HIDDEN.name());
            } else {
                result.put(entry.getKey(), FieldPermission.READONLY.name());
            }
        }
        return result;
    }

    /**
     * 对节点执行轨迹中的表单修改留痕（formChanges）同步过滤当前视角下 HIDDEN 的字段，防止侧信道泄露。
     */
    @SuppressWarnings("unchecked")
    private void maskHiddenExecutionFormChanges(
            List<WfNodeExecutionEntity> executions,
            Map<String, String> fieldPermissions
    ) {
        if (executions == null || executions.isEmpty() || fieldPermissions == null || fieldPermissions.isEmpty()) {
            return;
        }
        boolean hasHidden = fieldPermissions.values().stream()
                .anyMatch(v -> FieldPermission.HIDDEN.name().equalsIgnoreCase(v));
        if (!hasHidden) {
            return;
        }
        for (WfNodeExecutionEntity exec : executions) {
            String rawOutput = exec.getOutputData();
            if (rawOutput == null || rawOutput.isBlank() || !rawOutput.contains("formChanges")) {
                continue;
            }
            Map<String, Object> outputMap = readJsonMap(rawOutput);
            Object rawFormChanges = outputMap.get("formChanges");
            if (!(rawFormChanges instanceof List<?> entries) || entries.isEmpty()) {
                continue;
            }
            List<Map<String, Object>> filteredEntries = new ArrayList<>();
            boolean modified = false;
            for (Object entryObj : entries) {
                if (!(entryObj instanceof Map<?, ?> entryMap)) {
                    continue;
                }
                Object rawChanges = entryMap.get("changes");
                if (!(rawChanges instanceof List<?> changes)) {
                    continue;
                }
                List<Object> visibleChanges = new ArrayList<>();
                for (Object chgObj : changes) {
                    if (chgObj instanceof Map<?, ?> chgMap) {
                        Object fieldVal = chgMap.get("field");
                        String fieldName = fieldVal != null ? String.valueOf(fieldVal) : "";
                        if (FieldPermission.HIDDEN.name().equalsIgnoreCase(fieldPermissions.get(fieldName))) {
                            modified = true;
                            continue;
                        }
                    }
                    visibleChanges.add(chgObj);
                }
                if (!visibleChanges.isEmpty()) {
                    Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) entryMap);
                    copy.put("changes", visibleChanges);
                    filteredEntries.add(copy);
                } else {
                    modified = true;
                }
            }
            if (modified) {
                if (filteredEntries.isEmpty()) {
                    outputMap.remove("formChanges");
                } else {
                    outputMap.put("formChanges", filteredEntries);
                }
                exec.setOutputData(writeJsonSafe(outputMap));
            }
        }
    }

    /**
     * 对审批任务列表中缺失姓名或仅存了用户 ID（如历史记录或服务降级兜底）的 {@code assigneeName} 批量补全真实姓名。
     */
    private void enrichTaskAssigneeNames(String tenantId, List<WfTaskEntity> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return;
        }
        Set<String> idsToResolve = new LinkedHashSet<>();
        for (WfTaskEntity task : tasks) {
            String aid = task.getAssigneeId();
            String aname = task.getAssigneeName();
            if (aid != null && !aid.isBlank() && (aname == null || aname.isBlank() || aname.trim().equals(aid.trim()))) {
                idsToResolve.add(aid.trim());
            }
        }
        if (idsToResolve.isEmpty()) {
            return;
        }
        Map<String, String> nameMap = participantResolver.resolveUserDisplayNames(tenantId, idsToResolve);
        if (nameMap.isEmpty()) {
            return;
        }
        for (WfTaskEntity task : tasks) {
            String aid = task.getAssigneeId();
            if (aid != null) {
                String resolved = nameMap.get(aid.trim());
                if (resolved != null && !resolved.isBlank()) {
                    task.setAssigneeName(resolved);
                }
            }
        }
    }

    private String resolveDisplayNameOrFallback(String tenantId, String userId, String providedName) {
        if (providedName != null && !providedName.isBlank() && !providedName.trim().equals(userId)) {
            return providedName.trim();
        }
        Map<String, String> map = participantResolver.resolveUserDisplayNames(tenantId, List.of(userId));
        String resolved = map.get(userId);
        return (resolved != null && !resolved.isBlank()) ? resolved : userId;
    }

    @SuppressWarnings("unchecked")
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

    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("Failed to parse workflow JSON map: {}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    private String writeJsonSafe(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("Failed to serialize workflow payload: {}", ex.getMessage());
            return "{}";
        }
    }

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
        starterTask.setCreatedAt(now);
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
                throw new BusinessException(400, "流程定义中未找到起始节点");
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
                throw new BusinessException(400, "当前节点配置了驳回到指定节点，但未指定目标节点");
            }
            if (specificId.equals(task.getNodeId())) {
                throw new BusinessException(400, "驳回目标节点不能是当前审批节点自身");
            }
            Set<String> ancestors = graph.findAncestorNodeIds(task.getNodeId());
            if (!ancestors.contains(specificId)) {
                throw new BusinessException(400, "配置的指定驳回节点必须是当前节点的上游节点");
            }
            WorkflowGraph.WorkflowNode specificNode = graph.findNode(specificId);
            if (specificNode == null) {
                throw new BusinessException(400, "配置的指定驳回节点在当前流程版本中不存在");
            }
            return specificNode;
        }

        // USER_SELECT：用户自选（必须是上游已执行节点，且若配置了 rejectSelectableNodeIds 则强制在指定范围内）
        if (requestedTargetId == null || requestedTargetId.isBlank()) {
            throw new BusinessException(400, "请选择驳回退回的目标节点");
        }
        if (requestedTargetId.equals(task.getNodeId())) {
            throw new BusinessException(400, "驳回目标节点不能是当前审批节点自身");
        }
        Set<String> ancestors = graph.findAncestorNodeIds(task.getNodeId());
        if (!ancestors.contains(requestedTargetId)) {
            throw new BusinessException(400, "驳回目标只能是当前节点的上游节点");
        }
        WorkflowGraph.WorkflowNode targetNode = graph.findNode(requestedTargetId);
        if (targetNode == null) {
            throw new BusinessException(400, "目标节点在当前流程版本中不存在");
        }
        Set<String> allowedIds = extractStringIdSet(config.get("rejectSelectableNodeIds"));
        if (!allowedIds.isEmpty() && !allowedIds.contains(requestedTargetId)) {
            throw new BusinessException(400, "当前审批节点不允许驳回至该目标节点");
        }
        return targetNode;
    }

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
            throw new BusinessException(400, "未找到可驳回的上一级节点");
        }
        return startNode;
    }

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

    private void ensureNotStartNodeTask(WfTaskEntity task) {
        WfNodeExecutionEntity exec = nodeExecutionMapper.selectById(task.getNodeExecutionId());
        if (exec != null && WorkflowNodeType.START.name().equalsIgnoreCase(exec.getNodeType())) {
            throw new BusinessException(400, "当前为退回给发起人的重新提交任务，不支持转办、加签或再次驳回");
        }
    }

    private record TaskListenerInput(UUID taskId, UserContext user, String comment) {}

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
        Map<String, Object> writeBack = listenerDispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        instance, node, eventType, input.taskId(), user.userId(), operatorName, input.comment(), variables));
        if (!writeBack.isEmpty()) {
            variables.putAll(writeBack);
            instance.setVariables(writeJsonSafe(variables));
            instance.setUpdatedAt(OffsetDateTime.now());
            instanceMapper.updateById(instance);
        }
    }

    private boolean isStartNode(WorkflowGraph graph, String nodeId) {
        if (graph == null || nodeId == null || nodeId.isBlank()) {
            return false;
        }
        WorkflowGraph.WorkflowNode node = graph.findNode(nodeId);
        return node != null && WorkflowNodeType.START.name().equalsIgnoreCase(node.type());
    }

    private boolean isAdmin(UserContext user) {
        return user != null && user.roles() != null
                && user.roles().stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase);
    }

    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
    }
}
