package com.cudx.cloud.system;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 系统管理微服务启动类，负责启动 RBAC、组织机构与认证服务并扫描 MyBatis Mapper。
 */
@SpringBootApplication
@MapperScan("com.cudx.cloud.system.**.mapper")
public class CudxSystemServiceApplication {

    /**
     * 应用程序入口。
     *
     * @param args 启动命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(CudxSystemServiceApplication.class, args);
    }
}
