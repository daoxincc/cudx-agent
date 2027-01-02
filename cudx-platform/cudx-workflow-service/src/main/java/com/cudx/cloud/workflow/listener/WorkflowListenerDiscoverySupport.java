package com.cudx.cloud.workflow.listener;

import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerHandlerMeta;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerMetadataPostProcessor;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * 工作流业务监听器服务与外部集成端点发现协作者。
 * <p>
 * 负责基于服务注册元数据筛选已接入工作流监听器 SDK 的内部微服务，
 * 拉取处理器元数据列表，以及查询外部接口集成中心已启用的 REST / SOAP 接口摘要。
 */
@Slf4j
final class WorkflowListenerDiscoverySupport {

    private final RestClient.Builder loadBalancedRestClientBuilder;
    private final DiscoveryClient discoveryClient;
    private final IntegrationClient integrationClient;

    /**
     * 构造服务与端点发现协作者。
     *
     * @param loadBalancedRestClientBuilder 负载均衡 RestClient 构建器
     * @param discoveryClient               服务发现客户端
     * @param integrationClient             外部集成中心客户端
     */
    WorkflowListenerDiscoverySupport(
            RestClient.Builder loadBalancedRestClientBuilder,
            DiscoveryClient discoveryClient,
            IntegrationClient integrationClient
    ) {
        this.loadBalancedRestClientBuilder = loadBalancedRestClientBuilder;
        this.discoveryClient = discoveryClient;
        this.integrationClient = integrationClient;
    }

    /**
     * 获取当前注册中心中已接入工作流监听器 SDK 的业务微服务名称列表。
     *
     * @return 排序后的微服务名列表
     */
    List<String> listRegisteredServices() {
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
    List<WorkflowListenerHandlerMeta> listServiceHandlers(String serviceName) {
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
     * 拉取外部接口集成中心中所有启用状态的 REST / SOAP 接口摘要列表。
     *
     * @param tenantId 租户 ID
     * @return 外部接口摘要列表
     */
    List<IntegrationEndpointSummary> listIntegrationEndpoints(String tenantId) {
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
}
