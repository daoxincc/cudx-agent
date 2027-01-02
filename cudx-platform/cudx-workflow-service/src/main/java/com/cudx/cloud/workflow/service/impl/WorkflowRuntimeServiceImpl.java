package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowInstanceSummaryVO;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.support.ExactNumberMapDeserializer;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.instance.WorkflowCcSupport;
import com.cudx.cloud.workflow.instance.WorkflowDetailViewSupport;
import com.cudx.cloud.workflow.instance.WorkflowInstanceRetryRecoverySupport;
import com.cudx.cloud.workflow.instance.WorkflowInstanceStartSupport;
import com.cudx.cloud.workflow.instance.WorkflowInstanceTerminationSupport;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.service.WorkflowRuntimeService;
import com.cudx.cloud.workflow.task.WorkflowTaskActionSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 流程运行实例与人工审批任务服务实现。
 * <p>
 * 负责流程实例的分页监控、详情聚合以及服务入口事务编排，
 * 并将发起与发布门禁、实例终止控制、失败实例增量重试恢复、详情字段脱敏、人工任务动作与抄送管理委托给对应协作者。
 */
@Slf4j
@Service
public class WorkflowRuntimeServiceImpl implements WorkflowRuntimeService {

    private final WfDefinitionVersionMapper versionMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfTaskMapper taskMapper;
    private final WorkflowEngine workflowEngine;
    private final WorkflowFormService workflowFormService;
    private final ObjectMapper objectMapper;
    private final WorkflowDetailViewSupport detailViewSupport;
    private final WorkflowTaskActionSupport taskActionSupport;
    private final WorkflowCcSupport ccSupport;
    private final WorkflowInstanceStartSupport startSupport;
    private final WorkflowInstanceTerminationSupport terminationSupport;
    private final WorkflowInstanceRetryRecoverySupport retryRecoverySupport;

    /**
     * 兼容 11 参构造方法（用于既有单元测试）。
     *
     * @param definitionMapper    流程定义数据访问器
     * @param versionMapper       流程定义版本数据访问器
     * @param instanceMapper      流程实例数据访问器
     * @param nodeExecutionMapper 节点执行记录数据访问器
     * @param taskMapper          人工任务数据访问器
     * @param workflowEngine      流程执行引擎
     * @param workflowFormService 流程表单服务
     * @param objectMapper        JSON 序列化器
     * @param detailViewSupport   详情视图与脱敏协作者
     * @param taskActionSupport   人工任务动作协作者
     * @param ccSupport           抄送记录协作者
     */
    public WorkflowRuntimeServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            ObjectMapper objectMapper,
            WorkflowDetailViewSupport detailViewSupport,
            WorkflowTaskActionSupport taskActionSupport,
            WorkflowCcSupport ccSupport
    ) {
        this(definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                workflowEngine, workflowFormService, objectMapper, detailViewSupport,
                taskActionSupport, ccSupport, null, null, null);
    }

    /**
     * 兼容 13 参构造方法（用于既有集成测试）。
     *
     * @param definitionMapper       流程定义数据访问器
     * @param versionMapper          流程定义版本数据访问器
     * @param instanceMapper         流程实例数据访问器
     * @param nodeExecutionMapper    节点执行记录数据访问器
     * @param taskMapper             人工任务数据访问器
     * @param workflowEngine         流程执行引擎
     * @param workflowFormService    流程表单服务
     * @param objectMapper           JSON 序列化器
     * @param detailViewSupport      详情视图与脱敏协作者
     * @param taskActionSupport      人工任务动作协作者
     * @param ccSupport              抄送记录协作者
     * @param controlledActionMapper 受控外部动作数据访问器
     * @param releaseBundleClient    试点发布包与 Trace 客户端
     */
    public WorkflowRuntimeServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            ObjectMapper objectMapper,
            WorkflowDetailViewSupport detailViewSupport,
            WorkflowTaskActionSupport taskActionSupport,
            WorkflowCcSupport ccSupport,
            WfControlledActionMapper controlledActionMapper,
            WorkflowReleaseBundleClient releaseBundleClient
    ) {
        this(definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                workflowEngine, workflowFormService, objectMapper, detailViewSupport,
                taskActionSupport, ccSupport, controlledActionMapper, releaseBundleClient, null);
    }

    /**
     * 完整构造方法，注入受控动作 Mapper、试点发布包内部客户端与 Outbox 持久化重试 Mapper（Wave 1 G2/G3）。
     *
     * @param definitionMapper       流程定义数据访问器
     * @param versionMapper          流程定义版本数据访问器
     * @param instanceMapper         流程实例数据访问器
     * @param nodeExecutionMapper    节点执行记录数据访问器
     * @param taskMapper             人工任务数据访问器
     * @param workflowEngine         流程执行引擎
     * @param workflowFormService    流程表单服务
     * @param objectMapper           JSON 序列化器
     * @param detailViewSupport      详情视图与脱敏协作者
     * @param taskActionSupport      人工任务动作协作者
     * @param ccSupport              抄送记录协作者
     * @param controlledActionMapper 受控外部动作数据访问器（可选）
     * @param releaseBundleClient    试点发布包与 Trace 客户端（可选）
     * @param outboxMapper           Outbox 事件数据访问器（可选）
     */
    @Autowired
    public WorkflowRuntimeServiceImpl(
            WfDefinitionMapper definitionMapper,
            WfDefinitionVersionMapper versionMapper,
            WfInstanceMapper instanceMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfTaskMapper taskMapper,
            WorkflowEngine workflowEngine,
            WorkflowFormService workflowFormService,
            ObjectMapper objectMapper,
            WorkflowDetailViewSupport detailViewSupport,
            WorkflowTaskActionSupport taskActionSupport,
            WorkflowCcSupport ccSupport,
            @Autowired(required = false) WfControlledActionMapper controlledActionMapper,
            @Autowired(required = false) WorkflowReleaseBundleClient releaseBundleClient,
            @Autowired(required = false) WfOutboxEventMapper outboxMapper
    ) {
        this.versionMapper = versionMapper;
        this.instanceMapper = instanceMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.taskMapper = taskMapper;
        this.workflowEngine = workflowEngine;
        this.workflowFormService = workflowFormService;
        this.objectMapper = objectMapper;
        this.detailViewSupport = detailViewSupport;
        this.taskActionSupport = taskActionSupport;
        this.ccSupport = ccSupport;
        this.startSupport = new WorkflowInstanceStartSupport(
                definitionMapper, versionMapper, instanceMapper, workflowEngine, workflowFormService,
                objectMapper, releaseBundleClient, outboxMapper);
        this.terminationSupport = new WorkflowInstanceTerminationSupport(
                instanceMapper, nodeExecutionMapper, taskMapper, controlledActionMapper);
        this.retryRecoverySupport = new WorkflowInstanceRetryRecoverySupport(
                versionMapper, instanceMapper, nodeExecutionMapper, workflowEngine,
                objectMapper, controlledActionMapper);
    }

    /**
     * 获取流程发起元数据（含生效版本、表单 Schema 与发起节点字段权限）。
     *
     * @param tenantId     租户 ID
     * @param definitionId 流程定义 ID
     * @return 流程发起元数据视图对象
     */
    @Override
    public WorkflowStartMetaVO getStartMeta(String tenantId, UUID definitionId) {
        return startSupport.getStartMeta(tenantId, definitionId);
    }

    /**
     * 发起新的流程实例（支持基于 requestId 的幂等重试、发布门禁强校验与 Trace 启动登记）。
     *
     * @param user 当前登录用户上下文
     * @param req  流程发起请求参数
     * @return 发起并推进后的流程实例实体
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("发起工作流实例")
    public WfInstanceEntity startInstance(UserContext user, StartInstanceRequest req) {
        return startSupport.startInstance(user, req);
    }

    /**
     * 按数据权限范围分页查询流程实例列表。
     *
     * @param tenantId 租户 ID
     * @param query    分页与筛选条件
     * @return 流程实例分页结果
     */
    @Override
    public PageResult<WfInstanceEntity> pageInstances(String tenantId, WorkflowPageQuery query) {
        LambdaQueryWrapper<WfInstanceEntity> wrapper = new LambdaQueryWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getTenantId, normalizeTenant(tenantId))
                .orderByDesc(WfInstanceEntity::getStartedAt);
        UserContext currentUser = UserContextHolder.get();
        if (currentUser != null && currentUser.isAuthenticated()) {
            DataScopeHelper.apply(wrapper, currentUser, WfInstanceEntity::getOrgId, WfInstanceEntity::getStarterId);
        }
        applyInstanceFilter(wrapper, query);
        Page<WfInstanceEntity> page = instanceMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    /**
     * 分页查询当前用户发起的流程实例列表。
     *
     * @param user  当前登录用户上下文
     * @param query 分页与筛选条件
     * @return 当前用户发起的流程实例分页结果
     */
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

    /**
     * 查询流程实例详情（含流程图、表单定义、按权限脱敏后的表单数据、节点执行轨迹与任务列表）。
     *
     * @param user       当前登录用户上下文
     * @param instanceId 流程实例 ID
     * @param taskId     关联审批任务 ID（可选，用于精确推导当前待办字段权限）
     * @return 流程实例详情视图对象
     */
    @Override
    public WorkflowInstanceDetailVO getInstanceDetail(UserContext user, UUID instanceId, UUID taskId) {
        WfInstanceEntity instance = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfInstanceEntity::getId, instanceId)
        );
        if (instance == null) {
            // 流程实例不存在
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_NOT_FOUND);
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
                        .orderByAsc(WfNodeExecutionEntity::getId)
        );
        List<WfTaskEntity> tasks = taskMapper.selectList(
                new LambdaQueryWrapper<WfTaskEntity>()
                        .eq(WfTaskEntity::getInstanceId, instanceId)
                        .orderByAsc(WfTaskEntity::getCreatedAt)
                        .orderByAsc(WfTaskEntity::getSequenceOrder)
        );
        boolean isCcRecipient = ccSupport != null
                && user != null
                && user.userId() != null
                && ccSupport.hasCcRecord(user.tenantId(), instance.getId(), user.userId());
        assertCanViewInstance(user, instance, tasks, isCcRecipient);
        String graphJson = version != null ? version.getGraphJson() : "{\"nodes\":[],\"edges\":[]}";
        String formSchema = version != null ? version.getFormSchema() : "[]";
        WorkflowGraph graph = workflowEngine.parseGraph(graphJson);

        Map<String, String> fieldPermissions = detailViewSupport.resolveDetailFieldPermissions(
                user, instance, taskId,
                new WorkflowDetailViewSupport.DetailPermissionContext(
                        formSchema, graph, executions, tasks, isCcRecipient));

        Map<String, Object> rawFormData = readJsonMap(instance.getFormData());
        Map<String, Object> maskedFormData = workflowFormService.maskHiddenFields(rawFormData, fieldPermissions);
        String maskedFormDataJson = writeJsonSafe(maskedFormData);
        detailViewSupport.maskHiddenExecutionFormChanges(executions, fieldPermissions);
        List<WfNodeExecutionEntity> mergedExecutions = detailViewSupport.consolidateJoinExecutions(executions, graph);
        detailViewSupport.enrichTaskAssigneeNames(instance.getTenantId(), tasks);

        return new WorkflowInstanceDetailVO(
                WorkflowInstanceSummaryVO.from(instance, maskedFormDataJson),
                graphJson,
                formSchema,
                fieldPermissions,
                mergedExecutions,
                tasks
        );
    }

    /**
     * 终止运行中的流程实例，并按固定锁序取消尚未执行的受控外部动作、人工任务与活跃节点记录。
     *
     * @param user       当前登录用户上下文
     * @param instanceId 待终止的流程实例 ID
     * @param reason     终止原因说明
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("终止工作流实例")
    public void terminateInstance(UserContext user, UUID instanceId, String reason) {
        terminationSupport.terminateInstance(user, instanceId, reason);
    }

    /**
     * 分页查询当前用户的待办或已办人工审批任务。
     *
     * @param user  当前登录用户上下文
     * @param mode  查询模式（todo / done）
     * @param query 分页与筛选条件
     * @return 审批任务分页结果
     */
    @Override
    public PageResult<WfTaskEntity> pageMyTasks(UserContext user, String mode, WorkflowPageQuery query) {
        return taskActionSupport.pageMyTasks(user, mode, query);
    }

    /**
     * 办理人工审批任务（同意、驳回或表单更新）。
     *
     * @param user   当前登录用户上下文
     * @param taskId 审批任务 ID
     * @param req    办理请求参数
     * @return 办理推进后的流程实例实体
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("办理工作流审批任务")
    public WfInstanceEntity handleTask(UserContext user, UUID taskId, HandleTaskRequest req) {
        return taskActionSupport.handleTask(user, taskId, req);
    }

    /**
     * 将人工审批任务转办给其他处理人。
     *
     * @param user   当前登录用户上下文
     * @param taskId 审批任务 ID
     * @param req    转办请求参数
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("转办工作流审批任务")
    public void transferTask(UserContext user, UUID taskId, TransferTaskRequest req) {
        taskActionSupport.transferTask(user, taskId, req);
    }

    /**
     * 为当前人工审批任务执行前加签或后加签。
     *
     * @param user   当前登录用户上下文
     * @param taskId 审批任务 ID
     * @param req    加签请求参数
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("加签工作流审批任务")
    public void addSignTask(UserContext user, UUID taskId, AddSignTaskRequest req) {
        taskActionSupport.addSignTask(user, taskId, req);
    }

    /**
     * 驳回并退回人工审批任务至指定前置节点。
     *
     * @param user   当前登录用户上下文
     * @param taskId 审批任务 ID
     * @param req    退回请求参数
     * @return 退回后的流程实例实体
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("驳回并退回工作流审批任务")
    public WfInstanceEntity returnTask(UserContext user, UUID taskId, ReturnTaskRequest req) {
        return taskActionSupport.returnTask(user, taskId, req);
    }

    /**
     * 对执行失败的流程实例执行精准增量重试恢复。
     *
     * @param user       当前登录用户上下文
     * @param instanceId 待重试的流程实例 ID
     * @return 重试推进后的流程实例实体
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("重试失败工作流实例")
    public WfInstanceEntity retryFailedInstance(UserContext user, UUID instanceId) {
        return retryRecoverySupport.retryFailedInstance(user, instanceId);
    }

    /**
     * 分页查询抄送给当前用户的流程记录。
     *
     * @param user  当前登录用户上下文
     * @param query 分页与筛选条件
     * @return 抄送记录分页结果
     */
    @Override
    public PageResult<WfCcRecordEntity> pageMyCc(UserContext user, WorkflowPageQuery query) {
        return ccSupport.pageMyCc(user, query);
    }

    /**
     * 标记单条抄送记录为已读。
     *
     * @param user 当前登录用户上下文
     * @param ccId 抄送记录 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markCcRead(UserContext user, UUID ccId) {
        ccSupport.markCcRead(user, ccId);
    }

    /**
     * 将当前用户全部未读抄送记录标记为已读。
     *
     * @param user 当前登录用户上下文
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markAllCcRead(UserContext user) {
        ccSupport.markAllCcRead(user);
    }

    /**
     * 为流程实例分页查询条件附加关键字模糊匹配与状态过滤条件。
     *
     * @param wrapper MyBatis-Plus 查询包装器
     * @param query   分页查询参数
     */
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

    /**
     * 将 JSON 字符串安全解析为有序键值映射，解析失败时记录告警并返回空映射。
     *
     * @param json JSON 字符串
     * @return 有序键值映射
     */
    private Map<String, Object> readJsonMap(String json) {
        return ExactNumberMapDeserializer.readExactMap(objectMapper, json);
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
     * 判断当前用户是否具备管理员身份或系统内置管理员角色。
     *
     * @param user 当前登录用户上下文
     * @return 为管理员返回 {@code true}
     */
    private boolean isAdmin(UserContext user) {
        return user != null && (user.admin()
                || (user.roles() != null
                && user.roles().stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase)));
    }

    /**
     * 校验当前用户是否有权查看指定流程实例详情（放行发起人、管理员、任务经办人、抄送人及数据权限覆盖范围内的成员）。
     *
     * @param user          当前登录用户上下文
     * @param instance      流程实例实体
     * @param tasks         流程实例下的审批任务列表
     * @param isCcRecipient 当前用户是否为该实例的抄送接收人
     */
    private void assertCanViewInstance(
            UserContext user,
            WfInstanceEntity instance,
            List<WfTaskEntity> tasks,
            boolean isCcRecipient
    ) {
        if (user == null || !user.isAuthenticated()) {
            // 未登录或身份凭证无效
            throw BusinessException.of(WorkflowErrorCode.CREDENTIALS_INVALID);
        }
        if (isAdmin(user) || user.canAccessAllOrgs()) {
            return;
        }
        if (user.userId() != null && user.userId().equals(instance.getStarterId())) {
            return;
        }
        boolean isTaskParticipant = tasks != null && tasks.stream()
                .anyMatch(t -> user.userId() != null && user.userId().equals(t.getAssigneeId()));
        if (isTaskParticipant) {
            return;
        }
        if (DataScopeValidator.canAccess(user, instance.getOrgId(), instance.getStarterId())) {
            return;
        }
        if (isCcRecipient) {
            return;
        }
        // 无权查看该流程实例详情
        throw BusinessException.of(WorkflowErrorCode.INSTANCE_VIEW_FORBIDDEN);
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
