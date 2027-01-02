package com.cudx.cloud.workflow.listener;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerExecMode;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerFailurePolicy;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerTargetType;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerHandlerMeta;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowListenerLogStatus;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfListenerLogMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流节点与任务业务监听器统一调度引擎。
 * <p>
 * 支持两类联动目标：
 * 1. {@code SERVICE}：平台内部业务微服务（基于服务发现直连 {@code /api/v1/workflow-listener/invoke}）；
 * 2. {@code INTEGRATION}：外部接口集成中心（调用已登记的 REST / SOAP 1.1 / SOAP 1.2 接口）。
 * 支持同步阻塞（含业务阻断与变量回写）、异步非阻塞以及失败日志独立事务落库、手动重试与人工对账闭环。
 */
@Slf4j
@Component
public class WorkflowListenerDispatcher {

    private final WfListenerLogMapper logMapper;
    private final WorkflowListenerLogService logService;
    private final WfInstanceMapper instanceMapper;
    private final WorkflowListenerEventSupport eventSupport;
    private final WorkflowListenerDiscoverySupport discoverySupport;
    private final WorkflowListenerTargetInvoker targetInvoker;
    private final WorkflowListenerReplaySnapshotSupport replaySupport;
    private final WorkflowListenerIdempotencySupport idempotencySupport;

    /**
     * 构造监听器调度引擎（6 参兼容构造）。
     *
     * @param loadBalancedRestClientBuilder 负载均衡 RestClient 构建器
     * @param discoveryClient               服务发现客户端
     * @param integrationClient             外部集成中心客户端
     * @param logMapper                     监听日志 Mapper
     * @param logService                    监听日志独立事务服务
     * @param objectMapper                  Jackson 对象映射器
     */
    public WorkflowListenerDispatcher(
            @LoadBalanced RestClient.Builder loadBalancedRestClientBuilder,
            DiscoveryClient discoveryClient,
            IntegrationClient integrationClient,
            WfListenerLogMapper logMapper,
            WorkflowListenerLogService logService,
            ObjectMapper objectMapper
    ) {
        this(loadBalancedRestClientBuilder, discoveryClient, integrationClient,
                logMapper, logService, objectMapper, null, null, null, null);
    }

    /**
     * 构造监听器调度引擎（8 参兼容构造）。
     *
     * @param loadBalancedRestClientBuilder 负载均衡 RestClient 构建器
     * @param discoveryClient               服务发现客户端
     * @param integrationClient             外部集成中心客户端
     * @param logMapper                     监听日志 Mapper
     * @param logService                    监听日志独立事务服务
     * @param objectMapper                  Jackson 对象映射器
     * @param instanceMapper                流程实例 Mapper
     * @param definitionVersionMapper       流程定义版本 Mapper
     */
    public WorkflowListenerDispatcher(
            @LoadBalanced RestClient.Builder loadBalancedRestClientBuilder,
            DiscoveryClient discoveryClient,
            IntegrationClient integrationClient,
            WfListenerLogMapper logMapper,
            WorkflowListenerLogService logService,
            ObjectMapper objectMapper,
            WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper definitionVersionMapper
    ) {
        this(loadBalancedRestClientBuilder, discoveryClient, integrationClient,
                logMapper, logService, objectMapper, instanceMapper, definitionVersionMapper, null, null);
    }

    /**
     * 构造监听器调度引擎（完整 Spring 注入构造）。
     *
     * @param loadBalancedRestClientBuilder 负载均衡 RestClient 构建器
     * @param discoveryClient               服务发现客户端
     * @param integrationClient             外部集成中心客户端
     * @param logMapper                     监听日志 Mapper
     * @param logService                    监听日志独立事务服务
     * @param objectMapper                  Jackson 对象映射器
     * @param instanceMapper                流程实例 Mapper
     * @param definitionVersionMapper       流程定义版本 Mapper
     * @param nodeExecutionMapper           节点执行记录 Mapper
     * @param controlledActionMapper        受控动作 Mapper
     */
    @Autowired
    public WorkflowListenerDispatcher(
            @LoadBalanced RestClient.Builder loadBalancedRestClientBuilder,
            DiscoveryClient discoveryClient,
            IntegrationClient integrationClient,
            WfListenerLogMapper logMapper,
            WorkflowListenerLogService logService,
            ObjectMapper objectMapper,
            WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper definitionVersionMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfControlledActionMapper controlledActionMapper
    ) {
        this.logMapper = logMapper;
        this.logService = logService;
        this.instanceMapper = instanceMapper;
        this.eventSupport = new WorkflowListenerEventSupport(objectMapper);
        this.discoverySupport = new WorkflowListenerDiscoverySupport(
                loadBalancedRestClientBuilder, discoveryClient, integrationClient);
        this.targetInvoker = new WorkflowListenerTargetInvoker(
                loadBalancedRestClientBuilder, integrationClient);
        this.replaySupport = new WorkflowListenerReplaySnapshotSupport(
                eventSupport,
                objectMapper,
                new WorkflowListenerReplaySnapshotSupport.SnapshotMappers(
                        logMapper, instanceMapper, definitionVersionMapper, nodeExecutionMapper, controlledActionMapper));
        this.idempotencySupport = new WorkflowListenerIdempotencySupport(
                eventSupport,
                replaySupport,
                new WorkflowListenerIdempotencySupport.IdempotencyDeps(logMapper, instanceMapper, objectMapper));
    }

    /**
     * 触发监听器的上下文参数。
     *
     * @param instance     流程实例实体
     * @param node         当前流程图节点
     * @param eventType    触发事件类型
     * @param taskId       审批任务 ID（非任务事件为 null）
     * @param operatorId   操作人 ID
     * @param operatorName 操作人姓名
     * @param comment      审批意见
     * @param variables    当前流程上下文变量
     * @param executionKey 确定性幂等作用域键（节点执行 ID 或任务 ID）
     */
    public record ListenerTriggerContext(
            WfInstanceEntity instance,
            WorkflowGraph.WorkflowNode node,
            WorkflowListenerEventType eventType,
            UUID taskId,
            String operatorId,
            String operatorName,
            String comment,
            Map<String, Object> variables,
            String executionKey
    ) {
        /**
         * 兼容历史 8 参构造：若传入 {@code taskId} 则自动以其作为幂等作用域键。
         *
         * @param instance     流程实例实体
         * @param node         当前流程图节点
         * @param eventType    触发事件类型
         * @param taskId       审批任务 ID
         * @param operatorId   操作人 ID
         * @param operatorName 操作人姓名
         * @param comment      审批意见
         * @param variables    当前流程上下文变量
         */
        public ListenerTriggerContext(
                WfInstanceEntity instance,
                WorkflowGraph.WorkflowNode node,
                WorkflowListenerEventType eventType,
                UUID taskId,
                String operatorId,
                String operatorName,
                String comment,
                Map<String, Object> variables
        ) {
            this(instance, node, eventType, taskId, operatorId, operatorName, comment, variables,
                    taskId != null ? taskId.toString() : null);
        }
    }

    /**
     * 触发指定节点上匹配当前事件类型的全部启用监听器。
     *
     * @param ctx 触发上下文
     * @return 同步监听器回写的变量合并映射（非空时由调用方持久化到流程实例上下文）
     */
    public Map<String, Object> dispatch(ListenerTriggerContext ctx) {
        if (ctx == null || ctx.node() == null || ctx.instance() == null || ctx.eventType() == null) {
            return Map.of();
        }
        List<WorkflowListenerEventSupport.ListenerSpec> specs =
                eventSupport.extractListeners(ctx.node(), ctx.eventType());
        if (specs.isEmpty()) {
            return Map.of();
        }

        Map<String, Object> formData = eventSupport.readJsonMap(ctx.instance().getFormData());
        Map<String, Object> varsSnapshot = ctx.variables() != null
                ? new LinkedHashMap<>(ctx.variables())
                : eventSupport.readJsonMap(ctx.instance().getVariables());
        Map<String, Object> writeBackVariables = new LinkedHashMap<>();

        String safeTenant = (ctx.instance().getTenantId() != null && !ctx.instance().getTenantId().isBlank())
                ? ctx.instance().getTenantId()
                : TenantConstants.DEFAULT_TENANT;
        boolean hasDeterministicScope = ctx.executionKey() != null && !ctx.executionKey().isBlank();

        WorkflowListenerEventSupport.EventDataSnapshot dataSnapshot =
                new WorkflowListenerEventSupport.EventDataSnapshot(formData, varsSnapshot);

        for (int specIndex = 0; specIndex < specs.size(); specIndex++) {
            WorkflowListenerEventSupport.ListenerSpec spec = specs.get(specIndex);
            String inputDigest = eventSupport.computeInputDigest(formData, varsSnapshot, ctx.comment());
            String eventId = eventSupport.resolveEventId(ctx, spec, specIndex, inputDigest);
            if (spec.execMode() == WorkflowListenerExecMode.ASYNC) {
                WorkflowListenerEvent event = eventSupport.buildEvent(eventId, ctx, spec, dataSnapshot);
                dispatchAsyncAfterCommit(spec, event);
            } else {
                // 若具备确定性执行作用域，按固定序对三段新指纹/上一版两段指纹/最早无指纹 eventId 获取事务级排他锁；
                // 优先检查同执行作用域同监听器槽位是否存在未确认 IN_PROGRESS 日志（防止改回旧输入绕过未核实调用），
                // 确认无未确认调用后再查询可复用的 SUCCESS 日志
                if (hasDeterministicScope) {
                    String legacyFormCommentDigest = eventSupport.computeLegacyFormCommentDigest(formData, ctx.comment());
                    String legacyFormCommentEventId = eventSupport.resolveEventId(ctx, spec, specIndex, legacyFormCommentDigest);
                    String legacyEventId = eventSupport.resolveEventId(ctx, spec, specIndex, "");
                    List<String> candidateEventIds = List.of(eventId, legacyFormCommentEventId, legacyEventId);
                    idempotencySupport.lockAllEventsInOrder(safeTenant, candidateEventIds);
                    WfListenerLogEntity inProgressLog = idempotencySupport.findInProgressListenerLog(
                            new WorkflowListenerIdempotencySupport.DispatchInProgressProbe(
                                    safeTenant, candidateEventIds, ctx, spec, specIndex));
                    if (inProgressLog != null) {
                        // 监听器事件（{0}）上次调用结果未确认落盘，已中止自动重调以防重复执行，请人工核实后处理
                        throw BusinessException.of(
                                WorkflowErrorCode.LISTENER_EXECUTION_OUTCOME_UNCERTAIN, inProgressLog.getEventId());
                    }
                    WfListenerLogEntity succeededLog = idempotencySupport.findReusableSucceededLog(
                            new WorkflowListenerIdempotencySupport.LegacyLogLookup(
                                    safeTenant, eventId, legacyFormCommentEventId, legacyEventId,
                                    inputDigest, ctx.eventType()));
                    if (succeededLog != null) {
                        Map<String, Object> cachedVars = eventSupport.extractResultVariables(
                                succeededLog.getEventId(), succeededLog.getResponsePayload());
                        if (!cachedVars.isEmpty()) {
                            writeBackVariables.putAll(cachedVars);
                            varsSnapshot.putAll(cachedVars);
                            if (ctx.variables() != null) {
                                ctx.variables().putAll(cachedVars);
                            }
                        }
                        continue;
                    }
                }
                WorkflowListenerEvent event = eventSupport.buildEvent(eventId, ctx, spec, dataSnapshot);
                WorkflowListenerResult result = invokeAndRecord(spec, event, true, hasDeterministicScope);
                if (result.success() && result.variables() != null && !result.variables().isEmpty()) {
                    writeBackVariables.putAll(result.variables());
                    varsSnapshot.putAll(result.variables());
                    if (ctx.variables() != null) {
                        ctx.variables().putAll(result.variables());
                    }
                }
                if (!result.success() && spec.failurePolicy() == WorkflowListenerFailurePolicy.BLOCK) {
                    if (result.message() != null && !result.message().isBlank()) {
                        // 业务监听器拦截：{0}
                        throw BusinessException.of(WorkflowErrorCode.LISTENER_BLOCKED, result.message());
                    }
                    // 业务监听器拦截：业务校验未通过
                    throw BusinessException.of(WorkflowErrorCode.LISTENER_BLOCKED_DEFAULT);
                }
            }
        }
        return writeBackVariables;
    }

    /**
     * 获取当前注册中心中已接入工作流监听器 SDK 的业务微服务名称列表。
     *
     * @return 排序后的微服务名列表
     */
    public List<String> listRegisteredServices() {
        return discoverySupport.listRegisteredServices();
    }

    /**
     * 拉取目标微服务中通过 {@code @WorkflowListener} 注册的监听器元数据列表（未接入的服务直接返回空列表，不发起无效探测）。
     *
     * @param serviceName 目标微服务名
     * @return 监听器元数据列表
     */
    public List<WorkflowListenerHandlerMeta> listServiceHandlers(String serviceName) {
        return discoverySupport.listServiceHandlers(serviceName);
    }

    /**
     * 拉取外部接口集成中心中所有启用状态的 REST / SOAP 接口摘要列表。
     *
     * @param tenantId 租户 ID
     * @return 外部接口摘要列表
     */
    public List<IntegrationEndpointSummary> listIntegrationEndpoints(String tenantId) {
        return discoverySupport.listIntegrationEndpoints(tenantId);
    }

    /**
     * 查询指定流程实例的监听器执行日志列表（按时间倒序）。
     *
     * @param tenantId   租户 ID
     * @param instanceId 流程实例 ID
     * @return 监听日志列表
     */
    public List<WfListenerLogEntity> listLogsByInstance(String tenantId, UUID instanceId) {
        String safeTenant = (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
        return logMapper.selectList(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, safeTenant)
                        .eq(WfListenerLogEntity::getInstanceId, instanceId)
                        .orderByDesc(WfListenerLogEntity::getCreatedAt)
        );
    }

    /**
     * 按原始事件载荷一键重试历史监听器调用记录。
     * <p>
     * 在事务内按 {@code (tenantId, eventId)} 获取排他咨询锁后二次校验最新状态，防止与自动续跑或其他手工重试并发双调；
     * 仅当存在载荷完好可解析的 {@code SUCCESS} 记录时拒绝重试，允许对旧版本截断导致响应载荷损坏的历史 {@code SUCCESS} 日志手工重放恢复。
     *
     * @param tenantId 租户 ID
     * @param logId    历史日志 ID
     * @return 重试后的最新日志记录
     */
    @Transactional(rollbackFor = Exception.class)
    public WfListenerLogEntity retryLog(String tenantId, UUID logId) {
        String safeTenant = (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
        WfListenerLogEntity initialLog = logMapper.selectOne(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, safeTenant)
                        .eq(WfListenerLogEntity::getId, logId)
        );
        if (initialLog == null) {
            // 监听器执行日志不存在
            throw BusinessException.of(WorkflowErrorCode.LISTENER_LOG_NOT_FOUND);
        }
        List<String> lockEventIds = idempotencySupport.resolveRelatedEventIdsForRetry(safeTenant, initialLog);
        idempotencySupport.lockAllEventsInOrder(safeTenant, lockEventIds);
        // 拿锁后重新加载最新日志，防止并发自动续跑或并发手工重试已将其更新为完好 SUCCESS 或递增 retryCount
        WfListenerLogEntity oldLog = logMapper.selectOne(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, safeTenant)
                        .eq(WfListenerLogEntity::getId, logId)
        );
        if (oldLog == null) {
            // 监听器执行日志不存在
            throw BusinessException.of(WorkflowErrorCode.LISTENER_LOG_NOT_FOUND);
        }
        if (WorkflowListenerLogStatus.IN_PROGRESS.name().equalsIgnoreCase(oldLog.getStatus())) {
            // 监听器事件（{0}）上次调用结果未确认落盘，已中止自动重调以防重复执行，请人工核实后处理
            throw BusinessException.of(WorkflowErrorCode.LISTENER_EXECUTION_OUTCOME_UNCERTAIN, oldLog.getEventId());
        }
        WfListenerLogEntity inProgressInScope =
                idempotencySupport.findInProgressLogForRetry(safeTenant, oldLog, lockEventIds);
        if (inProgressInScope != null) {
            // 监听器事件（{0}）上次调用结果未确认落盘，已中止自动重调以防重复执行，请人工核实后处理
            throw BusinessException.of(
                    WorkflowErrorCode.LISTENER_EXECUTION_OUTCOME_UNCERTAIN, inProgressInScope.getEventId());
        }
        if (replaySupport.isUsableSucceededLog(oldLog)
                || idempotencySupport.hasAnyUsableSucceededLog(safeTenant, lockEventIds)
                || idempotencySupport.hasSucceededLogInSameExecutionScope(safeTenant, oldLog)) {
            // 该监听器日志已执行成功，无需重复重试
            throw BusinessException.of(WorkflowErrorCode.LISTENER_LOG_ALREADY_SUCCEEDED);
        }
        WorkflowListenerEvent event = replaySupport.resolveEventForRetry(safeTenant, oldLog);
        WorkflowListenerEventSupport.ListenerSpec spec = new WorkflowListenerEventSupport.ListenerSpec(
                true,
                WorkflowListenerEventType.parseOrNull(oldLog.getEventType()),
                WorkflowListenerTargetType.parseOrDefault(oldLog.getTargetType()),
                oldLog.getTargetService(),
                oldLog.getHandlerCode(),
                oldLog.getEndpointCode(),
                WorkflowListenerExecMode.SYNC,
                WorkflowListenerFailurePolicy.IGNORE,
                event.extraParams() != null ? event.extraParams() : Map.of()
        );

        // 先独立事务预写 WAL 状态为 IN_PROGRESS（预写失败直接中止绝不外调），避免外调成功但结果写库失败后再次重试引发重复外调
        oldLog.setRetryCount((oldLog.getRetryCount() != null ? oldLog.getRetryCount() : 0) + 1);
        oldLog.setStatus(WorkflowListenerLogStatus.IN_PROGRESS.name());
        oldLog.setRequestPayload(eventSupport.writeJsonSafe(event));
        oldLog.setResponsePayload("");
        oldLog.setErrorMessage("");
        oldLog.setDurationMs(0L);
        logService.updateInNewTransaction(oldLog);

        long startMs = System.currentTimeMillis();
        WorkflowListenerTargetInvoker.TargetInvocationOutcome outcome =
                targetInvoker.executeTargetWithOutcome(spec, event);
        long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);

        if (outcome.outcomeUncertain()) {
            oldLog.setStatus(WorkflowListenerLogStatus.IN_PROGRESS.name());
            oldLog.setErrorMessage(eventSupport.truncate(outcome.result().message(), 2000));
            oldLog.setDurationMs(durationMs);
            try {
                logService.updateInNewTransaction(oldLog);
            } catch (Exception ex) {
                log.error("更新手工重试超时不确定日志失败（已保留 IN_PROGRESS 预写态）: eventId={}, error={}",
                        oldLog.getEventId(), ex.getMessage());
            }
            // 监听器事件（{0}）上次调用结果未确认落盘，已中止自动重调以防重复执行，请人工核实后处理
            throw BusinessException.of(WorkflowErrorCode.LISTENER_EXECUTION_OUTCOME_UNCERTAIN, oldLog.getEventId());
        }

        WorkflowListenerResult result = outcome.result();
        oldLog.setStatus(result.success()
                ? WorkflowListenerLogStatus.SUCCESS.name()
                : WorkflowListenerLogStatus.FAILED.name());
        oldLog.setResponsePayload(eventSupport.writeJsonSafe(result));
        oldLog.setErrorMessage(result.success()
                ? ""
                : (result.message() != null ? eventSupport.truncate(result.message(), 2000) : "重试失败"));
        oldLog.setDurationMs(durationMs);
        try {
            logService.updateInNewTransaction(oldLog);
        } catch (Exception ex) {
            log.error("手工重试后更新监听日志终态失败（库中保留 IN_PROGRESS 预写态防再次外调）: eventId={}, error={}",
                    oldLog.getEventId(), ex.getMessage());
            // 监听器事件（{0}）上次调用结果未确认落盘，已中止自动重调以防重复执行，请人工核实后处理
            throw BusinessException.of(WorkflowErrorCode.LISTENER_EXECUTION_OUTCOME_UNCERTAIN, oldLog.getEventId());
        }
        return oldLog;
    }

    /**
     * 人工核实对账结果未确认（{@code IN_PROGRESS}）的业务监听器执行记录，打通异常中断或超时后的恢复闭环。
     * <p>
     * <ul>
     *   <li>核实为 {@code SUCCESS}：登记人工确认结果与可选同步回写变量，后续自动续跑将直接命中该成功记录恢复变量并继续推进流程；</li>
     *   <li>核实为 {@code FAILED}：登记未生效结论，解除 {@code IN_PROGRESS} 阻断，允许运维手工重试或自动续跑安全重新外调。</li>
     * </ul>
     *
     * @param tenantId 租户 ID
     * @param logId    监听器执行日志 ID
     * @param request  人工核实对账请求
     * @return 更新后的监听日志实体
     */
    @Transactional(rollbackFor = Exception.class)
    public WfListenerLogEntity reconcileInProgressLog(
            String tenantId,
            UUID logId,
            ListenerLogReconcileRequest request
    ) {
        String safeTenant = (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
        String rawOutcome = (request != null && request.outcome() != null)
                ? request.outcome().trim().toUpperCase(Locale.ROOT)
                : "";
        boolean markSuccess = WorkflowListenerLogStatus.SUCCESS.name().equals(rawOutcome);
        boolean markFailed = WorkflowListenerLogStatus.FAILED.name().equals(rawOutcome);
        if (!markSuccess && !markFailed) {
            // 不支持的监听器对账核实结论：{0}，仅支持 SUCCESS 或 FAILED
            throw BusinessException.of(WorkflowErrorCode.LISTENER_RECONCILE_OUTCOME_UNSUPPORTED, rawOutcome);
        }

        WfListenerLogEntity initialLog = logMapper.selectOne(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, safeTenant)
                        .eq(WfListenerLogEntity::getId, logId)
        );
        if (initialLog == null) {
            // 监听器执行日志不存在
            throw BusinessException.of(WorkflowErrorCode.LISTENER_LOG_NOT_FOUND);
        }
        List<String> lockEventIds = idempotencySupport.resolveRelatedEventIdsForRetry(safeTenant, initialLog);
        idempotencySupport.lockAllEventsInOrder(safeTenant, lockEventIds);

        WfListenerLogEntity currentLog = logMapper.selectOne(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, safeTenant)
                        .eq(WfListenerLogEntity::getId, logId)
        );
        if (currentLog == null) {
            // 监听器执行日志不存在
            throw BusinessException.of(WorkflowErrorCode.LISTENER_LOG_NOT_FOUND);
        }
        assertReconcileInstanceAccess(safeTenant, currentLog);
        if (!WorkflowListenerLogStatus.IN_PROGRESS.name().equalsIgnoreCase(currentLog.getStatus())) {
            // 仅允许对结果未确认（IN_PROGRESS）的监听器日志进行人工核实对账，当前状态={0}
            throw BusinessException.of(WorkflowErrorCode.LISTENER_RECONCILE_STATUS_NOT_ALLOWED, currentLog.getStatus());
        }

        String remark = (request != null && request.remark() != null) ? request.remark().trim() : "";
        if (markSuccess) {
            Map<String, Object> vars = (request != null && request.variables() != null)
                    ? new LinkedHashMap<>(request.variables())
                    : Map.of();
            currentLog.setStatus(WorkflowListenerLogStatus.SUCCESS.name());
            currentLog.setResponsePayload(eventSupport.writeJsonSafe(WorkflowListenerResult.ok(vars)));
            currentLog.setErrorMessage(remark.isEmpty() ? "" : eventSupport.truncate(remark, 2000));
        } else {
            String reason = remark.isEmpty() ? "人工核实外部未生效" : remark;
            currentLog.setStatus(WorkflowListenerLogStatus.FAILED.name());
            currentLog.setResponsePayload(eventSupport.writeJsonSafe(WorkflowListenerResult.fail(reason)));
            currentLog.setErrorMessage(eventSupport.truncate(reason, 2000));
        }
        logService.updateInNewTransaction(currentLog);
        return currentLog;
    }

    /**
     * 异步触发监听器；若当前处于活跃数据库事务中，则延迟至事务提交后启动虚拟线程，防止事务回滚后误触发外部副作用。
     *
     * @param spec  监听器配置
     * @param event 事件负载
     */
    private void dispatchAsyncAfterCommit(
            WorkflowListenerEventSupport.ListenerSpec spec,
            WorkflowListenerEvent event
    ) {
        Runnable task = UserContextHolder.wrap(() -> invokeAndRecord(spec, event, false, false));
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    Thread.ofVirtual().name("wf-listener-async-").start(task);
                }
            });
        } else {
            Thread.ofVirtual().name("wf-listener-async-").start(task);
        }
    }

    /**
     * 校验当前登录用户对目标监听器日志所属流程实例的数据权限范围（防同租户跨部门/跨范围越权对账）。
     *
     * @param tenantId  租户 ID
     * @param logEntity 目标监听器日志实体
     */
    private void assertReconcileInstanceAccess(String tenantId, WfListenerLogEntity logEntity) {
        if (UserContextHolder.get() == null) {
            return;
        }
        if (instanceMapper == null || logEntity.getInstanceId() == null) {
            // 流程实例不存在
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_NOT_FOUND);
        }
        WfInstanceEntity inst = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, tenantId)
                        .eq(WfInstanceEntity::getId, logEntity.getInstanceId())
        );
        if (inst == null) {
            // 流程实例不存在
            throw BusinessException.of(WorkflowErrorCode.INSTANCE_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(inst.getOrgId(), inst.getStarterId());
    }

    /**
     * 执行单个业务监听器目标并将调用请求、响应与耗时以独立事务写入监听审计日志。
     * <p>
     * 当 {@code requireWal} 为 {@code true}（同步且具备确定性执行作用域）时，采用预写意向日志（WAL）：
     * 先在独立事务写入 {@code IN_PROGRESS}，预写失败直接中止不发起外部调用；若发生响应超时等结果不确定异常，
     * 保留 {@code IN_PROGRESS} 并按 fail-closed 抛出不确定异常；调用获得明确结果后再更新为 {@code SUCCESS} / {@code FAILED}，
     * 若更新失败则保留 {@code IN_PROGRESS} 防后续重调。
     *
     * @param spec       监听器规格配置
     * @param event      事件载荷
     * @param sync       是否同步执行
     * @param requireWal 是否启用预写意向日志（WAL）保护
     * @return 监听器执行结果
     */
    private WorkflowListenerResult invokeAndRecord(
            WorkflowListenerEventSupport.ListenerSpec spec,
            WorkflowListenerEvent event,
            boolean sync,
            boolean requireWal
    ) {
        WfListenerLogEntity logEntity = buildInitialLogEntity(spec, event, sync);
        if (requireWal) {
            logEntity.setStatus(WorkflowListenerLogStatus.IN_PROGRESS.name());
            logEntity.setResponsePayload("");
            logEntity.setErrorMessage("");
            logEntity.setDurationMs(0L);
            // 预写 WAL 失败直接向上抛出，绝不发起外部调用
            logService.saveInNewTransaction(logEntity);
        }

        long startMs = System.currentTimeMillis();
        WorkflowListenerTargetInvoker.TargetInvocationOutcome outcome =
                targetInvoker.executeTargetWithOutcome(spec, event);
        long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
        WorkflowListenerResult result = outcome.result();

        if (requireWal && outcome.outcomeUncertain()) {
            logEntity.setStatus(WorkflowListenerLogStatus.IN_PROGRESS.name());
            logEntity.setErrorMessage(eventSupport.truncate(result.message(), 2000));
            logEntity.setDurationMs(durationMs);
            try {
                logService.updateInNewTransaction(logEntity);
            } catch (Exception ex) {
                log.error("更新监听器超时不确定结果日志失败（已保留 IN_PROGRESS 预写态）: eventId={}, error={}",
                        event.eventId(), ex.getMessage());
            }
            // 监听器事件（{0}）上次调用结果未确认落盘，已中止自动重调以防重复执行，请人工核实后处理
            throw BusinessException.of(WorkflowErrorCode.LISTENER_EXECUTION_OUTCOME_UNCERTAIN, event.eventId());
        }

        logEntity.setStatus(result.success()
                ? WorkflowListenerLogStatus.SUCCESS.name()
                : WorkflowListenerLogStatus.FAILED.name());
        logEntity.setResponsePayload(eventSupport.writeJsonSafe(result));
        logEntity.setErrorMessage(result.success() ? "" : eventSupport.truncate(result.message(), 2000));
        logEntity.setDurationMs(durationMs);

        if (requireWal) {
            try {
                logService.updateInNewTransaction(logEntity);
            } catch (Exception ex) {
                log.error("更新工作流业务监听器执行结果日志失败（已保留 IN_PROGRESS 预写态防后续重调）: eventId={}, error={}",
                        event.eventId(), ex.getMessage());
            }
        } else {
            try {
                logService.saveInNewTransaction(logEntity);
            } catch (Exception ex) {
                log.warn("持久化工作流业务监听器执行日志失败: eventId={}, error={}", event.eventId(), ex.getMessage());
            }
        }
        return result;
    }

    /**
     * 构造初始监听器审计日志实体（包含完整非截断的请求载荷）。
     *
     * @param spec  监听器规格配置
     * @param event 事件载荷
     * @param sync  是否同步执行
     * @return 初始日志实体
     */
    private WfListenerLogEntity buildInitialLogEntity(
            WorkflowListenerEventSupport.ListenerSpec spec,
            WorkflowListenerEvent event,
            boolean sync
    ) {
        WfListenerLogEntity logEntity = new WfListenerLogEntity();
        logEntity.setId(UuidV7Util.nextId());
        logEntity.setTenantId(event.tenantId());
        logEntity.setEventId(event.eventId());
        logEntity.setInstanceId(UUID.fromString(event.instanceId()));
        logEntity.setNodeId(event.nodeId());
        logEntity.setNodeName(event.nodeName());
        logEntity.setEventType(event.eventType());
        logEntity.setTargetType(spec.targetType().name());
        logEntity.setTargetService(spec.targetService() != null ? spec.targetService() : "");
        logEntity.setHandlerCode(spec.handlerCode() != null ? spec.handlerCode() : "");
        logEntity.setEndpointCode(spec.endpointCode() != null ? spec.endpointCode() : "");
        logEntity.setExecMode(sync ? WorkflowListenerExecMode.SYNC.name() : WorkflowListenerExecMode.ASYNC.name());
        logEntity.setFailurePolicy(spec.failurePolicy().name());
        // request_payload / response_payload 在数据库中均为 TEXT 列，保留完整 JSON 避免截断破坏结构导致重试丢失回写变量
        logEntity.setRequestPayload(eventSupport.writeJsonSafe(event));
        logEntity.setRetryCount(0);
        return logEntity;
    }
}
