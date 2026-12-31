package com.cudx.cloud.workflow.pg;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import lombok.extern.slf4j.Slf4j;

/**
 * JUnit 5 执行条件：存在 Docker 或显式提供 {@code -Dcudx.pg.test.url} 时启用工作流 PostgreSQL 集成测试。
 */
@Slf4j
public class WorkflowPostgresEnvAvailableCondition implements ExecutionCondition {

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    /**
     * 优先使用显式指定的独立测试库，未指定时再探测容器环境。
     *
     * @return 是否可执行数据库集成测试
     */
    private static boolean isDatabaseAvailable() {
        if (!EXTERNAL_URL.isBlank()) {
            return true;
        }
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Exception ex) {
            log.debug("探测工作流测试容器环境失败", ex);
            return false;
        }
    }

    /** 各测试套件按自身用例准备独立测试表。 */
    @FunctionalInterface
    interface SchemaInitializer {
        /**
         * 初始化测试表。
         *
         * @param url 测试库地址
         * @param username 用户名
         * @param password 密码
         */
        void initialize(String url, String username, String password);
    }

    /**
     * 环境检查与数据源注册共用同一配置，显式指定测试库后无需启动容器。
     *
     * @param registry 动态属性注册器
     * @param database 测试容器数据库名
     * @param initializer 测试表初始化方法
     */
    static void registerDatabase(DynamicPropertyRegistry registry, String database, SchemaInitializer initializer) {
        String url;
        String username;
        String password;
        if (!EXTERNAL_URL.isBlank()) {
            url = EXTERNAL_URL;
            username = EXTERNAL_USER;
            password = EXTERNAL_PASS;
        } else {
            DockerImageName image = DockerImageName.parse("pgvector/pgvector:pg18")
                    .asCompatibleSubstituteFor("postgres");
            PostgreSQLContainer container = new PostgreSQLContainer(image)
                    .withDatabaseName(database)
                    .withUsername("cudx")
                    .withPassword("cudx123456");
            container.start();
            url = container.getJdbcUrl();
            username = container.getUsername();
            password = container.getPassword();
        }
        initializer.initialize(url, username, password);
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        if (isDatabaseAvailable()) {
            return ConditionEvaluationResult.enabled("PostgreSQL integration test environment is available");
        }
        return ConditionEvaluationResult.disabled(
                "Docker is unavailable and -Dcudx.pg.test.url is not configured; skipping PostgreSQL integration test");
    }
}
