package com.cudx.cloud.workflow;

import com.cudx.cloud.api.admin.client.PlatformAdminClient;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * CUDX 统一 DAG 工作流引擎服务启动类。
 */
@SpringBootApplication
@EnableDiscoveryClient
@MapperScan("com.cudx.cloud.workflow.mapper")
public class CudxWorkflowApplication {

    /**
     * 服务主入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(CudxWorkflowApplication.class, args);
    }

    /**
     * 提供支持 Nacos 负载均衡的 RestClient.Builder。
     *
     * @return 负载均衡 RestClient 构建器
     */
    @Bean
    @LoadBalanced
    public RestClient.Builder loadBalancedRestClientBuilder() {
        return RestClient.builder();
    }

    /**
     * 注册声明式 PlatformAdminClient（用于 AI_LLM 节点获取模型运行期配置）。
     *
     * @param builder 负载均衡 RestClient 构建器
     * @return 平台模型管理客户端代理
     */
    @Bean
    public PlatformAdminClient platformAdminClient(@LoadBalanced RestClient.Builder builder) {
        RestClient client = builder.clone().baseUrl("http://cudx-platform-admin").build();
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client))
                .build()
                .createClient(PlatformAdminClient.class);
    }

    /**
     * 注册声明式 IntegrationClient（用于工作流业务监听调用外部接口集成中心）。
     *
     * @param builder 负载均衡 RestClient 构建器
     * @return 外部接口集成中心客户端代理
     */
    @Bean
    public IntegrationClient integrationClient(@LoadBalanced RestClient.Builder builder) {
        RestClient client = builder.clone().baseUrl("http://cudx-integration-service").build();
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client))
                .build()
                .createClient(IntegrationClient.class);
    }
}
