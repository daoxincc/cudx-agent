package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.workflow.enums.ApprovalMode;
import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.form.FormFieldChange;
import com.cudx.cloud.workflow.form.WorkflowFormService;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private final WorkflowEngine workflowEngine;
    private final WorkflowFormService workflowFormService;
    private final NoticeSender noticeSender;
    private final ObjectMapper objectMapper;

    public WorkflowRuntimeServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            NoticeSender noticeSender,
            ObjectMapper objectMapper
    ) {
        this.definitionMapper = definitionMapper;
        this.versionMapper = versionMapper;
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.taskMapper = taskMapper;
        this.workflowEngine = workflowEngine;
        this.workflowFormService = workflowFormService;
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

        String activeNodeId = resolveEditableTaskNodeId(user, instanceId, taskId, tasks);
        Map<String, String> fieldPermissions = workflowFormService.resolvePermissionNames(
                formSchema, graph, activeNodeId, FieldPermission.READONLY);

        Map<String, Object> rawFormData = readJsonMap(instance.getFormData());
        Map<String, Object> maskedFormData = workflowFormService.maskHiddenFields(rawFormData, fieldPermissions);
        instance.setFormData(writeJsonSafe(maskedFormData));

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
        if (req == null || req.action() == null || req.action().isBlank()) {
            throw new BusinessException(400, "审批动作不能为空（APPROVE / REJECT）");
        }
        String action = req.action().trim().toUpperCase(Locale.ROOT);
        if (!"APPROVE".equals(action) && !"REJECT".equals(action)) {
            throw new BusinessException(400, "审批动作仅支持 APPROVE 或 REJECT");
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
                version.getFormSchema(),
                graph,
                task.getNodeId(),
                currentFormData,
                req.formData(),
                "APPROVE".equals(action)
        );
        if (!mergeResult.changes().isEmpty()) {
            instance.setFormData(writeJsonSafe(mergeResult.mergedFormData()));
            Map<String, Object> variables = readJsonMap(instance.getVariables());
            variables.put("start", mergeResult.mergedFormData());
            instance.setVariables(writeJsonSafe(variables));
            instance.setUpdatedAt(now);
            instanceMapper.updateById(instance);
            recordFormChanges(task.getNodeExecutionId(), user, mergeResult.changes(), now);
        }

        String comment = req.comment() != null ? req.comment().trim() : "";
        task.setStatus("APPROVE".equals(action) ? WorkflowTaskStatus.APPROVED.name() : WorkflowTaskStatus.REJECTED.name());
        task.setComment(comment);
        task.setHandledAt(now);
        taskMapper.updateById(task);

        List<WfTaskEntity> siblingTasks = taskMapper.selectList(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getNodeExecutionId, task.getNodeExecutionId())
                        .orderByAsc(WfTaskEntity::getSequenceOrder)
        );

        if ("REJECT".equals(action)) {
            cancelRemainingTasks(siblingTasks, task.getId(), now);
            finishNodeExecution(task.getNodeExecutionId(), "REJECTED", now);
            instance.setStatus(WorkflowInstanceStatus.REJECTED.name());
            instance.setCurrentNodeIds("[]");
            instance.setErrorMessage("节点[" + task.getNodeName() + "]被 " + user.username() + " 驳回"
                    + (comment.isBlank() ? "" : "：" + comment));
            instance.setFinishedAt(now);
            instance.setUpdatedAt(now);
            instanceMapper.updateById(instance);
            notifyStarterResult(instance, false, comment);
            return instance;
        }

        ApprovalMode mode = parseApprovalMode(task.getApprovalMode());
        boolean nodeCompleted = false;
        if (mode == ApprovalMode.ANY) {
            cancelRemainingTasks(siblingTasks, task.getId(), now);
            nodeCompleted = true;
        } else if (mode == ApprovalMode.ALL) {
            nodeCompleted = siblingTasks.stream()
                    .allMatch(t -> WorkflowTaskStatus.APPROVED.name().equals(t.getStatus()));
        } else if (mode == ApprovalMode.SEQUENTIAL) {
            WfTaskEntity nextTurn = siblingTasks.stream()
                    .filter(t -> WorkflowTaskStatus.WAITING_TURN.name().equals(t.getStatus()))
                    .min(Comparator.comparingInt(WfTaskEntity::getSequenceOrder))
                    .orElse(null);
            if (nextTurn != null) {
                nextTurn.setStatus(WorkflowTaskStatus.PENDING.name());
                taskMapper.updateById(nextTurn);
            } else {
                nodeCompleted = true;
            }
        }

        if (nodeCompleted) {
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
                    "APPROVAL",
                    approved ? "INFO" : "WARNING",
                    NoticeChannel.INBOX.name(),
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

    private String resolveEditableTaskNodeId(
            UserContext user,
            UUID instanceId,
            UUID taskId,
            List<WfTaskEntity> tasks
    ) {
        if (taskId == null || tasks == null || tasks.isEmpty()) {
            return null;
        }
        for (WfTaskEntity task : tasks) {
            if (taskId.equals(task.getId())
                    && instanceId.equals(task.getInstanceId())
                    && WorkflowTaskStatus.PENDING.name().equals(task.getStatus())
                    && (user.userId().equals(task.getAssigneeId()) || isAdmin(user))) {
                return task.getNodeId();
            }
        }
        return null;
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

    private boolean isAdmin(UserContext user) {
        return user != null && user.roles() != null
                && user.roles().stream().anyMatch("ADMIN"::equalsIgnoreCase);
    }

    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? "default" : tenantId;
    }
}
