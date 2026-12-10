package com.cudx.cloud.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * CUDX Agent 统一 API 网关启动类。
 * <p>
 * 负责基于 Nacos 服务发现的动态路由、全局 CORS 跨域、SSE 流式响应透传以及后续统一鉴权与限流。
 */
@SpringBootApplication
public class CudxGatewayApplication {
    /** 网关应用启动入口。 */
    public static void main(String[] args) {
        SpringApplication.run(CudxGatewayApplication.class, args);
    }
}
