package com.cudx.cloud.admin;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * CUDX 平台控制面微服务启动类。
 * <p>
 * 负责维护多模型供应商与模型定义（OpenAI 兼容 / 本地 Ollama）、Skill 管理中心及 Prompt 配置。
 */
@SpringBootApplication
@MapperScan("com.cudx.cloud.admin.**.mapper")
public class CudxPlatformAdminApplication {

    /**
     * 应用程序入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(CudxPlatformAdminApplication.class, args);
    }
}
