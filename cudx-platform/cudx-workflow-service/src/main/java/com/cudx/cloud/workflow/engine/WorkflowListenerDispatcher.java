package com.cudx.cloud.workflow.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerExecMode;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerFailurePolicy;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerTargetType;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerHandlerMeta;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerMetadataPostProcessor;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowListenerLogStatus;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfListenerLogMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.service.impl.WorkflowBusinessWritebackHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.EOFException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

/**
 * 工作流节点与任务业务监听器统一调度引擎。
 * <p>
 * 支持两类联动目标：
 * 1. {@code SERVICE}：平台内部业务微服务（基于服务发现直连 {@code /api/v1/workflow-listener/invoke}）；
 * 2. {@code INTEGRATION}：外部接口集成中心（调用已登记的 REST / SOAP 1.1 / SOAP 1.2 接口）。
 * 支持同步阻塞（含业务阻断与变量回写）、异步非阻塞以及失败日志独立事务落库与手动重试。
 */
@Slf4j
@Component
public class WorkflowListenerDispatcher {

    private final RestClient.Builder loadBalancedRestClientBuilder;
    private final DiscoveryClient discoveryClient;
    private final IntegrationClient integrationClient;
    private final WfListenerLogMapper logMapper;
    private final WorkflowListenerLogService logService;
    private final ObjectMapper objectMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionVersionMapper definitionVersionMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfControlledActionMapper controlledActionMapper;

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
        this.loadBalancedRestClientBuilder = loadBalancedRestClientBuilder;
        this.discoveryClient = discoveryClient;
        this.integrationClient = integrationClient;
        this.logMapper = logMapper;
        this.logService = logService;
        this.objectMapper = objectMapper;
        this.instanceMapper = instanceMapper;
        this.definitionVersionMapper = definitionVersionMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.controlledActionMapper = controlledActionMapper;
    }

    /**
     * 触发监听器的上下文参数。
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
     * 节点上解析出的单条业务监听器配置规格。
     *
     * @param enabled       是否启用
     * @param eventType     监听事件类型
     * @param targetType    调用目标类型（内部微服务或外部集成接口）
     * @param targetService 目标微服务名
     * @param handlerCode   内部服务处理器编码
     * @param endpointCode  外部集成接口编码
     * @param execMode      执行模式（SYNC / ASYNC）
     * @param failurePolicy 失败策略（BLOCK / IGNORE）
     * @param extraParams   静态扩展参数
     */
    private record ListenerSpec(
            boolean enabled,
            WorkflowListenerEventType eventType,
            WorkflowListenerTargetType targetType,
            String targetService,
            String handlerCode,
            String endpointCode,
            WorkflowListenerExecMode execMode,
            WorkflowListenerFailurePolicy failurePolicy,
            Map<String, Object> extraParams
    ) {}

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
        List<ListenerSpec> specs = extractListeners(ctx.node(), ctx.eventType());
        if (specs.isEmpty()) {
            return Map.of();
        }

        Map<String, Object> formData = readJsonMap(ctx.instance().getFormData());
        Map<String, Object> varsSnapshot = ctx.variables() != null
                ? new LinkedHashMap<>(ctx.variables())
                : readJsonMap(ctx.instance().getVariables());
        Map<String, Object> writeBackVariables = new LinkedHashMap<>();

        String safeTenant = (ctx.instance().getTenantId() != null && !ctx.instance().getTenantId().isBlank())
                ? ctx.instance().getTenantId()
                : TenantConstants.DEFAULT_TENANT;
        boolean hasDeterministicScope = ctx.executionKey() != null && !ctx.executionKey().isBlank();

        EventDataSnapshot dataSnapshot = new EventDataSnapshot(formData, varsSnapshot);

        for (int specIndex = 0; specIndex < specs.size(); specIndex++) {
            ListenerSpec spec = specs.get(specIndex);
            String inputDigest = computeInputDigest(formData, varsSnapshot, ctx.comment());
            String eventId = resolveEventId(ctx, spec, specIndex, inputDigest);
            if (spec.execMode() == WorkflowListenerExecMode.ASYNC) {
                WorkflowListenerEvent event = buildEvent(eventId, ctx, spec, dataSnapshot);
                dispatchAsyncAfterCommit(spec, event);
            } else {
                // 若具备确定性执行作用域，按固定序对三段新指纹/上一版两段指纹/最早无指纹 eventId 获取事务级排他锁；
                // 优先检查同执行作用域同监听器槽位是否存在未确认 IN_PROGRESS 日志（防止改回旧输入绕过未核实调用），
                // 确认无未确认调用后再查询可复用的 SUCCESS 日志
                if (hasDeterministicScope) {
                    String legacyFormCommentDigest = computeLegacyFormCommentDigest(formData, ctx.comment());
                    String legacyFormCommentEventId = resolveEventId(ctx, spec, specIndex, legacyFormCommentDigest);
                    String legacyEventId = resolveEventId(ctx, spec, specIndex, "");
                    List<String> candidateEventIds = List.of(eventId, legacyFormCommentEventId, legacyEventId);
                    lockAllEventsInOrder(safeTenant, candidateEventIds);
                    WfListenerLogEntity inProgressLog = findInProgressListenerLog(
                            new DispatchInProgressProbe(safeTenant, candidateEventIds, ctx, spec, specIndex));
                    if (inProgressLog != null) {
                        // 监听器事件（{0}）上次调用结果未确认落盘，已中止自动重调以防重复执行，请人工核实后处理
                        throw BusinessException.of(
                                WorkflowErrorCode.LISTENER_EXECUTION_OUTCOME_UNCERTAIN, inProgressLog.getEventId());
                    }
                    WfListenerLogEntity succeededLog = findReusableSucceededLog(
                            new LegacyLogLookup(
                                    safeTenant, eventId, legacyFormCommentEventId, legacyEventId,
                                    inputDigest, ctx.eventType()));
                    if (succeededLog != null) {
                        Map<String, Object> cachedVars = extractResultVariables(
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
                WorkflowListenerEvent event = buildEvent(eventId, ctx, spec, dataSnapshot);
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
     * 异步触发监听器；若当前处于活跃数据库事务中，则延迟至事务提交后启动虚拟线程，防止事务回滚后误触发外部副作用。
     *
     * @param spec  监听器配置
     * @param event 事件负载
     */
    private void dispatchAsyncAfterCommit(ListenerSpec spec, WorkflowListenerEvent event) {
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
     * 获取当前注册中心中已接入工作流监听器 SDK 的业务微服务名称列表。
     *
     * @return 排序后的微服务名列表
     */
    public List<String> listRegisteredServices() {
        try {
            return discoveryClient.getServices().stream()
                    .filter(s -> s != null && !s.isBlank() && !"cudx-gateway".equalsIgnoreCase(s))
                    .filter(this::hasWorkflowListenerInstance)
                    .sorted()
                    .toList();
        } catch (Exception ex) {
            log.warn("从服务发现中心获取注册服务列表失败: {}", ex.getMessage());
            return List.of();
        }
    }

    /**
     * 拉取目标微服务中通过 {@code @WorkflowListener} 注册的监听器元数据列表（未接入的服务直接返回空列表，不发起无效探测）。
     *
     * @param serviceName 目标微服务名
     * @return 监听器元数据列表
     */
    public List<WorkflowListenerHandlerMeta> listServiceHandlers(String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            return List.of();
        }
        String normalizedService = serviceName.trim();
        if (!hasWorkflowListenerInstance(normalizedService)) {
            log.debug("微服务未声明工作流监听器能力元数据，跳过处理器元数据拉取: service={}",
                    normalizedService);
            return List.of();
        }
        try {
            RestClient client = loadBalancedRestClientBuilder.clone()
                    .baseUrl("http://" + normalizedService)
                    .build();
            R<List<WorkflowListenerHandlerMeta>> resp = client.get()
                    .uri("/api/v1/workflow-listener/handlers")
                    .retrieve()
                    .body(new ParameterizedTypeReference<R<List<WorkflowListenerHandlerMeta>>>() {});
            return (resp != null && resp.data() != null) ? resp.data() : List.of();
        } catch (Exception ex) {
            log.debug("微服务未暴露工作流监听器处理器端点或当前不可达: service={}, error={}",
                    normalizedService, ex.getMessage());
            return List.of();
        }
    }

    /**
     * 判断目标微服务是否存在已通过服务发现元数据声明支持工作流监听器的健康实例。
     *
     * @param serviceName 目标微服务名
     * @return {@code true} 表示支持 {@code /api/v1/workflow-listener/**}
     */
    private boolean hasWorkflowListenerInstance(String serviceName) {
        try {
            List<ServiceInstance> instances = discoveryClient.getInstances(serviceName);
            if (instances == null || instances.isEmpty()) {
                return false;
            }
            return instances.stream().anyMatch(this::isWorkflowListenerInstance);
        } catch (Exception ex) {
            log.debug("读取微服务实例发现元数据失败: service={}, error={}", serviceName, ex.getMessage());
            return false;
        }
    }

    /**
     * 判断服务实例是否通过注册元数据声明已启用工作流业务监听器端点。
     *
     * @param instance 服务实例
     * @return {@code true} 表示支持 {@code /api/v1/workflow-listener/**}
     */
    private boolean isWorkflowListenerInstance(ServiceInstance instance) {
        Map<String, String> metadata = instance.getMetadata();
        if (metadata == null || metadata.isEmpty()) {
            return false;
        }
        return "true".equalsIgnoreCase(metadata.get(WorkflowListenerMetadataPostProcessor.LISTENER_METADATA_KEY));
    }

    /**
     * 拉取外部接口集成中心中所有启用状态的 REST / SOAP 接口摘要列表。
     *
     * @param tenantId 租户 ID
     * @return 外部接口摘要列表
     */
    public List<IntegrationEndpointSummary> listIntegrationEndpoints(String tenantId) {
        try {
            R<List<IntegrationEndpointSummary>> resp = integrationClient.listEnabledEndpoints(
                    tenantId != null && !tenantId.isBlank() ? tenantId : TenantConstants.DEFAULT_TENANT);
            return (resp != null && resp.data() != null) ? resp.data() : List.of();
        } catch (Exception ex) {
            log.warn("查询外部接口集成中心已启用接口列表失败: {}", ex.getMessage());
            return List.of();
        }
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
        List<String> lockEventIds = resolveRelatedEventIdsForRetry(safeTenant, initialLog);
        lockAllEventsInOrder(safeTenant, lockEventIds);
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
        WfListenerLogEntity inProgressInScope = findInProgressLogForRetry(safeTenant, oldLog, lockEventIds);
        if (inProgressInScope != null) {
            // 监听器事件（{0}）上次调用结果未确认落盘，已中止自动重调以防重复执行，请人工核实后处理
            throw BusinessException.of(
                    WorkflowErrorCode.LISTENER_EXECUTION_OUTCOME_UNCERTAIN, inProgressInScope.getEventId());
        }
        if (isUsableSucceededLog(oldLog)
                || hasAnyUsableSucceededLog(safeTenant, lockEventIds)
                || hasSucceededLogInSameExecutionScope(safeTenant, oldLog)) {
            // 该监听器日志已执行成功，无需重复重试
            throw BusinessException.of(WorkflowErrorCode.LISTENER_LOG_ALREADY_SUCCEEDED);
        }
        WorkflowListenerEvent event = resolveEventForRetry(safeTenant, oldLog);
        ListenerSpec spec = new ListenerSpec(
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
        oldLog.setRequestPayload(writeJsonSafe(event));
        oldLog.setResponsePayload("");
        oldLog.setErrorMessage("");
        oldLog.setDurationMs(0L);
        logService.updateInNewTransaction(oldLog);

        long startMs = System.currentTimeMillis();
        TargetInvocationOutcome outcome = executeTargetWithOutcome(spec, event);
        long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);

        if (outcome.outcomeUncertain()) {
            oldLog.setStatus(WorkflowListenerLogStatus.IN_PROGRESS.name());
            oldLog.setErrorMessage(truncate(outcome.result().message(), 2000));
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
        oldLog.setResponsePayload(writeJsonSafe(result));
        oldLog.setErrorMessage(result.success() ? "" : (result.message() != null ? truncate(result.message(), 2000) : "重试失败"));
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
        String rawOutcome = (request != null && request.outcome() != null) ? request.outcome().trim().toUpperCase(Locale.ROOT) : "";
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
        List<String> lockEventIds = resolveRelatedEventIdsForRetry(safeTenant, initialLog);
        lockAllEventsInOrder(safeTenant, lockEventIds);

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
            currentLog.setResponsePayload(writeJsonSafe(WorkflowListenerResult.ok(vars)));
            currentLog.setErrorMessage(remark.isEmpty() ? "" : truncate(remark, 2000));
        } else {
            String reason = remark.isEmpty() ? "人工核实外部未生效" : remark;
            currentLog.setStatus(WorkflowListenerLogStatus.FAILED.name());
            currentLog.setResponsePayload(writeJsonSafe(WorkflowListenerResult.fail(reason)));
            currentLog.setErrorMessage(truncate(reason, 2000));
        }
        logService.updateInNewTransaction(currentLog);
        return currentLog;
    }

    /**
     * 校验当前登录用户对目标监听器日志所属流程实例的数据权限范围（防同租户跨部门/跨范围越权对账）。
     *
     * @param tenantId 租户 ID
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
            ListenerSpec spec,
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
        TargetInvocationOutcome outcome = executeTargetWithOutcome(spec, event);
        long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
        WorkflowListenerResult result = outcome.result();

        if (requireWal && outcome.outcomeUncertain()) {
            logEntity.setStatus(WorkflowListenerLogStatus.IN_PROGRESS.name());
            logEntity.setErrorMessage(truncate(result.message(), 2000));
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
        logEntity.setResponsePayload(writeJsonSafe(result));
        logEntity.setErrorMessage(result.success() ? "" : truncate(result.message(), 2000));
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
    private WfListenerLogEntity buildInitialLogEntity(ListenerSpec spec, WorkflowListenerEvent event, boolean sync) {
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
        logEntity.setRequestPayload(writeJsonSafe(event));
        logEntity.setRetryCount(0);
        return logEntity;
    }

    /**
     * 目标监听器调用结果包装（区分确定失败与响应超时等结果不确定态）。
     *
     * @param result           业务监听执行结果
     * @param outcomeUncertain 是否属于外部可能已执行但未收到明确响应的不确定状态
     */
    private record TargetInvocationOutcome(WorkflowListenerResult result, boolean outcomeUncertain) {}

    /**
     * 按监听器目标类型路由至内部微服务或外部集成接口执行调用，并标注结果是否处于不确定态。
     *
     * @param spec  监听器规格配置
     * @param event 事件载荷
     * @return 目标调用结果与确定性标记
     */
    private TargetInvocationOutcome executeTargetWithOutcome(ListenerSpec spec, WorkflowListenerEvent event) {
        if (spec.targetType() == WorkflowListenerTargetType.INTEGRATION) {
            return executeIntegrationEndpoint(spec, event);
        }
        return executeInternalService(spec, event);
    }

    /**
     * 调用平台内部微服务的 {@code /api/v1/workflow-listener/invoke} 端点执行业务监听逻辑。
     *
     * @param spec  监听器规格配置
     * @param event 事件载荷
     * @return 监听器执行结果及结果确定性标记
     */
    private TargetInvocationOutcome executeInternalService(ListenerSpec spec, WorkflowListenerEvent event) {
        if (spec.targetService() == null || spec.targetService().isBlank()
                || spec.handlerCode() == null || spec.handlerCode().isBlank()) {
            return new TargetInvocationOutcome(
                    WorkflowListenerResult.fail("内部服务监听配置不完整（缺少目标服务或处理器编码）"), false);
        }
        try {
            RestClient client = loadBalancedRestClientBuilder.clone()
                    .baseUrl("http://" + spec.targetService().trim())
                    .build();
            R<WorkflowListenerResult> resp = client.post()
                    .uri(uriBuilder -> uriBuilder
                            .path("/api/v1/workflow-listener/invoke")
                            .queryParam("handlerCode", spec.handlerCode().trim())
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(event)
                    .retrieve()
                    .body(new ParameterizedTypeReference<R<WorkflowListenerResult>>() {});
            if (resp == null) {
                return new TargetInvocationOutcome(WorkflowListenerResult.fail("目标服务返回空响应"), true);
            }
            if (resp.code() != 200 && resp.code() != 0) {
                boolean uncertain = resp.code() == 502 || resp.code() == 504;
                return new TargetInvocationOutcome(
                        WorkflowListenerResult.fail(resp.message() != null ? resp.message() : "目标服务返回错误码 " + resp.code()),
                        uncertain);
            }
            return new TargetInvocationOutcome(resp.data() != null ? resp.data() : WorkflowListenerResult.ok(), false);
        } catch (Exception ex) {
            boolean uncertain = isUncertainTransportException(ex);
            log.warn("调用内部微服务业务监听器失败: service={}, handler={}, uncertain={}, error={}",
                    spec.targetService(), spec.handlerCode(), uncertain, ex.getMessage());
            return new TargetInvocationOutcome(
                    WorkflowListenerResult.fail("调用内部服务[" + spec.targetService() + "]失败：" + ex.getMessage()),
                    uncertain);
        }
    }

    /**
     * 调用外部接口集成中心已登记的 REST / SOAP 接口执行业务监听逻辑。
     *
     * @param spec  监听器规格配置
     * @param event 事件载荷
     * @return 监听器执行结果及结果确定性标记
     */
    private TargetInvocationOutcome executeIntegrationEndpoint(ListenerSpec spec, WorkflowListenerEvent event) {
        if (spec.endpointCode() == null || spec.endpointCode().isBlank()) {
            return new TargetInvocationOutcome(
                    WorkflowListenerResult.fail("外部接口监听配置不完整（缺少外部接口编码）"), false);
        }
        try {
            Map<String, Object> params = new LinkedHashMap<>();
            if (event.formData() != null) {
                params.putAll(event.formData());
            }
            if (event.extraParams() != null) {
                params.putAll(event.extraParams());
            }
            // 最后写入全部系统权威字段与命名空间，严禁用户表单（formData）或静态扩展参数覆盖/伪造系统语义键
            String normalizedEndpoint = spec.endpointCode().trim();
            params.put("formData", event.formData() != null ? event.formData() : Map.of());
            params.put("variables", event.variables() != null ? event.variables() : Map.of());
            params.put("tenantId", event.tenantId());
            params.put("orgId", event.orgId());
            params.put("endpointCode", normalizedEndpoint);
            params.put("callerModule", IntegrationCallerModule.WORKFLOW.name());
            params.put("callerRefId", event.instanceId());
            params.put("eventId", event.eventId());
            params.put("eventType", event.eventType());
            params.put("instanceId", event.instanceId());
            params.put("bizKey", event.bizKey());
            params.put("flowCode", event.flowCode());
            params.put("flowName", event.flowName());
            params.put("nodeId", event.nodeId());
            params.put("nodeName", event.nodeName());
            params.put("nodeType", event.nodeType());
            params.put("taskId", event.taskId());
            params.put("operatorId", event.operatorId());
            params.put("operatorName", event.operatorName());
            params.put("comment", event.comment());

            IntegrationInvokeRequest invokeReq = new IntegrationInvokeRequest(
                    event.tenantId(),
                    normalizedEndpoint,
                    IntegrationCallerModule.WORKFLOW.name(),
                    event.instanceId(),
                    params,
                    Map.of()
            );
            R<IntegrationInvokeResponse> resp = integrationClient.invoke(invokeReq);
            if (resp == null || resp.data() == null) {
                return new TargetInvocationOutcome(WorkflowListenerResult.fail("外部接口集成中心未返回响应数据"), true);
            }
            IntegrationInvokeResponse data = resp.data();
            if (!data.success()) {
                boolean uncertain = isUncertainIntegrationResponse(data);
                return new TargetInvocationOutcome(
                        WorkflowListenerResult.fail(
                                data.errorMessage() != null && !data.errorMessage().isBlank()
                                        ? data.errorMessage()
                                        : "外部接口调用失败（HTTP " + data.statusCode() + "）"
                        ),
                        uncertain
                );
            }
            return new TargetInvocationOutcome(WorkflowListenerResult.ok(data.extractedData()), false);
        } catch (Exception ex) {
            boolean uncertain = isUncertainTransportException(ex);
            log.warn("调用外部接口集成业务监听器失败: endpoint={}, uncertain={}, error={}",
                    spec.endpointCode(), uncertain, ex.getMessage());
            return new TargetInvocationOutcome(
                    WorkflowListenerResult.fail("调用外部接口[" + spec.endpointCode() + "]失败：" + ex.getMessage()),
                    uncertain);
        }
    }

    /**
     * 判断底层传输异常是否属于“请求可能已到达外部但未收到明确响应”的不确定结果。
     * <p>
     * 明确的建连失败（{@link ConnectException} / {@link UnknownHostException} / {@link NoRouteToHostException}）
     * 属于确定失败，可安全重试；读超时、网关超时（504）或连接中途断开属于结果不确定，必须保持 {@code IN_PROGRESS}。
     *
     * @param ex 捕获到的异常
     * @return 结果不确定返回 true，确定失败返回 false
     */
    private boolean isUncertainTransportException(Throwable ex) {
        Throwable cur = ex;
        boolean hasResourceAccess = false;
        while (cur != null) {
            if (cur instanceof ConnectException
                    || cur instanceof UnknownHostException
                    || cur instanceof NoRouteToHostException) {
                return false;
            }
            if (cur instanceof SocketTimeoutException
                    || cur instanceof HttpTimeoutException
                    || cur instanceof TimeoutException
                    || cur instanceof EOFException) {
                return true;
            }
            if (cur instanceof HttpStatusCodeException statusEx) {
                int code = statusEx.getStatusCode().value();
                return code == 502 || code == 504;
            }
            if (cur instanceof ResourceAccessException) {
                hasResourceAccess = true;
            }
            cur = cur.getCause();
        }
        return hasResourceAccess;
    }

    /**
     * 判断集成中心返回的失败响应是否属于响应超时、网关 502/504 等结果不确定态。
     *
     * @param data 集成中心调用响应
     * @return 结果不确定返回 true
     */
    private boolean isUncertainIntegrationResponse(IntegrationInvokeResponse data) {
        if (data == null) {
            return true;
        }
        if (data.statusCode() == 502 || data.statusCode() == 504) {
            return true;
        }
        String msg = data.errorMessage() != null ? data.errorMessage().toLowerCase(Locale.ROOT) : "";
        if (msg.contains("connection refused") || msg.contains("unknown host") || msg.contains("no route to host")
                || msg.contains("连接被拒绝") || msg.contains("目标地址不可达")) {
            return false;
        }
        if (data.statusCode() <= 0) {
            return msg.contains("timeout") || msg.contains("timed out") || msg.contains("超时")
                    || msg.contains("结果待核实") || msg.contains("通信异常")
                    || msg.contains("eof") || msg.contains("connection reset");
        }
        return false;
    }

    /**
     * 从节点配置中提取已启用且匹配目标事件类型的业务监听器规格列表。
     *
     * @param node        流程图节点
     * @param targetEvent 目标事件类型
     * @return 匹配的监听器规格列表
     */
    @SuppressWarnings("unchecked")
    private List<ListenerSpec> extractListeners(WorkflowGraph.WorkflowNode node, WorkflowListenerEventType targetEvent) {
        Object raw = node.safeConfig().get("listeners");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<ListenerSpec> matched = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            Object enabledObj = map.get("enabled");
            boolean enabled = enabledObj == null || Boolean.TRUE.equals(enabledObj) || "true".equalsIgnoreCase(String.valueOf(enabledObj));
            if (!enabled) {
                continue;
            }
            WorkflowListenerEventType evType = WorkflowListenerEventType.parseOrNull(asString(map.get("eventType")));
            if (evType != targetEvent) {
                continue;
            }
            Map<String, Object> extraParams = parseExtraParams(map.get("extraParams"));
            matched.add(new ListenerSpec(
                    true,
                    evType,
                    WorkflowListenerTargetType.parseOrDefault(asString(map.get("targetType"))),
                    asString(map.get("targetService")),
                    asString(map.get("handlerCode")),
                    asString(map.get("endpointCode")),
                    WorkflowListenerExecMode.parseOrDefault(asString(map.get("execMode"))),
                    WorkflowListenerFailurePolicy.parseOrDefault(asString(map.get("failurePolicy"))),
                    extraParams
            ));
        }
        return matched;
    }

    /**
     * 基于确定性执行作用域与输入指纹计算稳定幂等 {@code eventId}；无作用域时退化为随机 UUIDv7。
     * <p>
     * 纳入规范化表单与审批意见指纹后，原样重试将命中同一 {@code eventId} 防重放，
     * 而修改表单或意见后重提同一待办将生成全新 {@code eventId}，避免复用旧输入的校验结果或被外部系统幂等表误吞。
     *
     * @param ctx         监听器触发上下文
     * @param spec        监听器规格配置
     * @param specIndex   监听器在节点配置中的声明序号
     * @param inputDigest 本次触发的规范化输入指纹（表单 + 审批意见）
     * @return 唯一事件 ID 字符串
     */
    private String resolveEventId(
            ListenerTriggerContext ctx,
            ListenerSpec spec,
            int specIndex,
            String inputDigest
    ) {
        if (ctx.executionKey() == null || ctx.executionKey().isBlank()) {
            return UuidV7Util.nextId().toString();
        }
        WfInstanceEntity inst = ctx.instance();
        String tenantId = inst.getTenantId() != null && !inst.getTenantId().isBlank()
                ? inst.getTenantId()
                : TenantConstants.DEFAULT_TENANT;
        return computeDeterministicEventId(
                new DeterministicEventScope(tenantId, inst.getId(), ctx.node().id(), ctx.executionKey().trim(), inputDigest),
                ctx.eventType(),
                spec,
                specIndex
        );
    }

    /**
     * 确定性监听器事件 ID 的计算作用域（租户 + 实例 + 节点 + 执行作用域键 + 可选输入指纹）。
     *
     * @param tenantId     租户 ID
     * @param instanceId   流程实例 ID
     * @param nodeId       节点 ID
     * @param executionKey 节点执行 ID 或任务 ID
     * @param inputDigest  规范化输入指纹（为空时按历史 10 段格式计算，用于向后兼容存量日志）
     */
    private record DeterministicEventScope(
            String tenantId,
            UUID instanceId,
            String nodeId,
            String executionKey,
            String inputDigest
    ) {}

    /**
     * 基于作用域、事件类型、监听器目标及声明序号计算稳定的确定性 UUIDv3 事件标识。
     *
     * @param scope     确定性作用域
     * @param eventType 监听事件类型
     * @param spec      监听器规格
     * @param specIndex 监听器在节点配置中的序号
     * @return 确定性事件 ID 字符串
     */
    private String computeDeterministicEventId(
            DeterministicEventScope scope,
            WorkflowListenerEventType eventType,
            ListenerSpec spec,
            int specIndex
    ) {
        String baseSeed = String.join("|",
                scope.tenantId(),
                scope.instanceId() != null ? scope.instanceId().toString() : "",
                scope.nodeId() != null ? scope.nodeId() : "",
                scope.executionKey(),
                eventType.name(),
                spec.targetType().name(),
                spec.targetService() != null ? spec.targetService() : "",
                spec.handlerCode() != null ? spec.handlerCode() : "",
                spec.endpointCode() != null ? spec.endpointCode() : "",
                String.valueOf(specIndex));
        String seed = (scope.inputDigest() != null && !scope.inputDigest().isBlank())
                ? baseSeed + "|" + scope.inputDigest()
                : baseSeed;
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * 对本次监听器触发的表单数据、去噪后的流程变量与审批意见计算 SHA-256 指纹。
     * <p>
     * 流程变量在摘要前会剥离 {@code writebackAt} 等非业务语义时间戳，防止受控动作回写重试误判输入变化，
     * 同时保证并行分支更新额度/余额等业务变量时能即时生成全新 {@code eventId} 重新校验。
     *
     * @param formData  流程表单数据
     * @param variables 当前流程变量快照
     * @param comment   审批意见（可为空）
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    private String computeInputDigest(
            Map<String, Object> formData,
            Map<String, Object> variables,
            String comment
    ) {
        Object canonicalForm = canonicalizeForDigest(formData != null ? formData : Map.of(), false);
        Object canonicalVars = canonicalizeForDigest(variables != null ? variables : Map.of(), true);
        String canonicalFormJson = writeJsonSafe(canonicalForm);
        String canonicalVarsJson = writeJsonSafe(canonicalVars);
        String safeComment = comment != null ? comment : "";
        String payload = canonicalFormJson + "\n" + canonicalVarsJson + "\n" + safeComment;
        return sha256Hex(payload);
    }

    /**
     * 计算过渡期旧两段输入指纹（仅表单 + 审批意见，用于兼容旧日志反查）。
     *
     * @param formData 流程表单数据
     * @param comment  审批意见
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    private String computeLegacyFormCommentDigest(Map<String, Object> formData, String comment) {
        Object canonicalForm = canonicalizeForDigest(formData != null ? formData : Map.of(), false);
        String canonicalJson = writeJsonSafe(canonicalForm);
        String safeComment = comment != null ? comment : "";
        return sha256Hex(canonicalJson + "\n" + safeComment);
    }

    /**
     * 计算 UTF-8 文本的 SHA-256 十六进制摘要。
     *
     * @param payload 待摘要文本
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    private String sha256Hex(String payload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    /**
     * 递归规范化待摘要对象：Map 按键字典序排序，List 保持元素顺序并递归规范化，消除 JSON 键序差异；
     * 可选剥离 {@code writebackAt} 等易变时间戳字段。
     *
     * @param value         待规范化对象
     * @param stripVolatile 是否剥离非业务语义时间戳字段
     * @return 规范化后的对象
     */
    private Object canonicalizeForDigest(Object value, boolean stripVolatile) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String key = String.valueOf(entry.getKey());
                if (stripVolatile && "writebackAt".equals(key)) {
                    continue;
                }
                sorted.put(key, canonicalizeForDigest(entry.getValue(), stripVolatile));
            }
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> normalized = new ArrayList<>(list.size());
            for (Object item : list) {
                normalized.add(canonicalizeForDigest(item, stripVolatile));
            }
            return normalized;
        }
        return value;
    }

    /**
     * 对指定 {@code (tenantId, eventId)} 加事务级排他咨询锁。
     *
     * @param tenantId 租户 ID
     * @param eventId  事件 ID
     */
    private void lockEventIfAvailable(String tenantId, String eventId) {
        if (logMapper != null && eventId != null && !eventId.isBlank()) {
            logMapper.lockEventExclusive(tenantId, eventId);
        }
    }

    /**
     * 按固定字典序对多个事件 ID 去重后依次加事务级排他咨询锁，防止并发重试间产生死锁。
     *
     * @param tenantId 租户 ID
     * @param eventIds 待加锁的事件 ID 列表
     */
    private void lockAllEventsInOrder(String tenantId, List<String> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) {
            return;
        }
        List<String> sorted = eventIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .sorted()
                .toList();
        for (String id : sorted) {
            lockEventIfAvailable(tenantId, id);
        }
    }

    /**
     * 自动续跑查询可复用成功日志的参数封装（兼容三段新指纹、上一版两段指纹与最早无指纹格式）。
     *
     * @param tenantId                 租户 ID
     * @param eventId                  含表单+变量+意见三段输入指纹的新格式事件 ID
     * @param legacyFormCommentEventId 含表单+意见两段输入指纹的上一版事件 ID
     * @param legacyEventId            不含输入指纹的最早旧格式事件 ID
     * @param inputDigest              本次触发的规范化三段输入指纹
     * @param eventType                监听事件类型
     */
    private record LegacyLogLookup(
            String tenantId,
            String eventId,
            String legacyFormCommentEventId,
            String legacyEventId,
            String inputDigest,
            WorkflowListenerEventType eventType
    ) {}

    /**
     * 自动续跑检查同执行作用域未确认 {@code IN_PROGRESS} 日志的参数封装。
     *
     * @param tenantId          租户 ID
     * @param candidateEventIds 候选新/旧格式事件 ID 列表
     * @param ctx               当前监听器触发上下文
     * @param spec              当前监听器规格配置
     * @param specIndex         当前监听器在节点配置中的下标
     */
    private record DispatchInProgressProbe(
            String tenantId,
            List<String> candidateEventIds,
            ListenerTriggerContext ctx,
            ListenerSpec spec,
            int specIndex
    ) {}

    /**
     * 查询可安全复用的成功监听日志：优先匹配当前三段指纹 {@code eventId}，未命中时依次兼容查询
     * 上一版两段指纹 {@code legacyFormCommentEventId} 与最早无指纹 {@code legacyEventId}，
     * 并严格校验完整三段输入指纹一致性，防止旧版截断丢失变量或输入变化后误复用过期校验。
     *
     * @param lookup 查询上下文参数
     * @return 可复用（或需按 fail-closed 阻断）的成功日志，未命中或输入已变更时返回 null
     */
    private WfListenerLogEntity findReusableSucceededLog(LegacyLogLookup lookup) {
        WfListenerLogEntity exact = findSucceededListenerLog(lookup.tenantId(), lookup.eventId());
        if (exact != null) {
            return exact;
        }
        WfListenerLogEntity legacyTwoPart = checkLegacySucceededLog(lookup, lookup.legacyFormCommentEventId());
        if (legacyTwoPart != null) {
            return legacyTwoPart;
        }
        return checkLegacySucceededLog(lookup, lookup.legacyEventId());
    }

    /**
     * 校验指定旧格式事件 ID 下的成功日志是否可安全复用。
     * <p>
     * 若旧日志 {@code requestPayload} 可完整反序列化，必须与当前完整三段输入指纹（表单 + 变量 + 意见）一致才允许复用；
     * 若旧日志 {@code requestPayload} 因旧版截断无法反序列化：
     * 1) 响应载荷同样损坏时返回该记录交由上层按 fail-closed 阻断；
     * 2) {@code NODE_COMPLETE} 事后完成通知允许继续兼容复用；
     * 3) 其他事件（如审批前校验）因截断丢失 {@code variables} 无法证明输入未变，直接返回 null 重新校验。
     *
     * @param lookup          查询上下文参数
     * @param candidateLegacy 待核查的旧格式事件 ID
     * @return 可复用或需阻断的旧成功日志，不可复用时返回 null
     */
    private WfListenerLogEntity checkLegacySucceededLog(LegacyLogLookup lookup, String candidateLegacy) {
        if (candidateLegacy == null || candidateLegacy.isBlank()
                || candidateLegacy.equals(lookup.eventId())) {
            return null;
        }
        WfListenerLogEntity legacy = findSucceededListenerLog(lookup.tenantId(), candidateLegacy);
        if (legacy == null) {
            return null;
        }
        try {
            WorkflowListenerEvent legacyEvent = objectMapper.readValue(
                    legacy.getRequestPayload(), WorkflowListenerEvent.class);
            String legacyDigest = computeInputDigest(
                    legacyEvent.formData(), legacyEvent.variables(), legacyEvent.comment());
            return Objects.equals(lookup.inputDigest(), legacyDigest) ? legacy : null;
        } catch (Exception ex) {
            if (!isResponsePayloadParsable(legacy.getResponsePayload())) {
                return legacy;
            }
            if (lookup.eventType() == WorkflowListenerEventType.NODE_COMPLETE) {
                return legacy;
            }
            return null;
        }
    }

    /**
     * 查询候选事件 ID 及同执行作用域同监听器槽位下是否存在未落盘结果的 {@code IN_PROGRESS} 预写日志，
     * 防止另一分支更新变量或修改表单导致生成新 {@code eventId} 时绕过未确认旧调用的 fail-closed 阻断。
     *
     * @param probe 自动续跑未确认日志查询参数
     * @return 命中的预写态日志，不存在时返回 null
     */
    private WfListenerLogEntity findInProgressListenerLog(DispatchInProgressProbe probe) {
        if (logMapper == null || probe == null) {
            return null;
        }
        List<String> ids = probe.candidateEventIds() != null
                ? probe.candidateEventIds().stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList()
                : List.of();
        if (!ids.isEmpty()) {
            List<WfListenerLogEntity> byIds = logMapper.selectList(
                    new LambdaQueryWrapper<WfListenerLogEntity>()
                            .eq(WfListenerLogEntity::getTenantId, probe.tenantId())
                            .in(WfListenerLogEntity::getEventId, ids)
                            .eq(WfListenerLogEntity::getStatus, WorkflowListenerLogStatus.IN_PROGRESS.name())
            );
            if (byIds != null && !byIds.isEmpty()) {
                return byIds.getFirst();
            }
        }
        ListenerTriggerContext ctx = probe.ctx();
        ListenerSpec spec = probe.spec();
        if (ctx == null || ctx.instance() == null || ctx.instance().getId() == null
                || ctx.node() == null || ctx.eventType() == null || spec == null) {
            return null;
        }
        List<WfListenerLogEntity> sameTarget = logMapper.selectList(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, probe.tenantId())
                        .eq(WfListenerLogEntity::getInstanceId, ctx.instance().getId())
                        .eq(WfListenerLogEntity::getNodeId, ctx.node().id())
                        .eq(WfListenerLogEntity::getEventType, ctx.eventType().name())
                        .eq(WfListenerLogEntity::getTargetType, spec.targetType().name())
                        .eq(WfListenerLogEntity::getTargetService, asString(spec.targetService()))
                        .eq(WfListenerLogEntity::getHandlerCode, asString(spec.handlerCode()))
                        .eq(WfListenerLogEntity::getEndpointCode, asString(spec.endpointCode()))
                        .eq(WfListenerLogEntity::getStatus, WorkflowListenerLogStatus.IN_PROGRESS.name())
        );
        if (sameTarget == null || sameTarget.isEmpty()) {
            return null;
        }
        String currentTaskId = ctx.taskId() != null ? ctx.taskId().toString() : "";
        String currentExecKey = ctx.executionKey() != null ? ctx.executionKey().trim() : "";
        Map<String, Object> expectedExtra = spec.extraParams() != null ? spec.extraParams() : Map.of();
        for (WfListenerLogEntity candidate : sameTarget) {
            if (!isSameExecutionScopeForDispatch(candidate, ctx.eventType(), currentTaskId, currentExecKey)) {
                continue;
            }
            if (isSameListenerSlotForDispatch(candidate, probe, expectedExtra)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 判断候选 {@code IN_PROGRESS} 日志是否与当前自动续跑触发处于同一执行作用域。
     *
     * @param candidate      候选未确认日志
     * @param eventType      当前事件类型
     * @param currentTaskId  当前审批任务 ID（非任务事件为空串）
     * @param currentExecKey 当前确定性执行作用域键
     * @return 属于同一执行作用域返回 true
     */
    private boolean isSameExecutionScopeForDispatch(
            WfListenerLogEntity candidate,
            WorkflowListenerEventType eventType,
            String currentTaskId,
            String currentExecKey
    ) {
        if (!currentTaskId.isBlank()) {
            String candidateTaskId = extractScalarPrefixFields(candidate.getRequestPayload())
                    .getOrDefault("taskId", "");
            return currentTaskId.equals(candidateTaskId);
        }
        if (eventType == WorkflowListenerEventType.NODE_COMPLETE) {
            if (currentExecKey.isBlank()) {
                return true;
            }
            // 通过完整请求载荷反推候选日志在当前 executionKey 下是否可能对应同一轮节点执行；
            // 若无明确反证，同实例同节点 NODE_COMPLETE 未确认态按 fail-closed 视为同作用域
            WorkflowListenerEvent parsed = parseListenerEventOrNull(candidate.getRequestPayload());
            if (parsed != null && parsed.taskId() != null && !parsed.taskId().isBlank()) {
                return currentExecKey.equals(parsed.taskId().trim());
            }
            return true;
        }
        return true;
    }

    /**
     * 判断候选 {@code IN_PROGRESS} 日志是否属于当前监听器的同一配置槽位（区分同接口多配置）。
     *
     * @param candidate     候选未确认日志
     * @param probe         当前派发查询上下文
     * @param expectedExtra 当前监听器配置的扩展参数
     * @return 属于同一监听器槽位返回 true
     */
    private boolean isSameListenerSlotForDispatch(
            WfListenerLogEntity candidate,
            DispatchInProgressProbe probe,
            Map<String, Object> expectedExtra
    ) {
        WorkflowListenerEvent parsed = parseListenerEventOrNull(candidate.getRequestPayload());
        if (parsed != null) {
            Map<String, Object> candidateExtra = parsed.extraParams() != null ? parsed.extraParams() : Map.of();
            if (!Objects.equals(expectedExtra, candidateExtra)) {
                return false;
            }
            // extraParams 一致时，进一步用候选载荷自身输入校验确定性 eventId 是否归属于当前 specIndex
            ListenerTriggerContext ctx = probe.ctx();
            if (ctx.executionKey() != null && !ctx.executionKey().isBlank()
                    && candidate.getEventId() != null && !candidate.getEventId().isBlank()) {
                String candidateDigest = computeInputDigest(parsed.formData(), parsed.variables(), parsed.comment());
                String candidateTwoPart = computeLegacyFormCommentDigest(parsed.formData(), parsed.comment());
                for (String digest : List.of(candidateDigest, candidateTwoPart, "")) {
                    String computed = computeDeterministicEventId(
                            new DeterministicEventScope(
                                    probe.tenantId(), ctx.instance().getId(), ctx.node().id(),
                                    ctx.executionKey(), digest),
                            ctx.eventType(), probe.spec(), probe.specIndex());
                    if (candidate.getEventId().equals(computed)) {
                        return true;
                    }
                }
                // 若节点存在多条同接口同参数配置且候选日志命中了其他 specIndex，则排除误拦
                List<ListenerSpec> allSpecs = extractListeners(ctx.node(), ctx.eventType());
                for (int i = 0; i < allSpecs.size(); i++) {
                    if (i == probe.specIndex()) {
                        continue;
                    }
                    ListenerSpec other = allSpecs.get(i);
                    for (String digest : List.of(candidateDigest, candidateTwoPart, "")) {
                        String otherId = computeDeterministicEventId(
                                new DeterministicEventScope(
                                        probe.tenantId(), ctx.instance().getId(), ctx.node().id(),
                                        ctx.executionKey(), digest),
                                ctx.eventType(), other, i);
                        if (candidate.getEventId().equals(otherId)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }
        // 请求载荷损坏无法解析时，按 fail-closed 视为同槽位命中
        return true;
    }

    /**
     * 计算与手工重试目标日志关联的全部新/旧事件 ID（用于跨格式加锁与已成功/未确认校验）。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的旧日志
     * @return 关联事件 ID 列表
     */
    private List<String> resolveRelatedEventIdsForRetry(String tenantId, WfListenerLogEntity oldLog) {
        Set<String> ids = new LinkedHashSet<>();
        if (oldLog.getEventId() != null && !oldLog.getEventId().isBlank()) {
            ids.add(oldLog.getEventId());
        }
        if (instanceMapper == null || oldLog.getInstanceId() == null) {
            return new ArrayList<>(ids);
        }
        WfInstanceEntity inst = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, tenantId)
                        .eq(WfInstanceEntity::getId, oldLog.getInstanceId())
        );
        if (inst == null) {
            return new ArrayList<>(ids);
        }
        WorkflowGraph.WorkflowNode node = loadNodeFromVersionSnapshot(tenantId, inst, oldLog.getNodeId());
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());
        if (node == null || eventType == null) {
            return new ArrayList<>(ids);
        }
        List<ListenerSpec> allSpecs = extractListeners(node, eventType);
        List<WfNodeExecutionEntity> nodeExecutions = loadNodeExecutions(tenantId, inst.getId(), oldLog.getNodeId());
        Map<String, String> prefixFields = extractScalarPrefixFields(oldLog.getRequestPayload());
        SpecMatchResult match = matchListenerSpecForReplay(
                new ReplayMatchInput(tenantId, inst, oldLog, allSpecs), nodeExecutions, prefixFields);
        if (match.spec() != null && match.specIndex() >= 0
                && match.executionKey() != null && !match.executionKey().isBlank()) {
            String legacyId = computeDeterministicEventId(
                    new DeterministicEventScope(tenantId, inst.getId(), oldLog.getNodeId(), match.executionKey(), ""),
                    eventType, match.spec(), match.specIndex());
            ids.add(legacyId);
            String comment = prefixFields.getOrDefault("comment", "");
            Map<String, Object> formMap = readJsonMap(inst.getFormData());
            Map<String, Object> varsMap = readJsonMap(inst.getVariables());
            String legacyFormCommentDigest = computeLegacyFormCommentDigest(formMap, comment);
            String legacyFormCommentId = computeDeterministicEventId(
                    new DeterministicEventScope(
                            tenantId, inst.getId(), oldLog.getNodeId(), match.executionKey(), legacyFormCommentDigest),
                    eventType, match.spec(), match.specIndex());
            ids.add(legacyFormCommentId);
            String currentDigest = computeInputDigest(formMap, varsMap, comment);
            String currentId = computeDeterministicEventId(
                    new DeterministicEventScope(tenantId, inst.getId(), oldLog.getNodeId(), match.executionKey(), currentDigest),
                    eventType, match.spec(), match.specIndex());
            ids.add(currentId);
        }
        return new ArrayList<>(ids);
    }

    /**
     * 检查候选事件 ID 集合中是否已有任意一条响应载荷完好的 {@code SUCCESS} 日志。
     *
     * @param tenantId 租户 ID
     * @param eventIds 候选事件 ID 列表
     * @return 存在完好成功日志返回 true
     */
    private boolean hasAnyUsableSucceededLog(String tenantId, List<String> eventIds) {
        for (String eid : eventIds) {
            if (findUsableSucceededListenerLog(tenantId, eid) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * 手工重试前检查关联事件 ID 及同执行作用域同监听器槽位下是否存在未确认的 {@code IN_PROGRESS} 日志。
     *
     * @param tenantId     租户 ID
     * @param oldLog       待重试的旧日志
     * @param lockEventIds 已加锁的关联事件 ID 列表
     * @return 命中的未确认日志，不存在返回 null
     */
    private WfListenerLogEntity findInProgressLogForRetry(
            String tenantId,
            WfListenerLogEntity oldLog,
            List<String> lockEventIds
    ) {
        if (logMapper == null || oldLog == null) {
            return null;
        }
        if (lockEventIds != null && !lockEventIds.isEmpty()) {
            List<WfListenerLogEntity> byIds = logMapper.selectList(
                    new LambdaQueryWrapper<WfListenerLogEntity>()
                            .eq(WfListenerLogEntity::getTenantId, tenantId)
                            .in(WfListenerLogEntity::getEventId, lockEventIds)
                            .eq(WfListenerLogEntity::getStatus, WorkflowListenerLogStatus.IN_PROGRESS.name())
            );
            if (byIds != null && !byIds.isEmpty()) {
                return byIds.getFirst();
            }
        }
        if (oldLog.getInstanceId() == null
                || WorkflowListenerExecMode.ASYNC.name().equalsIgnoreCase(oldLog.getExecMode())) {
            return null;
        }
        List<WfListenerLogEntity> sameTargetInProgress = querySameTargetLogsByStatus(
                tenantId, oldLog, WorkflowListenerLogStatus.IN_PROGRESS);
        if (sameTargetInProgress.isEmpty()) {
            return null;
        }
        ScopeMatchContext scopeCtx = buildScopeMatchContext(tenantId, oldLog);
        for (WfListenerLogEntity candidate : sameTargetInProgress) {
            if (isSameExecutionScopeForRetry(oldLog, candidate, scopeCtx.oldTaskId())
                    && isSameListenerSlotForRetry(scopeCtx, candidate, true)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 针对 {@code FAILED} 同步日志，检查同一流程实例、同一节点、同一事件类型、同一目标监听器及同一监听器配置槽位
     * 在相同执行作用域下是否已通过自动续跑以新 {@code eventId} 成功执行过，防止流程已推进后手工重试旧失败日志引发重复调用。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的旧日志
     * @return 同一作用域同槽位已存在完好成功日志返回 true
     */
    private boolean hasSucceededLogInSameExecutionScope(String tenantId, WfListenerLogEntity oldLog) {
        if (logMapper == null || oldLog == null || oldLog.getInstanceId() == null
                || !WorkflowListenerLogStatus.FAILED.name().equalsIgnoreCase(oldLog.getStatus())
                || WorkflowListenerExecMode.ASYNC.name().equalsIgnoreCase(oldLog.getExecMode())) {
            return false;
        }
        List<WfListenerLogEntity> sameTargetSucceeded = querySameTargetLogsByStatus(
                tenantId, oldLog, WorkflowListenerLogStatus.SUCCESS);
        if (sameTargetSucceeded.isEmpty()) {
            return false;
        }
        ScopeMatchContext scopeCtx = buildScopeMatchContext(tenantId, oldLog);
        for (WfListenerLogEntity candidate : sameTargetSucceeded) {
            if (!isResponsePayloadParsable(candidate.getResponsePayload())) {
                continue;
            }
            if (!isSameExecutionScopeForRetry(oldLog, candidate, scopeCtx.oldTaskId())) {
                continue;
            }
            if (isSameListenerSlotForRetry(scopeCtx, candidate, false)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 按同实例、同节点、同事件类型、同目标接口与指定状态查询监听器日志。
     *
     * @param tenantId 租户 ID
     * @param refLog   参照日志实体
     * @param status   目标日志状态
     * @return 匹配的日志列表
     */
    private List<WfListenerLogEntity> querySameTargetLogsByStatus(
            String tenantId,
            WfListenerLogEntity refLog,
            WorkflowListenerLogStatus status
    ) {
        List<WfListenerLogEntity> list = logMapper.selectList(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, tenantId)
                        .eq(WfListenerLogEntity::getInstanceId, refLog.getInstanceId())
                        .eq(WfListenerLogEntity::getNodeId, refLog.getNodeId())
                        .eq(WfListenerLogEntity::getEventType, refLog.getEventType())
                        .eq(WfListenerLogEntity::getTargetType, refLog.getTargetType())
                        .eq(WfListenerLogEntity::getTargetService, asString(refLog.getTargetService()))
                        .eq(WfListenerLogEntity::getHandlerCode, asString(refLog.getHandlerCode()))
                        .eq(WfListenerLogEntity::getEndpointCode, asString(refLog.getEndpointCode()))
                        .eq(WfListenerLogEntity::getStatus, status.name())
        );
        return list != null ? list : List.of();
    }

    /**
     * 同作用域与同配置槽位比对上下文（缓存一次快照与反序列化解析结果，避免循环重复查库）。
     *
     * @param tenantId       租户 ID
     * @param oldLog         待重试日志
     * @param oldTaskId      待重试日志的审批任务 ID
     * @param oldEvent       待重试日志解析出的完整事件（截断损坏时为 null）
     * @param oldSpecIndex   待重试日志归属的监听器配置下标（未定位为 -1）
     * @param instance       流程实例实体（可为 null）
     * @param allSpecs       节点该事件类型的全部启用监听器配置
     * @param nodeExecutions 节点执行记录列表
     */
    private record ScopeMatchContext(
            String tenantId,
            WfListenerLogEntity oldLog,
            String oldTaskId,
            WorkflowListenerEvent oldEvent,
            int oldSpecIndex,
            WfInstanceEntity instance,
            List<ListenerSpec> allSpecs,
            List<WfNodeExecutionEntity> nodeExecutions
    ) {}

    /**
     * 构建手工重试同作用域与同槽位比对上下文。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的旧日志
     * @return 比对上下文
     */
    private ScopeMatchContext buildScopeMatchContext(String tenantId, WfListenerLogEntity oldLog) {
        Map<String, String> prefixFields = extractScalarPrefixFields(oldLog.getRequestPayload());
        String oldTaskId = prefixFields.getOrDefault("taskId", "");
        WorkflowListenerEvent oldEvent = parseListenerEventOrNull(oldLog.getRequestPayload());
        WfInstanceEntity inst = (instanceMapper != null && oldLog.getInstanceId() != null)
                ? instanceMapper.selectOne(new LambdaQueryWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getTenantId, tenantId)
                .eq(WfInstanceEntity::getId, oldLog.getInstanceId()))
                : null;
        WorkflowGraph.WorkflowNode node = (inst != null)
                ? loadNodeFromVersionSnapshot(tenantId, inst, oldLog.getNodeId())
                : null;
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());
        List<ListenerSpec> allSpecs = (node != null && eventType != null)
                ? extractListeners(node, eventType)
                : List.of();
        List<WfNodeExecutionEntity> nodeExecutions = (inst != null)
                ? loadNodeExecutions(tenantId, inst.getId(), oldLog.getNodeId())
                : List.of();
        int oldSpecIndex = resolveSpecIndexFromLog(tenantId, oldLog, oldEvent, new ReplayScopeData(inst, allSpecs, nodeExecutions));
        return new ScopeMatchContext(
                tenantId, oldLog, oldTaskId, oldEvent, oldSpecIndex, inst, allSpecs, nodeExecutions);
    }

    /**
     * 反向解析监听器配置下标所需的只读快照数据封装。
     *
     * @param instance       流程实例实体
     * @param allSpecs       节点全部启用监听器规格
     * @param nodeExecutions 节点执行记录列表
     */
    private record ReplayScopeData(
            WfInstanceEntity instance,
            List<ListenerSpec> allSpecs,
            List<WfNodeExecutionEntity> nodeExecutions
    ) {}

    /**
     * 判断候选日志与待重试日志是否处于同一执行作用域（相同审批任务或同节点执行轮次）。
     *
     * @param oldLog    待重试日志
     * @param candidate 候选日志
     * @param oldTaskId 待重试日志的 taskId
     * @return 同一执行作用域返回 true
     */
    private boolean isSameExecutionScopeForRetry(
            WfListenerLogEntity oldLog,
            WfListenerLogEntity candidate,
            String oldTaskId
    ) {
        if (!oldTaskId.isBlank()) {
            String candidateTaskId = extractScalarPrefixFields(candidate.getRequestPayload())
                    .getOrDefault("taskId", "");
            return oldTaskId.equals(candidateTaskId);
        }
        if (WorkflowListenerEventType.NODE_COMPLETE.name().equalsIgnoreCase(oldLog.getEventType())) {
            if (oldLog.getCreatedAt() == null || candidate.getCreatedAt() == null
                    || !candidate.getCreatedAt().isBefore(oldLog.getCreatedAt())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断候选日志与待重试日志是否归属于节点上的同一监听器配置槽位（区分共用同一接口的多条监听配置）。
     *
     * @param scopeCtx           同作用域比对上下文
     * @param candidate          候选日志
     * @param failClosedOnUnkown 无法解析槽位时是否按 fail-closed 视为同槽位（IN_PROGRESS 传 true，SUCCESS 传 false）
     * @return 属于同一监听器配置槽位返回 true
     */
    private boolean isSameListenerSlotForRetry(
            ScopeMatchContext scopeCtx,
            WfListenerLogEntity candidate,
            boolean failClosedOnUnkown
    ) {
        if (scopeCtx.oldLog().getEventId() != null && !scopeCtx.oldLog().getEventId().isBlank()
                && scopeCtx.oldLog().getEventId().equals(candidate.getEventId())) {
            return true;
        }
        WorkflowListenerEvent candidateEvent = parseListenerEventOrNull(candidate.getRequestPayload());
        int candidateSpecIndex = resolveSpecIndexFromLog(
                scopeCtx.tenantId(),
                candidate,
                candidateEvent,
                new ReplayScopeData(scopeCtx.instance(), scopeCtx.allSpecs(), scopeCtx.nodeExecutions()));
        if (scopeCtx.oldSpecIndex() >= 0 && candidateSpecIndex >= 0) {
            return scopeCtx.oldSpecIndex() == candidateSpecIndex;
        }
        if (scopeCtx.oldEvent() != null && candidateEvent != null) {
            Map<String, Object> oldExtra = scopeCtx.oldEvent().extraParams() != null
                    ? scopeCtx.oldEvent().extraParams()
                    : Map.of();
            Map<String, Object> candExtra = candidateEvent.extraParams() != null
                    ? candidateEvent.extraParams()
                    : Map.of();
            return Objects.equals(oldExtra, candExtra);
        }
        return failClosedOnUnkown;
    }

    /**
     * 基于日志自身事件载荷与版本快照反向精确解析监听器配置下标 {@code specIndex}。
     *
     * @param tenantId  租户 ID
     * @param logEntity 目标日志实体
     * @param parsed    已解析的事件载荷（可为 null）
     * @param scopeData 流程实例与版本快照只读数据
     * @return 配置下标，无法定位返回 -1
     */
    private int resolveSpecIndexFromLog(
            String tenantId,
            WfListenerLogEntity logEntity,
            WorkflowListenerEvent parsed,
            ReplayScopeData scopeData
    ) {
        if (scopeData.instance() == null || scopeData.allSpecs().isEmpty()
                || logEntity.getEventId() == null || logEntity.getEventId().isBlank()) {
            return -1;
        }
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(logEntity.getEventType());
        if (eventType == null) {
            return -1;
        }
        // 1. 若日志自身请求载荷完整，优先用其自身输入指纹反推精确 specIndex（不受后续变量/表单变更影响）
        if (parsed != null) {
            Set<String> candidateKeys = new LinkedHashSet<>();
            if (parsed.taskId() != null && !parsed.taskId().isBlank()) {
                candidateKeys.add(parsed.taskId().trim());
            }
            for (WfNodeExecutionEntity exec : scopeData.nodeExecutions()) {
                if (exec.getId() != null) {
                    candidateKeys.add(exec.getId().toString());
                }
            }
            String fullDigest = computeInputDigest(parsed.formData(), parsed.variables(), parsed.comment());
            String twoPartDigest = computeLegacyFormCommentDigest(parsed.formData(), parsed.comment());
            for (String digest : List.of(fullDigest, twoPartDigest, "")) {
                for (String execKey : candidateKeys) {
                    DeterministicEventScope scope = new DeterministicEventScope(
                            tenantId, scopeData.instance().getId(), logEntity.getNodeId(), execKey, digest);
                    for (int i = 0; i < scopeData.allSpecs().size(); i++) {
                        String computed = computeDeterministicEventId(
                                scope, eventType, scopeData.allSpecs().get(i), i);
                        if (logEntity.getEventId().equals(computed)) {
                            return i;
                        }
                    }
                }
            }
        }
        // 2. 退化走基于实例当前快照的通用反向匹配
        Map<String, String> prefixFields = extractScalarPrefixFields(logEntity.getRequestPayload());
        SpecMatchResult match = matchListenerSpecForReplay(
                new ReplayMatchInput(tenantId, scopeData.instance(), logEntity, scopeData.allSpecs()),
                scopeData.nodeExecutions(),
                prefixFields);
        return match.specIndex();
    }

    /**
     * 安全反序列化监听请求载荷为 {@link WorkflowListenerEvent}，解析失败或为空时返回 null。
     *
     * @param requestPayload 请求载荷 JSON 文本
     * @return 解析得到的事件对象或 null
     */
    private WorkflowListenerEvent parseListenerEventOrNull(String requestPayload) {
        if (requestPayload == null || requestPayload.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(requestPayload, WorkflowListenerEvent.class);
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 查询同租户同确定性 {@code eventId} 是否已有独立事务落库的 {@code SUCCESS} 审计记录。
     * <p>
     * 若存在多条 {@code SUCCESS} 记录，优先返回响应载荷完好可解析的记录（兼容旧版截断日志手工重放修复后存在多条记录的场景）；
     * 若全部 {@code SUCCESS} 记录的响应载荷均已损坏，则返回首条损坏记录交由 {@link #extractResultVariables} 按 fail-closed 阻断。
     *
     * @param tenantId 租户 ID
     * @param eventId  事件 ID
     * @return 命中的成功状态监听日志，不存在时返回 null
     */
    private WfListenerLogEntity findSucceededListenerLog(String tenantId, String eventId) {
        List<WfListenerLogEntity> logs = listSucceededListenerLogs(tenantId, eventId);
        if (logs.isEmpty()) {
            return null;
        }
        for (WfListenerLogEntity candidate : logs) {
            if (isResponsePayloadParsable(candidate.getResponsePayload())) {
                return candidate;
            }
        }
        return logs.getFirst();
    }

    /**
     * 查询同租户同 {@code eventId} 是否存在响应载荷完好可解析的 {@code SUCCESS} 审计记录。
     *
     * @param tenantId 租户 ID
     * @param eventId  事件 ID
     * @return 响应载荷完好的成功监听日志，不存在时返回 null
     */
    private WfListenerLogEntity findUsableSucceededListenerLog(String tenantId, String eventId) {
        List<WfListenerLogEntity> logs = listSucceededListenerLogs(tenantId, eventId);
        for (WfListenerLogEntity candidate : logs) {
            if (isResponsePayloadParsable(candidate.getResponsePayload())) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 查询同租户同事件 ID 下全部状态为 SUCCESS 的监听器执行日志。
     *
     * @param tenantId 租户 ID
     * @param eventId  事件 ID
     * @return 成功状态日志列表
     */
    private List<WfListenerLogEntity> listSucceededListenerLogs(String tenantId, String eventId) {
        if (logMapper == null || eventId == null || eventId.isBlank()) {
            return List.of();
        }
        List<WfListenerLogEntity> logs = logMapper.selectList(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, tenantId)
                        .eq(WfListenerLogEntity::getEventId, eventId)
                        .eq(WfListenerLogEntity::getStatus, WorkflowListenerLogStatus.SUCCESS.name())
        );
        return logs != null ? logs : List.of();
    }

    /**
     * 判断指定监听日志是否已成功执行且响应载荷完好可解析。
     *
     * @param logEntity 监听日志实体
     * @return 成功且载荷完好返回 true
     */
    private boolean isUsableSucceededLog(WfListenerLogEntity logEntity) {
        return logEntity != null
                && WorkflowListenerLogStatus.SUCCESS.name().equalsIgnoreCase(logEntity.getStatus())
                && isResponsePayloadParsable(logEntity.getResponsePayload());
    }

    /**
     * 校验监听器响应载荷 JSON 是否可被正常反序列化为 {@link WorkflowListenerResult}。
     *
     * @param responsePayload 响应载荷 JSON
     * @return 空或可正常解析返回 true，否则返回 false
     */
    private boolean isResponsePayloadParsable(String responsePayload) {
        if (responsePayload == null || responsePayload.isBlank()) {
            return true;
        }
        try {
            objectMapper.readValue(responsePayload, WorkflowListenerResult.class);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 从已成功监听器日志的响应载荷中恢复同步回写变量；若非空载荷损坏无法解析，按 fail-closed 阻断推进，防止静默丢变量。
     *
     * @param eventId         事件 ID
     * @param responsePayload 监听器响应载荷 JSON
     * @return 恢复出的同步回写变量映射，无回写变量时返回空 Map
     */
    private Map<String, Object> extractResultVariables(String eventId, String responsePayload) {
        if (responsePayload == null || responsePayload.isBlank()) {
            return Map.of();
        }
        try {
            WorkflowListenerResult cached = objectMapper.readValue(responsePayload, WorkflowListenerResult.class);
            if (cached != null && cached.success() && cached.variables() != null && !cached.variables().isEmpty()) {
                return cached.variables();
            }
            return Map.of();
        } catch (Exception ex) {
            log.error("已成功监听器日志的响应载荷已损坏，无法恢复回写变量: eventId={}, error={}", eventId, ex.getMessage());
            // 已成功监听器日志（{0}）的响应载荷已损坏，无法安全恢复回写变量
            throw BusinessException.of(WorkflowErrorCode.LISTENER_RESULT_PAYLOAD_CORRUPTED, eventId);
        }
    }

    /**
     * 事件构造所需的表单与流程上下文变量快照。
     *
     * @param formData  表单数据 Map
     * @param variables 流程变量 Map
     */
    private record EventDataSnapshot(Map<String, Object> formData, Map<String, Object> variables) {}

    /**
     * 组装待派发的工作流业务监听器事件载荷。
     *
     * @param eventId  事件唯一 ID
     * @param ctx      触发上下文
     * @param spec     监听器规格配置
     * @param snapshot 表单与变量数据快照
     * @return 标准监听器事件对象
     */
    private WorkflowListenerEvent buildEvent(
            String eventId,
            ListenerTriggerContext ctx,
            ListenerSpec spec,
            EventDataSnapshot snapshot
    ) {
        WfInstanceEntity inst = ctx.instance();
        return new WorkflowListenerEvent(
                eventId,
                ctx.eventType().name(),
                inst.getTenantId() != null ? inst.getTenantId() : TenantConstants.DEFAULT_TENANT,
                inst.getOrgId() != null ? inst.getOrgId().toString() : "",
                inst.getId().toString(),
                inst.getBizKey() != null ? inst.getBizKey() : "",
                inst.getFlowCode() != null ? inst.getFlowCode() : "",
                inst.getFlowName() != null ? inst.getFlowName() : "",
                ctx.node().id(),
                ctx.node().label() != null ? ctx.node().label() : ctx.node().id(),
                ctx.node().type() != null ? ctx.node().type() : "",
                ctx.taskId() != null ? ctx.taskId().toString() : "",
                ctx.operatorId() != null ? ctx.operatorId() : "",
                ctx.operatorName() != null ? ctx.operatorName() : "",
                ctx.comment() != null ? ctx.comment() : "",
                snapshot.formData(),
                snapshot.variables(),
                spec.extraParams()
        );
    }

    /**
     * 解析监听器配置的静态扩展参数（兼容 Map 与 JSON 字符串）。
     *
     * @param raw 原始扩展参数配置
     * @return 扩展参数 Map
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseExtraParams(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            return new LinkedHashMap<>((Map<String, Object>) map);
        }
        if (raw instanceof String json && !json.isBlank()) {
            return readJsonMap(json);
        }
        return Map.of();
    }

    /**
     * 安全反序列化 JSON 对象字符串为有序 Map，失败时记告警并返回空 Map。
     *
     * @param json JSON 字符串
     * @return 解析后的 Map
     */
    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("解析工作流监听器 JSON 对象映射失败: {}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 使用公共 JSON 工具安全序列化对象为 JSON 字符串。
     *
     * @param value 待序列化对象
     * @return JSON 文本
     */
    private String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }

    /**
     * 将对象安全转换为去首尾空白的字符串，null 时返回空串。
     *
     * @param val 原始对象
     * @return 去空白字符串
     */
    private String asString(Object val) {
        return val != null ? String.valueOf(val).trim() : "";
    }

    /**
     * 解析手工重试所需的监听事件载荷；若旧版本截断导致 {@code request_payload} 无法反序列化，
     * 则基于流程实例与发布版本快照重建完整事件载荷，打通存量双截断日志的恢复闭环。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的历史监听日志实体
     * @return 解析或重建得到的完整监听事件对象
     */
    private WorkflowListenerEvent resolveEventForRetry(String tenantId, WfListenerLogEntity oldLog) {
        try {
            return objectMapper.readValue(oldLog.getRequestPayload(), WorkflowListenerEvent.class);
        } catch (Exception parseEx) {
            WorkflowListenerEvent rebuilt = rebuildEventFromInstanceSnapshot(tenantId, oldLog);
            if (rebuilt != null) {
                log.warn("已基于流程实例快照重建截断的监听器请求载荷: logId={}, eventId={}, instanceId={}",
                        oldLog.getId(), oldLog.getEventId(), oldLog.getInstanceId());
                return rebuilt;
            }
            // 原始事件载荷解析失败，无法重放：{0}
            throw BusinessException.of(WorkflowErrorCode.LISTENER_PAYLOAD_PARSE_FAILED, parseEx.getMessage());
        }
    }

    /**
     * 当历史日志的 {@code request_payload} 因旧版截断损坏时，结合 {@code wf_instance}、
     * {@code wf_definition_version} 快照、{@code wf_node_execution}、{@code wf_controlled_action}
     * 及截断前缀中的标量字段重建权威 {@link WorkflowListenerEvent}。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的历史监听日志实体
     * @return 重建后的监听事件对象，无法安全重建时返回 null
     */
    private WorkflowListenerEvent rebuildEventFromInstanceSnapshot(String tenantId, WfListenerLogEntity oldLog) {
        if (instanceMapper == null || oldLog.getInstanceId() == null) {
            return null;
        }
        WfInstanceEntity inst = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, tenantId)
                        .eq(WfInstanceEntity::getId, oldLog.getInstanceId())
        );
        if (inst == null) {
            return null;
        }
        Map<String, String> prefixFields = extractScalarPrefixFields(oldLog.getRequestPayload());
        WorkflowGraph.WorkflowNode node = loadNodeFromVersionSnapshot(tenantId, inst, oldLog.getNodeId());
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());
        List<ListenerSpec> allSpecs = (node != null && eventType != null)
                ? extractListeners(node, eventType)
                : List.of();
        List<WfNodeExecutionEntity> nodeExecutions = loadNodeExecutions(tenantId, inst.getId(), oldLog.getNodeId());

        SpecMatchResult specMatch = matchListenerSpecForReplay(
                new ReplayMatchInput(tenantId, inst, oldLog, allSpecs),
                nodeExecutions,
                prefixFields
        );
        if (specMatch.ambiguous()) {
            log.warn("截断日志重放时命中多个存在差异的监听器配置，按 fail-closed 拒绝重建: logId={}, eventId={}, nodeId={}",
                    oldLog.getId(), oldLog.getEventId(), oldLog.getNodeId());
            return null;
        }

        String nodeType = (node != null && node.type() != null)
                ? node.type()
                : prefixFields.getOrDefault("nodeType", "");
        String nodeName = (oldLog.getNodeName() != null && !oldLog.getNodeName().isBlank())
                ? oldLog.getNodeName()
                : (node != null && node.label() != null ? node.label() : asString(oldLog.getNodeId()));
        Map<String, Object> extraParams = (specMatch.spec() != null && specMatch.spec().extraParams() != null)
                ? specMatch.spec().extraParams()
                : Map.of();
        WfControlledActionEntity confirmedAction = (eventType == WorkflowListenerEventType.NODE_COMPLETE
                && controlledActionMapper != null)
                ? resolveConfirmedActionForNode(tenantId, inst.getId(), specMatch.executionKey(), nodeExecutions)
                : null;
        Map<String, Object> variables = enrichVariablesForReplay(
                new ReplayMatchInput(tenantId, inst, oldLog, allSpecs),
                specMatch,
                confirmedAction
        );
        String bizKey = (inst.getBizKey() != null && !inst.getBizKey().isBlank())
                ? inst.getBizKey()
                : (confirmedAction != null ? WorkflowBusinessWritebackHandler.resolveBizObjectId(confirmedAction) : "");

        return new WorkflowListenerEvent(
                oldLog.getEventId(),
                oldLog.getEventType(),
                tenantId,
                inst.getOrgId() != null ? inst.getOrgId().toString() : "",
                inst.getId().toString(),
                bizKey,
                inst.getFlowCode() != null ? inst.getFlowCode() : "",
                inst.getFlowName() != null ? inst.getFlowName() : "",
                oldLog.getNodeId(),
                nodeName,
                nodeType,
                prefixFields.getOrDefault("taskId", ""),
                prefixFields.getOrDefault("operatorId", ""),
                prefixFields.getOrDefault("operatorName", ""),
                prefixFields.getOrDefault("comment", ""),
                readJsonMap(inst.getFormData()),
                variables,
                extraParams
        );
    }

    /**
     * 截断日志重放匹配上下文输入。
     *
     * @param tenantId 租户 ID
     * @param instance 流程实例实体
     * @param oldLog   待重试的旧监听日志
     * @param allSpecs 节点上该事件类型的全部启用监听器规格
     */
    private record ReplayMatchInput(
            String tenantId,
            WfInstanceEntity instance,
            WfListenerLogEntity oldLog,
            List<ListenerSpec> allSpecs
    ) {}

    /**
     * 截断日志反向匹配监听器规格的定位结果。
     *
     * @param spec         命中的监听器规格
     * @param specIndex    监听器在节点配置中的下标（未命中为 -1）
     * @param executionKey 反向匹配出的确定性执行作用域键
     * @param inputDigest  反向匹配命中的输入指纹（命中旧版无指纹格式时为空串）
     * @param ambiguous    是否存在无法消解的多配置歧义
     */
    private record SpecMatchResult(
            ListenerSpec spec,
            int specIndex,
            String executionKey,
            String inputDigest,
            boolean ambiguous
    ) {}

    /**
     * 按租户、流程实例与节点 ID 倒序加载节点执行记录列表，供截断日志重放反向定位作用域。
     *
     * @param tenantId   租户 ID
     * @param instanceId 流程实例 ID
     * @param nodeId     节点 ID
     * @return 节点执行记录列表
     */
    private List<WfNodeExecutionEntity> loadNodeExecutions(String tenantId, UUID instanceId, String nodeId) {
        if (nodeExecutionMapper == null || instanceId == null || nodeId == null || nodeId.isBlank()) {
            return List.of();
        }
        List<WfNodeExecutionEntity> list = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getTenantId, tenantId)
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getNodeId, nodeId)
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
        );
        return list != null ? list : List.of();
    }

    /**
     * 通过确定性 {@code eventId} 反向精确匹配节点上的监听器配置及下标 {@code specIndex}，
     * 避免同节点配置多个同目标接口的监听器时拿错 {@code extraParams}；存在歧义且无法定位时按 fail-closed 拒绝。
     *
     * @param input          截断日志重放匹配上下文输入
     * @param nodeExecutions 该节点的历史执行记录列表
     * @param prefixFields   从截断 JSON 前缀中提取的标量字段映射
     * @return 监听器规格匹配定位结果
     */
    private SpecMatchResult matchListenerSpecForReplay(
            ReplayMatchInput input,
            List<WfNodeExecutionEntity> nodeExecutions,
            Map<String, String> prefixFields
    ) {
        List<ListenerSpec> allSpecs = input.allSpecs();
        if (allSpecs.isEmpty()) {
            return new SpecMatchResult(null, -1, null, "", false);
        }
        WfListenerLogEntity oldLog = input.oldLog();
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());
        if (eventType == null) {
            return new SpecMatchResult(null, -1, null, "", false);
        }
        WorkflowListenerTargetType targetType = WorkflowListenerTargetType.parseOrDefault(oldLog.getTargetType());
        String targetService = asString(oldLog.getTargetService());
        String handlerCode = asString(oldLog.getHandlerCode());
        String endpointCode = asString(oldLog.getEndpointCode());

        List<Integer> matchingIndices = new ArrayList<>();
        for (int i = 0; i < allSpecs.size(); i++) {
            ListenerSpec spec = allSpecs.get(i);
            if (spec.targetType() == targetType
                    && targetService.equals(asString(spec.targetService()))
                    && handlerCode.equals(asString(spec.handlerCode()))
                    && endpointCode.equals(asString(spec.endpointCode()))) {
                matchingIndices.add(i);
            }
        }
        if (matchingIndices.isEmpty()) {
            return new SpecMatchResult(null, -1, null, "", false);
        }

        // 1. 优先用候选 executionKey（节点执行 ID / 任务 ID）与 specIndex 反向精确匹配确定性 eventId
        //    先按含当前输入指纹的新格式匹配，再兼容历史不含输入指纹的旧格式
        Set<String> candidateKeys = new LinkedHashSet<>();
        for (WfNodeExecutionEntity exec : nodeExecutions) {
            if (exec.getId() != null) {
                candidateKeys.add(exec.getId().toString());
            }
        }
        String taskId = prefixFields.getOrDefault("taskId", "");
        if (!taskId.isBlank()) {
            candidateKeys.add(taskId.trim());
        }
        String targetEventId = asString(oldLog.getEventId());
        if (!targetEventId.isBlank()) {
            Map<String, Object> instFormData = readJsonMap(input.instance().getFormData());
            Map<String, Object> instVars = readJsonMap(input.instance().getVariables());
            String comment = prefixFields.getOrDefault("comment", "");
            String fullInputDigest = computeInputDigest(instFormData, instVars, comment);
            String legacyFormCommentDigest = computeLegacyFormCommentDigest(instFormData, comment);
            List<String> candidateDigests = List.of(fullInputDigest, legacyFormCommentDigest, "");
            for (String digest : candidateDigests) {
                for (String execKey : candidateKeys) {
                    DeterministicEventScope scope = new DeterministicEventScope(
                            input.tenantId(), input.instance().getId(), oldLog.getNodeId(), execKey, digest);
                    for (int idx : matchingIndices) {
                        String computed = computeDeterministicEventId(scope, eventType, allSpecs.get(idx), idx);
                        if (targetEventId.equals(computed)) {
                            return new SpecMatchResult(allSpecs.get(idx), idx, execKey, digest, false);
                        }
                    }
                }
            }
        }

        // 2. 无法通过确定性 eventId 命中时，仅在唯一匹配或所有匹配项 extraParams 完全一致时放行
        if (matchingIndices.size() == 1) {
            int onlyIdx = matchingIndices.getFirst();
            return new SpecMatchResult(allSpecs.get(onlyIdx), onlyIdx, null, "", false);
        }
        Map<String, Object> firstExtra = allSpecs.get(matchingIndices.getFirst()).extraParams();
        boolean allIdentical = true;
        for (int i = 1; i < matchingIndices.size(); i++) {
            if (!Objects.equals(firstExtra, allSpecs.get(matchingIndices.get(i)).extraParams())) {
                allIdentical = false;
                break;
            }
        }
        if (!allIdentical) {
            return new SpecMatchResult(null, -1, null, "", true);
        }
        int firstIdx = matchingIndices.getFirst();
        return new SpecMatchResult(allSpecs.get(firstIdx), firstIdx, null, "", false);
    }

    /**
     * 补齐因外层事务回滚尚未落库到 {@code wf_instance.variables} 的节点受控动作回执、业务回写结果与前序已成功同步监听器回写变量；
     * 若前序同步监听器存在响应载荷损坏的 {@code SUCCESS} 日志，按 fail-closed 立即阻断，强制先按序修复前序日志再重放后续日志。
     *
     * @param input           截断日志重放匹配上下文输入
     * @param specMatch       反向匹配得到的监听器规格定位结果
     * @param confirmedAction 关联节点已确认生效的受控动作实体（可为 null）
     * @return 补齐后的流程变量映射
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> enrichVariablesForReplay(
            ReplayMatchInput input,
            SpecMatchResult specMatch,
            WfControlledActionEntity confirmedAction
    ) {
        Map<String, Object> variables = readJsonMap(input.instance().getVariables());
        WfListenerLogEntity oldLog = input.oldLog();
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());

        // 1. 若为 NODE_COMPLETE，补齐受控动作确认回执与两处业务回写结果（节点输出 + 实例变量）
        if (eventType == WorkflowListenerEventType.NODE_COMPLETE
                && confirmedAction != null && oldLog.getNodeId() != null && !oldLog.getNodeId().isBlank()) {
            OffsetDateTime writebackAt = confirmedAction.getUpdatedAt() != null
                    ? confirmedAction.getUpdatedAt()
                    : OffsetDateTime.now();
            Map<String, Object> bizWritebackRecord =
                    WorkflowBusinessWritebackHandler.buildWritebackRecord(confirmedAction, writebackAt);
            if (!hasSameActionWriteback(variables, confirmedAction)) {
                WorkflowBusinessWritebackHandler.applyWritebackToVariables(variables, confirmedAction, bizWritebackRecord);
            }

            Map<String, Object> nodeOutput = new LinkedHashMap<>();
            Object existing = variables.get(oldLog.getNodeId());
            if (existing instanceof Map<?, ?> existingMap) {
                nodeOutput.putAll((Map<String, Object>) existingMap);
            }
            nodeOutput.putIfAbsent("actionId", confirmedAction.getId().toString());
            nodeOutput.putIfAbsent("externalReceiptId",
                    confirmedAction.getExternalReceiptId() != null ? confirmedAction.getExternalReceiptId() : "");
            nodeOutput.putIfAbsent("writebackStatus", ControlledActionWritebackStatus.DONE.name());
            nodeOutput.putIfAbsent("businessWriteback", bizWritebackRecord);
            variables.put(oldLog.getNodeId(), nodeOutput);
        }

        // 2. 若精确命中了 specIndex > 0，按顺序合并前序同步监听器尚未落库的回写变量；
        //    若前序存在响应载荷损坏的 SUCCESS 日志，直接 fail-closed 报错，防止带着缺失变量重放后续监听器
        if (eventType != null && specMatch.specIndex() > 0
                && specMatch.executionKey() != null && !specMatch.executionKey().isBlank()) {
            DeterministicEventScope scope = new DeterministicEventScope(
                    input.tenantId(), input.instance().getId(), oldLog.getNodeId(),
                    specMatch.executionKey(), specMatch.inputDigest());
            for (int i = 0; i < specMatch.specIndex(); i++) {
                ListenerSpec prevSpec = input.allSpecs().get(i);
                if (prevSpec.execMode() == WorkflowListenerExecMode.ASYNC) {
                    continue;
                }
                String prevEventId = computeDeterministicEventId(scope, eventType, prevSpec, i);
                WfListenerLogEntity prevLog = findSucceededListenerLog(input.tenantId(), prevEventId);
                if (prevLog != null) {
                    Map<String, Object> prevVars = extractResultVariables(prevEventId, prevLog.getResponsePayload());
                    if (!prevVars.isEmpty()) {
                        variables.putAll(prevVars);
                    }
                }
            }
        }
        return variables;
    }

    /**
     * 判断流程变量中是否已包含同一受控动作的业务回写记录，避免重复覆盖。
     *
     * @param variables 流程上下文变量 Map
     * @param action    已确认生效的受控动作实体
     * @return 已存在相同 actionId 回写记录返回 true
     */
    private boolean hasSameActionWriteback(Map<String, Object> variables, WfControlledActionEntity action) {
        Object writebacksObj = variables.get("businessWriteback");
        if (!(writebacksObj instanceof Map<?, ?> writebacks)) {
            return false;
        }
        String bizObjectId = WorkflowBusinessWritebackHandler.resolveBizObjectId(action);
        Object entryObj = writebacks.get(bizObjectId);
        if (!(entryObj instanceof Map<?, ?> entry)) {
            return false;
        }
        return Objects.equals(action.getId().toString(), entry.get("actionId"));
    }

    /**
     * 查找指定节点执行记录关联的已确认生效（CONFIRMED / RECONCILED_CONFIRMED）受控动作。
     *
     * @param tenantId       租户 ID
     * @param instanceId     流程实例 ID
     * @param executionKey   优先精确匹配的节点执行 ID 字符串
     * @param nodeExecutions 节点历史执行记录列表
     * @return 最近一次已确认生效的受控动作，未找到返回 null
     */
    private WfControlledActionEntity resolveConfirmedActionForNode(
            String tenantId,
            UUID instanceId,
            String executionKey,
            List<WfNodeExecutionEntity> nodeExecutions
    ) {
        UUID exactExecId = parseUuidOrNull(executionKey);
        if (exactExecId != null) {
            List<WfControlledActionEntity> byExec = controlledActionMapper.selectList(
                    new LambdaQueryWrapper<WfControlledActionEntity>()
                            .eq(WfControlledActionEntity::getTenantId, tenantId)
                            .eq(WfControlledActionEntity::getInstanceId, instanceId)
                            .eq(WfControlledActionEntity::getNodeExecutionId, exactExecId)
                            .in(WfControlledActionEntity::getStatus, List.of(
                                    ControlledActionStatus.CONFIRMED.name(),
                                    ControlledActionStatus.RECONCILED_CONFIRMED.name()))
                            .orderByDesc(WfControlledActionEntity::getUpdatedAt)
            );
            if (byExec != null && !byExec.isEmpty()) {
                return byExec.getFirst();
            }
        }
        if (nodeExecutions == null || nodeExecutions.isEmpty()) {
            return null;
        }
        List<UUID> execIds = nodeExecutions.stream()
                .map(WfNodeExecutionEntity::getId)
                .filter(Objects::nonNull)
                .toList();
        if (execIds.isEmpty()) {
            return null;
        }
        List<WfControlledActionEntity> byNode = controlledActionMapper.selectList(
                new LambdaQueryWrapper<WfControlledActionEntity>()
                        .eq(WfControlledActionEntity::getTenantId, tenantId)
                        .eq(WfControlledActionEntity::getInstanceId, instanceId)
                        .in(WfControlledActionEntity::getNodeExecutionId, execIds)
                        .in(WfControlledActionEntity::getStatus, List.of(
                                ControlledActionStatus.CONFIRMED.name(),
                                ControlledActionStatus.RECONCILED_CONFIRMED.name()))
                        .orderByDesc(WfControlledActionEntity::getUpdatedAt)
        );
        return (byNode != null && !byNode.isEmpty()) ? byNode.getFirst() : null;
    }

    /**
     * 安全解析字符串为 UUID，为空或格式非法时返回 null。
     *
     * @param raw UUID 字符串
     * @return UUID 或 null
     */
    private UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 从流程实例绑定的发布版本快照中加载指定节点定义，用于重建截断的监听事件载荷。
     *
     * @param tenantId 租户 ID
     * @param inst     流程实例实体
     * @param nodeId   节点 ID
     * @return 节点定义对象，未找到或解析失败返回 null
     */
    private WorkflowGraph.WorkflowNode loadNodeFromVersionSnapshot(
            String tenantId,
            WfInstanceEntity inst,
            String nodeId
    ) {
        if (definitionVersionMapper == null || inst.getDefinitionId() == null || inst.getVersion() == null
                || nodeId == null || nodeId.isBlank()) {
            return null;
        }
        WfDefinitionVersionEntity ver = definitionVersionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getTenantId, tenantId)
                        .eq(WfDefinitionVersionEntity::getDefinitionId, inst.getDefinitionId())
                        .eq(WfDefinitionVersionEntity::getVersion, inst.getVersion())
        );
        if (ver == null || ver.getGraphJson() == null || ver.getGraphJson().isBlank()) {
            return null;
        }
        try {
            WorkflowGraph graph = objectMapper.readValue(ver.getGraphJson(), WorkflowGraph.class);
            return graph != null ? graph.findNode(nodeId) : null;
        } catch (Exception ex) {
            log.warn("监听器重放时解析流程版本流程图快照失败: definitionId={}, version={}, error={}",
                    inst.getDefinitionId(), inst.getVersion(), ex.getMessage());
            return null;
        }
    }

    /**
     * 使用流式 {@link JsonParser} 从截断的旧版 JSON 前缀中安全提取位于 {@code formData}/{@code variables} 之前的顶级字符串标量字段，
     * 遇到截断边界即停止，避免正则回溯风险并正确还原 JSON 转义字符。
     *
     * @param rawJson 原始或截断的请求载荷 JSON 文本
     * @return 提取出的顶级字符串标量字段映射
     */
    private Map<String, String> extractScalarPrefixFields(String rawJson) {
        Map<String, String> extracted = new LinkedHashMap<>();
        if (rawJson == null || rawJson.isBlank()) {
            return extracted;
        }
        try (JsonParser parser = objectMapper.createParser(rawJson)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return extracted;
            }
            while (true) {
                JsonToken token = parser.nextToken();
                if (token == null || token == JsonToken.END_OBJECT) {
                    break;
                }
                if (token != JsonToken.PROPERTY_NAME) {
                    break;
                }
                String fieldName = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                if (valueToken == null) {
                    break;
                }
                if (valueToken == JsonToken.VALUE_STRING) {
                    if ("nodeType".equals(fieldName)
                            || "taskId".equals(fieldName)
                            || "operatorId".equals(fieldName)
                            || "operatorName".equals(fieldName)
                            || "comment".equals(fieldName)) {
                        extracted.put(fieldName, parser.getString());
                    }
                } else if (valueToken == JsonToken.START_OBJECT || valueToken == JsonToken.START_ARRAY) {
                    parser.skipChildren();
                }
            }
        } catch (Exception ex) {
            log.debug("流式提取截断 JSON 前缀标量字段到达截断边界，停止继续解析: {}", ex.getMessage());
        }
        return extracted;
    }

    /**
     * 将字符串按最大长度安全截断，超出部分追加截断标记。
     *
     * @param s      原始字符串
     * @param maxLen 允许的最大长度
     * @return 截断后的字符串
     */
    private String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...(truncated)";
    }
}
