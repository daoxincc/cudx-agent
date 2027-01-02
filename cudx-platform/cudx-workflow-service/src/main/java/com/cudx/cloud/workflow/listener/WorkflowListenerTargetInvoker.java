package com.cudx.cloud.workflow.listener;

import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerTargetType;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerResult;
import com.cudx.cloud.common.api.R;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.EOFException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/**
 * 工作流业务监听器目标执行器。
 * <p>
 * 负责将监听事件路由调用至平台内部微服务（{@code SERVICE}）或外部接口集成中心（{@code INTEGRATION}），
 * 并精确区分明确失败与响应超时/网关 502/504 等结果不确定态。
 */
@Slf4j
final class WorkflowListenerTargetInvoker {

    private final RestClient.Builder loadBalancedRestClientBuilder;
    private final IntegrationClient integrationClient;

    /**
     * 构造监听器目标执行器。
     *
     * @param loadBalancedRestClientBuilder 负载均衡 RestClient 构建器
     * @param integrationClient             外部集成中心客户端
     */
    WorkflowListenerTargetInvoker(
            RestClient.Builder loadBalancedRestClientBuilder,
            IntegrationClient integrationClient
    ) {
        this.loadBalancedRestClientBuilder = loadBalancedRestClientBuilder;
        this.integrationClient = integrationClient;
    }

    /**
     * 目标监听器调用结果包装（区分确定失败与响应超时等结果不确定态）。
     *
     * @param result           业务监听执行结果
     * @param outcomeUncertain 是否属于外部可能已执行但未收到明确响应的不确定状态
     */
    record TargetInvocationOutcome(WorkflowListenerResult result, boolean outcomeUncertain) {}

    /**
     * 按监听器目标类型路由至内部微服务或外部集成接口执行调用，并标注结果是否处于不确定态。
     *
     * @param spec  监听器规格配置
     * @param event 事件载荷
     * @return 目标调用结果与确定性标记
     */
    TargetInvocationOutcome executeTargetWithOutcome(
            WorkflowListenerEventSupport.ListenerSpec spec,
            WorkflowListenerEvent event
    ) {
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
    private TargetInvocationOutcome executeInternalService(
            WorkflowListenerEventSupport.ListenerSpec spec,
            WorkflowListenerEvent event
    ) {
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
    private TargetInvocationOutcome executeIntegrationEndpoint(
            WorkflowListenerEventSupport.ListenerSpec spec,
            WorkflowListenerEvent event
    ) {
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
}
