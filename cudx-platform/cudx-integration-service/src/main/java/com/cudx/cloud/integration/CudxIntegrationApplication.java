package com.cudx.cloud.integration;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * CUDX 外部接口管理与多协议集成中心启动类。
 */
@SpringBootApplication
@EnableDiscoveryClient
@MapperScan("com.cudx.cloud.integration.mapper")
public class CudxIntegrationApplication {

    /**
     * 服务主入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(CudxIntegrationApplication.class, args);
    }
}
