package com.cudx.cloud.workflow;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

/**
 * CUDX 统一 DAG 工作流引擎服务启动类。
 * <p>
 * 内部 {@code @HttpExchange} 客户端（如 {@code WorkflowAiExecutionClient}、{@code IntegrationClient}）
 * 统一由 {@code cudx-common} 的 {@code ServiceClientConfig} 自动扫描装配并透传用户上下文。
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
     * 提供支持负载均衡的 RestClient.Builder（供工作流动态能力调用使用）。
     *
     * @return 负载均衡 RestClient 构建器
     */
    @Bean
    @LoadBalanced
    public RestClient.Builder loadBalancedRestClientBuilder() {
        return RestClient.builder();
    }
}
