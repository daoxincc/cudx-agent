package com.cudx.cloud.runtime;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

/**
 * CUDX Agent 核心执行引擎微服务启动类。
 * <p>
 * 负责多模型动态路由、SSE 流式对话、会话与记忆管理，以及后续 ReactAgent / StateGraph 自主工具编排。
 */
@EnableScheduling
@SpringBootApplication
@MapperScan("com.cudx.cloud.runtime.**.mapper")
public class CudxAgentRuntimeApplication {

    /**
     * 微服务主入口方法。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(CudxAgentRuntimeApplication.class, args);
    }

    /**
     * 提供具备 Spring Cloud LoadBalancer 能力的 RestClient.Builder，
     * 用于通过 Nacos 服务名（如 http://cudx-platform-admin）发起跨微服务调用。
     *
     * @return 支持客户端负载均衡的 RestClient.Builder 实例
     */
    @Bean
    @LoadBalanced
    public RestClient.Builder loadBalancedRestClientBuilder() {
        return RestClient.builder();
    }
}
