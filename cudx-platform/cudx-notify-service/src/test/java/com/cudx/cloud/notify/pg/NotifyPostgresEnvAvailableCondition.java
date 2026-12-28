package com.cudx.cloud.notify.pg;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * JUnit 5 执行条件：存在 Docker 或显式提供 {@code -Dcudx.pg.test.url} 时启用通知中心 PostgreSQL 集成测试。
 */
public class NotifyPostgresEnvAvailableCondition implements ExecutionCondition {

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        if (NotifyServicePostgresIntegrationTest.isDatabaseAvailable()) {
            return ConditionEvaluationResult.enabled("PostgreSQL integration test environment is available");
        }
        return ConditionEvaluationResult.disabled(
                "Docker is unavailable and -Dcudx.pg.test.url is not configured; skipping PostgreSQL integration test");
    }
}
