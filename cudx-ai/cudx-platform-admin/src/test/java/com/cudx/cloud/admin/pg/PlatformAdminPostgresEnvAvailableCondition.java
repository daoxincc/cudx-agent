package com.cudx.cloud.admin.pg;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.DockerClientFactory;

/**
 * JUnit 5 执行条件：存在 Docker 或显式提供 {@code -Dcudx.pg.test.url} 时启用 AI 平台治理 PostgreSQL 集成测试。
 */
public class PlatformAdminPostgresEnvAvailableCondition implements ExecutionCondition {

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        if (!System.getProperty("cudx.pg.test.url", "").isBlank() || DockerClientFactory.instance().isDockerAvailable()) {
            return ConditionEvaluationResult.enabled("PostgreSQL integration test environment is available");
        }
        return ConditionEvaluationResult.disabled(
                "Docker is unavailable and -Dcudx.pg.test.url is not configured; skipping PostgreSQL integration test");
    }
}
