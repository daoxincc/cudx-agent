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
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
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
import org.springframework.web.client.RestClient;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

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
            String eventId = resolveEventId(ctx, spec, specIndex);
            if (spec.execMode() == WorkflowListenerExecMode.ASYNC) {
                WorkflowListenerEvent event = buildEvent(eventId, ctx, spec, dataSnapshot);
                dispatchAsyncAfterCommit(spec, event);
            } else {
                // 若具备确定性执行作用域，先按 (tenantId, eventId) 获取事务级排他锁串行化自动续跑与手工重试；
                // 若同 (tenantId, eventId) 已有独立事务落库的 SUCCESS 审计记录，
                // 说明前一次因后续监听器 BLOCK 回滚前已真实调用成功，直接短路跳过远程调用并复用已回写变量
                if (hasDeterministicScope) {
                    lockEventIfAvailable(safeTenant, eventId);
                    WfListenerLogEntity succeededLog = findSucceededListenerLog(safeTenant, eventId);
                    if (succeededLog != null) {
                        Map<String, Object> cachedVars = extractResultVariables(eventId, succeededLog.getResponsePayload());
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
                WorkflowListenerResult result = invokeAndRecord(spec, event, true);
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
        Runnable task = UserContextHolder.wrap(() -> invokeAndRecord(spec, event, false));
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
            log.warn("Failed to list registered services from discovery client: {}", ex.getMessage());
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
            log.debug("Service '{}' has no instance declaring workflow listener capability; skipping handler fetch",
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
            log.debug("Service '{}' does not expose workflow listener handlers or is unreachable: {}",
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
            log.debug("Failed to inspect discovery metadata for service '{}': {}", serviceName, ex.getMessage());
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
            log.warn("Failed to list integration endpoints from cudx-integration-service: {}", ex.getMessage());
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
        lockEventIfAvailable(safeTenant, initialLog.getEventId());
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
        if (isUsableSucceededLog(oldLog)
                || findUsableSucceededListenerLog(safeTenant, oldLog.getEventId()) != null) {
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

        long startMs = System.currentTimeMillis();
        WorkflowListenerResult result = executeTarget(spec, event);
        long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);

        oldLog.setRetryCount((oldLog.getRetryCount() != null ? oldLog.getRetryCount() : 0) + 1);
        oldLog.setStatus(result.success()
                ? WorkflowListenerLogStatus.SUCCESS.name()
                : WorkflowListenerLogStatus.FAILED.name());
        oldLog.setRequestPayload(writeJsonSafe(event));
        oldLog.setResponsePayload(writeJsonSafe(result));
        oldLog.setErrorMessage(result.success() ? "" : (result.message() != null ? result.message() : "重试失败"));
        oldLog.setDurationMs(durationMs);
        logService.updateInNewTransaction(oldLog);
        return oldLog;
    }

    private WorkflowListenerResult invokeAndRecord(ListenerSpec spec, WorkflowListenerEvent event, boolean sync) {
        long startMs = System.currentTimeMillis();
        WorkflowListenerResult result = executeTarget(spec, event);
        long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);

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
        logEntity.setStatus(result.success()
                ? WorkflowListenerLogStatus.SUCCESS.name()
                : WorkflowListenerLogStatus.FAILED.name());
        // request_payload / response_payload 在数据库中均为 TEXT 列，保留完整 JSON 避免截断破坏结构导致重试丢失回写变量
        logEntity.setRequestPayload(writeJsonSafe(event));
        logEntity.setResponsePayload(writeJsonSafe(result));
        logEntity.setErrorMessage(result.success() ? "" : truncate(result.message(), 2000));
        logEntity.setDurationMs(durationMs);
        logEntity.setRetryCount(0);
        try {
            logService.saveInNewTransaction(logEntity);
        } catch (Exception ex) {
            log.warn("Failed to persist workflow listener log {}: {}", event.eventId(), ex.getMessage());
        }
        return result;
    }

    private WorkflowListenerResult executeTarget(ListenerSpec spec, WorkflowListenerEvent event) {
        if (spec.targetType() == WorkflowListenerTargetType.INTEGRATION) {
            return executeIntegrationEndpoint(spec, event);
        }
        return executeInternalService(spec, event);
    }

    private WorkflowListenerResult executeInternalService(ListenerSpec spec, WorkflowListenerEvent event) {
        if (spec.targetService() == null || spec.targetService().isBlank()
                || spec.handlerCode() == null || spec.handlerCode().isBlank()) {
            return WorkflowListenerResult.fail("内部服务监听配置不完整（缺少目标服务或处理器编码）");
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
                return WorkflowListenerResult.fail("目标服务返回空响应");
            }
            if (resp.code() != 200 && resp.code() != 0) {
                return WorkflowListenerResult.fail(resp.message() != null ? resp.message() : "目标服务返回错误码 " + resp.code());
            }
            return resp.data() != null ? resp.data() : WorkflowListenerResult.ok();
        } catch (Exception ex) {
            log.warn("Workflow service listener failed: service={}, handler={}, error={}",
                    spec.targetService(), spec.handlerCode(), ex.getMessage());
            return WorkflowListenerResult.fail("调用内部服务[" + spec.targetService() + "]失败：" + ex.getMessage());
        }
    }

    private WorkflowListenerResult executeIntegrationEndpoint(ListenerSpec spec, WorkflowListenerEvent event) {
        if (spec.endpointCode() == null || spec.endpointCode().isBlank()) {
            return WorkflowListenerResult.fail("外部接口监听配置不完整（缺少外部接口编码）");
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
                return WorkflowListenerResult.fail("外部接口集成中心未返回响应数据");
            }
            IntegrationInvokeResponse data = resp.data();
            if (!data.success()) {
                return WorkflowListenerResult.fail(
                        data.errorMessage() != null && !data.errorMessage().isBlank()
                                ? data.errorMessage()
                                : "外部接口调用失败（HTTP " + data.statusCode() + "）"
                );
            }
            return WorkflowListenerResult.ok(data.extractedData());
        } catch (Exception ex) {
            log.warn("Workflow integration listener failed: endpoint={}, error={}",
                    spec.endpointCode(), ex.getMessage());
            return WorkflowListenerResult.fail("调用外部接口[" + spec.endpointCode() + "]失败：" + ex.getMessage());
        }
    }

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
     * 基于确定性执行作用域计算稳定幂等 {@code eventId}；无作用域时退化为随机 UUIDv7。
     */
    private String resolveEventId(ListenerTriggerContext ctx, ListenerSpec spec, int specIndex) {
        if (ctx.executionKey() == null || ctx.executionKey().isBlank()) {
            return UuidV7Util.nextId().toString();
        }
        WfInstanceEntity inst = ctx.instance();
        String tenantId = inst.getTenantId() != null && !inst.getTenantId().isBlank()
                ? inst.getTenantId()
                : TenantConstants.DEFAULT_TENANT;
        return computeDeterministicEventId(
                new DeterministicEventScope(tenantId, inst.getId(), ctx.node().id(), ctx.executionKey().trim()),
                ctx.eventType(),
                spec,
                specIndex
        );
    }

    private record DeterministicEventScope(String tenantId, UUID instanceId, String nodeId, String executionKey) {}

    private String computeDeterministicEventId(
            DeterministicEventScope scope,
            WorkflowListenerEventType eventType,
            ListenerSpec spec,
            int specIndex
    ) {
        String seed = String.join("|",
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
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * 对指定 {@code (tenantId, eventId)} 加事务级排他咨询锁。
     */
    private void lockEventIfAvailable(String tenantId, String eventId) {
        if (logMapper != null && eventId != null && !eventId.isBlank()) {
            logMapper.lockEventExclusive(tenantId, eventId);
        }
    }

    /**
     * 查询同租户同确定性 {@code eventId} 是否已有独立事务落库的 {@code SUCCESS} 审计记录。
     * <p>
     * 若存在多条 {@code SUCCESS} 记录，优先返回响应载荷完好可解析的记录（兼容旧版截断日志手工重放修复后存在多条记录的场景）；
     * 若全部 {@code SUCCESS} 记录的响应载荷均已损坏，则返回首条损坏记录交由 {@link #extractResultVariables} 按 fail-closed 阻断。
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

    private boolean isUsableSucceededLog(WfListenerLogEntity logEntity) {
        return logEntity != null
                && WorkflowListenerLogStatus.SUCCESS.name().equalsIgnoreCase(logEntity.getStatus())
                && isResponsePayloadParsable(logEntity.getResponsePayload());
    }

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
            log.error("Corrupted response payload for succeeded listener log eventId={}: {}", eventId, ex.getMessage());
            // 已成功监听器日志（{0}）的响应载荷已损坏，无法安全恢复回写变量
            throw BusinessException.of(WorkflowErrorCode.LISTENER_RESULT_PAYLOAD_CORRUPTED, eventId);
        }
    }

    private record EventDataSnapshot(Map<String, Object> formData, Map<String, Object> variables) {}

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

    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("Failed to parse workflow listener JSON map: {}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    private String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }

    private String asString(Object val) {
        return val != null ? String.valueOf(val).trim() : "";
    }

    /**
     * 解析手工重试所需的监听事件载荷；若旧版本截断导致 {@code request_payload} 无法反序列化，
     * 则基于流程实例与发布版本快照重建完整事件载荷，打通存量双截断日志的恢复闭环。
     */
    private WorkflowListenerEvent resolveEventForRetry(String tenantId, WfListenerLogEntity oldLog) {
        try {
            return objectMapper.readValue(oldLog.getRequestPayload(), WorkflowListenerEvent.class);
        } catch (Exception parseEx) {
            WorkflowListenerEvent rebuilt = rebuildEventFromInstanceSnapshot(tenantId, oldLog);
            if (rebuilt != null) {
                log.warn("Rebuilt truncated listener request payload from instance snapshot: logId={}, eventId={}, instanceId={}",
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
            log.warn("Ambiguous listener spec for truncated log replay: logId={}, eventId={}, nodeId={}",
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

    private record ReplayMatchInput(
            String tenantId,
            WfInstanceEntity instance,
            WfListenerLogEntity oldLog,
            List<ListenerSpec> allSpecs
    ) {}

    private record SpecMatchResult(
            ListenerSpec spec,
            int specIndex,
            String executionKey,
            boolean ambiguous
    ) {}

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
     */
    private SpecMatchResult matchListenerSpecForReplay(
            ReplayMatchInput input,
            List<WfNodeExecutionEntity> nodeExecutions,
            Map<String, String> prefixFields
    ) {
        List<ListenerSpec> allSpecs = input.allSpecs();
        if (allSpecs.isEmpty()) {
            return new SpecMatchResult(null, -1, null, false);
        }
        WfListenerLogEntity oldLog = input.oldLog();
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());
        if (eventType == null) {
            return new SpecMatchResult(null, -1, null, false);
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
            return new SpecMatchResult(null, -1, null, false);
        }

        // 1. 优先用候选 executionKey（节点执行 ID / 任务 ID）与 specIndex 反向精确匹配确定性 eventId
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
            for (String execKey : candidateKeys) {
                DeterministicEventScope scope = new DeterministicEventScope(
                        input.tenantId(), input.instance().getId(), oldLog.getNodeId(), execKey);
                for (int idx : matchingIndices) {
                    String computed = computeDeterministicEventId(scope, eventType, allSpecs.get(idx), idx);
                    if (targetEventId.equals(computed)) {
                        return new SpecMatchResult(allSpecs.get(idx), idx, execKey, false);
                    }
                }
            }
        }

        // 2. 无法通过确定性 eventId 命中时，仅在唯一匹配或所有匹配项 extraParams 完全一致时放行
        if (matchingIndices.size() == 1) {
            int onlyIdx = matchingIndices.getFirst();
            return new SpecMatchResult(allSpecs.get(onlyIdx), onlyIdx, null, false);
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
            return new SpecMatchResult(null, -1, null, true);
        }
        int firstIdx = matchingIndices.getFirst();
        return new SpecMatchResult(allSpecs.get(firstIdx), firstIdx, null, false);
    }

    /**
     * 补齐因外层事务回滚尚未落库到 {@code wf_instance.variables} 的节点受控动作回执、业务回写结果与前序已成功同步监听器回写变量；
     * 若前序同步监听器存在响应载荷损坏的 {@code SUCCESS} 日志，按 fail-closed 立即阻断，强制先按序修复前序日志再重放后续日志。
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
                    input.tenantId(), input.instance().getId(), oldLog.getNodeId(), specMatch.executionKey());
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
            log.warn("Failed to parse workflow graph snapshot for listener replay: definitionId={}, version={}, error={}",
                    inst.getDefinitionId(), inst.getVersion(), ex.getMessage());
            return null;
        }
    }

    /**
     * 使用流式 {@link JsonParser} 从截断的旧版 JSON 前缀中安全提取位于 {@code formData}/{@code variables} 之前的顶级字符串标量字段，
     * 遇到截断边界即停止，避免正则回溯风险并正确还原 JSON 转义字符。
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
            log.debug("Stopped prefix scalar extraction at truncated boundary: {}", ex.getMessage());
        }
        return extracted;
    }

    private String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...(truncated)";
    }
}
