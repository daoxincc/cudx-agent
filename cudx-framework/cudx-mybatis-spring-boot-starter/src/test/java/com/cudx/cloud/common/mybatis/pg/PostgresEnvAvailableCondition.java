package com.cudx.cloud.common.mybatis.pg;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * JUnit 5 执行前置守卫：在 Spring 上下文启动之前检测 Docker（Testcontainers）或外部 PostgreSQL 测试库是否可用；
 * 两者均不可用时优雅跳过测试，确保无 Docker 开发机上的常规 {@code mvn test} 不受影响。
 */
public class PostgresEnvAvailableCondition implements ExecutionCondition {

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        if (PostgresTestcontainersSupport.isDatabaseAvailable()) {
            return ConditionEvaluationResult.enabled("PostgreSQL Testcontainers 或外部测试库可用");
        }
        return ConditionEvaluationResult.disabled(
                "未检测到可用 Docker 环境且未配置 -Dcudx.pg.test.url，跳过 PostgreSQL Testcontainers 集成测试");
    }
}
