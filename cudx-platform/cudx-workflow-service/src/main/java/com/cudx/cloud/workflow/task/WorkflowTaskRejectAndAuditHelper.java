package com.cudx.cloud.workflow.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.api.workflow.enums.ApprovalMode;
import com.cudx.cloud.api.workflow.enums.RejectStrategy;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeExecutionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.listener.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.WorkflowGraphValidator;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.TaskTimeoutAction;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.support.ExactNumberMapDeserializer;
import com.cudx.cloud.workflow.form.FormFieldChange;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 工作流审批任务驳回与审计协作者：负责驳回目标节点解析、发起人重提任务创建、表单字段变更留痕、
 * 站内消息通知、用户显示名核实、监听器事件派发与通用 JSON/权限/租户辅助。
 */
@Slf4j
final class WorkflowTaskRejectAndAuditHelper {

    private final WfDefinitionVersionMapper versionMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfTaskMapper taskMapper;
    private final WorkflowEngine workflowEngine;
    private final WorkflowParticipantResolver participantResolver;
    private final WorkflowListenerDispatcher listenerDispatcher;
    private final NoticeSender noticeSender;
    private final ObjectMapper objectMapper;

    /**
     * 构造方法，注入版本/实例/节点/任务数据访问组件、工作流引擎、参与者解析器、监听器派发器、通知发送器与 JSON 序列化器。
     *
     * @param versionMapper       流程定义版本数据访问组件
     * @param instanceMapper      流程实例数据访问组件
     * @param nodeExecutionMapper 节点执行记录数据访问组件
     * @param taskMapper          审批任务数据访问组件
     * @param workflowEngine      工作流执行引擎
     * @param participantResolver 参与者显示名解析器
     * @param listenerDispatcher  监听器事件派发器
     * @param noticeSender        站内通知发送器
     * @param objectMapper        JSON 序列化器
     */
    WorkflowTaskRejectAndAuditHelper(
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowEngine workflowEngine,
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
        this.participantResolver = participantResolver;
        this.listenerDispatcher = listenerDispatcher;
        this.noticeSender = noticeSender;
        this.objectMapper = objectMapper;
    }

    /**
     * 向任务指定审批人发送站内待办通知，发送失败仅记录告警不阻断主流程。
     *
     * @param task    审批任务实体
     * @param content 通知正文
     */
    void notifyAssignee(WfTaskEntity task, String content) {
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
     * 向流程发起人发送审批结果站内通知，发送失败仅记录告警不阻断流程完结。
     *
     * @param instance 流程实例实体
     * @param approved 是否审批通过
     * @param comment  审批意见
     */
    void notifyStarterResult(WfInstanceEntity instance, boolean approved, String comment) {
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
     * 强制通过用户中心核实目标接收人存在且有效，严禁轻信前端传入的显示名称或对不存在的用户静默回退派单。
     *
     * @param tenantId 租户 ID
     * @param userId   目标接收人用户 ID
     * @return 经用户中心核实后的展示名称
     */
    String resolveVerifiedUserDisplayName(String tenantId, String userId) {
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
    String resolveDisplayNameOrFallback(String tenantId, String userId, String providedName) {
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
    void recordFormChanges(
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
        nodeExecutionMapper.update(new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                .eq(WfNodeExecutionEntity::getId, exec.getId())
                .set(WfNodeExecutionEntity::getOutputData, exec.getOutputData(),
                        WorkflowTaskSequenceAndLinkHelper.JSONB_TYPE_HANDLER_MAPPING));
    }

    /**
     * 在流程驳回至开始节点时暂停于 START 节点，为发起人创建重新提交待办并发送通知。
     *
     * @param instance  流程实例实体
     * @param startNode 开始节点定义
     * @param operator  执行驳回的审批人上下文
     * @param comment   驳回原因
     */
    void createStarterResubmitTask(
            WfInstanceEntity instance,
            WorkflowGraph.WorkflowNode startNode,
            UserContext operator,
            String comment
    ) {
        WfNodeExecutionEntity startExec = workflowEngine.pauseAtStartNode(instance, startNode);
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
    WorkflowGraph.WorkflowNode resolveRejectTargetNode(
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
            if (!WorkflowGraphValidator.returnTargetIds(graph, task.getNodeId()).contains(specificId)) {
                // 当前审批节点不允许驳回至该目标节点
                throw BusinessException.of(WorkflowErrorCode.TASK_RETURN_TARGET_NOT_ALLOWED);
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
        if ((!allowedIds.isEmpty() && !allowedIds.contains(requestedTargetId))
                || !WorkflowGraphValidator.returnTargetIds(graph, task.getNodeId()).contains(requestedTargetId)) {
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
                        .orderByAsc(WfNodeExecutionEntity::getId)
        );
        Set<String> candidates = WorkflowGraphValidator.returnTargetIds(graph, task.getNodeId());
        String prevNodeId = null;
        for (WfNodeExecutionEntity exec : executions) {
            if (task.getNodeExecutionId() != null && task.getNodeExecutionId().equals(exec.getId())) {
                break;
            }
            if (candidates.contains(exec.getNodeId())
                    && WorkflowNodeExecutionStatus.COMPLETED.name().equalsIgnoreCase(exec.getStatus())) {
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
    void ensureNotStartNodeTask(WfTaskEntity task) {
        WfNodeExecutionEntity exec = nodeExecutionMapper.selectById(task.getNodeExecutionId());
        if (exec != null && WorkflowNodeType.START.name().equalsIgnoreCase(exec.getNodeType())) {
            // 当前为退回给发起人的重新提交任务，不支持转办、加签或再次驳回
            throw BusinessException.of(WorkflowErrorCode.TASK_RESUBMIT_UNSUPPORTED_OPERATION);
        }
    }

    /**
     * 监听器事件触发入参快照。
     *
     * @param taskId           审批任务 ID
     * @param user             操作人上下文
     * @param comment          审批意见
     * @param executionScopeId 监听器执行作用域标识
     */
    record TaskListenerInput(UUID taskId, UserContext user, String comment, UUID executionScopeId) {
        /**
         * 便捷构造方法，默认以 {@code taskId} 作为监听器执行作用域标识。
         *
         * @param taskId  审批任务 ID
         * @param user    操作人上下文
         * @param comment 审批意见
         */
        TaskListenerInput(UUID taskId, UserContext user, String comment) {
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
    void triggerNodeListenerAndPersistVars(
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
            instanceMapper.update(new LambdaUpdateWrapper<WfInstanceEntity>()
                    .eq(WfInstanceEntity::getId, instance.getId())
                    .set(WfInstanceEntity::getVariables, instance.getVariables(),
                            WorkflowTaskSequenceAndLinkHelper.JSONB_TYPE_HANDLER_MAPPING)
                    .set(WfInstanceEntity::getUpdatedAt, OffsetDateTime.now()));
        }
    }

    /**
     * 将 JSON 字符串安全解析为有序键值映射，解析失败时记录告警并返回空映射。
     *
     * @param json JSON 字符串
     * @return 有序键值映射
     */
    Map<String, Object> readJsonMap(String json) {
        return ExactNumberMapDeserializer.readExactMap(objectMapper, json);
    }

    /**
     * 将对象安全序列化为 JSON 字符串。
     *
     * @param value 待序列化对象
     * @return JSON 字符串
     */
    String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }

    /**
     * 判断指定节点是否为流程开始（START）节点。
     *
     * @param graph  流程定义图模型
     * @param nodeId 节点 ID
     * @return 为开始节点返回 {@code true}
     */
    boolean isStartNode(WorkflowGraph graph, String nodeId) {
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
    boolean isAdmin(UserContext user) {
        return user != null && user.roles() != null
                && user.roles().stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase);
    }

    /**
     * 按流程定义 ID 与版本号加载发布版本快照，不存在时抛出业务异常。
     *
     * @param definitionId 流程定义 ID
     * @param version      版本号
     * @return 流程定义版本快照实体
     */
    WfDefinitionVersionEntity loadVersion(UUID definitionId, Integer version) {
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
     * 判断当前逾期待办是否属于硬截止失效策略：
     * 受控写动作任务一律硬截止；普通审批节点仅在配置 AUTO_REJECT / AUTO_APPROVE 时硬截止，
     * 配置为 REMIND（仅催办）时允许审批人在逾期后继续人工办理。
     *
     * @param task 审批任务实体
     * @return 属于硬截止失效策略返回 {@code true}，否则返回 {@code false}
     */
    boolean isHardExpireTask(WfTaskEntity task) {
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

    /**
     * 规范化租户标识，为空时回退至默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
    }
}
