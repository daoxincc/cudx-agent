package com.cudx.cloud.auth;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * CUDX 认证授权中心启动类（标准 OAuth2 / OIDC 授权服务器）。
 */
@EnableDiscoveryClient
@MapperScan("com.cudx.cloud.auth.**.mapper")
@SpringBootApplication
public class CudxAuthApplication {

    /**
     * 服务主入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(CudxAuthApplication.class, args);
    }
}
