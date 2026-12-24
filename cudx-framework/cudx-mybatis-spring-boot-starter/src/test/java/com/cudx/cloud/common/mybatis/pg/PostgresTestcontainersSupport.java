package com.cudx.cloud.common.mybatis.pg;

import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * PostgreSQL 18 Testcontainers 集成测试统一基类（Singleton Container 模式）。
 * <p>
 * 默认在 Docker 可用时启动 {@code pgvector/pgvector:pg18} 容器（与 {@code deploy/postgres/init.sql}
 * 的 PostgreSQL 18 {@code uuidv7()} 及 {@code pgvector} / {@code pg_trgm} 扩展完全一致）；
 * 若宿主机无 Docker 环境，可通过系统属性 {@code -Dcudx.pg.test.url} 指向独立 PostgreSQL 18 测试库，
 * 两者均不可用时由 {@link EnabledIf} 优雅跳过，不阻塞常规单元测试。
 */
@ExtendWith(PostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = PgTestApplication.class,
        properties = {
                "cudx.mybatis.p6spy.enabled=false",
                "spring.flyway.enabled=false",
                "spring.main.banner-mode=off"
        }
)
public abstract class PostgresTestcontainersSupport {

    /** 集成测试使用的专属 Schema 名称。 */
    protected static final String TEST_SCHEMA = "cudx_tc_suite";

    private static final Logger log = LoggerFactory.getLogger(PostgresTestcontainersSupport.class);

    private static final String EXTERNAL_URL_PROP = "cudx.pg.test.url";
    private static final String EXTERNAL_USER_PROP = "cudx.pg.test.username";
    private static final String EXTERNAL_PASS_PROP = "cudx.pg.test.password";

    private static volatile PostgreSQLContainer postgresContainer;
    private static volatile Boolean dockerAvailableCache;

    /**
     * 判断当前运行环境是否具备可执行 PostgreSQL 集成测试的容器或外部库。
     *
     * @return Docker 可用或显式配置了外部测试库地址时返回 {@code true}
     */
    public static boolean isDatabaseAvailable() {
        if (hasExternalDatabase()) {
            return true;
        }
        return isDockerAvailable();
    }

    /**
     * 判断 Docker 守护进程是否可用（结果进程内缓存，避免重复探测）。
     *
     * @return Docker 可用返回 {@code true}
     */
    public static boolean isDockerAvailable() {
        if (dockerAvailableCache != null) {
            return dockerAvailableCache;
        }
        synchronized (PostgresTestcontainersSupport.class) {
            if (dockerAvailableCache == null) {
                try {
                    dockerAvailableCache = DockerClientFactory.instance().isDockerAvailable();
                } catch (Exception ex) {
                    dockerAvailableCache = false;
                }
            }
            return dockerAvailableCache;
        }
    }

    /**
     * 是否通过系统属性显式指定了外部 PostgreSQL 18 测试库。
     *
     * @return 已配置外部 JDBC URL 返回 {@code true}
     */
    protected static boolean hasExternalDatabase() {
        String url = System.getProperty(EXTERNAL_URL_PROP);
        return url != null && !url.isBlank();
    }

    /**
     * 获取并懒启动全局复用的 PostgreSQL 18 Testcontainers 实例。
     *
     * @return 已启动的 {@link PostgreSQLContainer}
     */
    protected static PostgreSQLContainer getOrStartContainer() {
        if (postgresContainer == null) {
            synchronized (PostgresTestcontainersSupport.class) {
                if (postgresContainer == null) {
                    DockerImageName image = DockerImageName.parse("pgvector/pgvector:pg18")
                            .asCompatibleSubstituteFor("postgres");
                    PostgreSQLContainer container = new PostgreSQLContainer(image)
                            .withDatabaseName("cudx_test")
                            .withUsername("cudx_test")
                            .withPassword("cudx_test");
                    container.start();
                    postgresContainer = container;
                }
            }
        }
        return postgresContainer;
    }

    /**
     * 获取当前测试数据库的 JDBC URL。
     *
     * @return JDBC URL
     */
    protected static String jdbcUrl() {
        return hasExternalDatabase()
                ? System.getProperty(EXTERNAL_URL_PROP).trim()
                : getOrStartContainer().getJdbcUrl();
    }

    /**
     * 获取当前测试数据库的用户名。
     *
     * @return 数据库用户名
     */
    protected static String jdbcUsername() {
        return hasExternalDatabase()
                ? System.getProperty(EXTERNAL_USER_PROP, "postgres")
                : getOrStartContainer().getUsername();
    }

    /**
     * 获取当前测试数据库的密码。
     *
     * @return 数据库密码
     */
    protected static String jdbcPassword() {
        return hasExternalDatabase()
                ? System.getProperty(EXTERNAL_PASS_PROP, "postgres")
                : getOrStartContainer().getPassword();
    }

    /**
     * 将 Testcontainers（或外部测试库）连接信息动态注入 Spring Boot 上下文，并初始化测试表结构。
     *
     * @param registry Spring 动态属性注册器
     */
    @DynamicPropertySource
    static void registerDataSourceProperties(DynamicPropertyRegistry registry) {
        String url = jdbcUrl();
        String username = jdbcUsername();
        String password = jdbcPassword();
        ensureTestSchemaInitialized(url, username, password);

        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "16");
    }

    /**
     * 幂等初始化测试用 Schema 与业务测试表（严格无物理外键、PostgreSQL 18 原生 {@code uuidv7()} 主键）。
     *
     * @param url      JDBC URL
     * @param username 数据库用户名
     * @param password 数据库密码
     */
    private static void ensureTestSchemaInitialized(String url, String username, String password) {
        String ddl = """
                CREATE SCHEMA IF NOT EXISTS cudx_tc_suite;

                CREATE TABLE IF NOT EXISTS cudx_tc_suite.pg_test_record (
                    id          UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id   VARCHAR(64)  NOT NULL,
                    org_id      UUID,
                    created_by  VARCHAR(64)  NOT NULL,
                    title       VARCHAR(128) NOT NULL,
                    status      VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
                    priority    INT          NOT NULL DEFAULT 0,
                    retry_count INT          NOT NULL DEFAULT 0,
                    payload     JSONB,
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS cudx_tc_suite.pg_test_detail (
                    id          UUID         PRIMARY KEY DEFAULT uuidv7(),
                    record_id   UUID         NOT NULL,
                    tenant_id   VARCHAR(64)  NOT NULL,
                    note        VARCHAR(256) NOT NULL,
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to initialize cudx_tc_suite schema", ex);
        }
        if (hasExternalDatabase()) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try (Connection conn = DriverManager.getConnection(url, username, password);
                     Statement stmt = conn.createStatement()) {
                    stmt.execute("DROP SCHEMA IF EXISTS cudx_tc_suite CASCADE");
                } catch (SQLException ex) {
                    log.debug("Skipped external test schema cleanup on shutdown: {}", ex.getMessage());
                }
            }, "cudx-tc-suite-cleanup"));
        }
    }
}
