package com.cudx.agent.admin;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * CUDX 平台控制面微服务启动类。
 * <p>
 * 负责维护多模型供应商与模型定义（OpenAI 兼容 / 本地 Ollama）、Skill 管理中心及 Prompt 配置。
 */
@SpringBootApplication
public class CudxPlatformAdminApplication {
    public static void main(String[] args) {
        SpringApplication.run(CudxPlatformAdminApplication.class, args);
    }
}
