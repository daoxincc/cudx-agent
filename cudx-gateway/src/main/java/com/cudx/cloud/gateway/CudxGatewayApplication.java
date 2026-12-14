package com.cudx.cloud.gateway;

import com.cudx.cloud.gateway.crypto.GatewayCryptoProperties;
import com.cudx.cloud.gateway.security.GatewayAuthProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * CUDX Agent 统一 API 网关启动类。
 * <p>
 * 负责基于 Nacos 服务发现的动态路由、全局 CORS 跨域、SSE 流式响应透传、统一鉴权以及传输层字段加解密。
 */
@SpringBootApplication
@EnableConfigurationProperties({GatewayAuthProperties.class, GatewayCryptoProperties.class})
public class CudxGatewayApplication {
    /** 网关应用启动入口。 */
    public static void main(String[] args) {
        SpringApplication.run(CudxGatewayApplication.class, args);
    }
}
