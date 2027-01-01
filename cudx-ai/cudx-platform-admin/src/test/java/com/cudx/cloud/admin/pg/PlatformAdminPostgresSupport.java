package com.cudx.cloud.admin.pg;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

/** 管理服务实库测试共用隔离数据源，按生产初始化脚本创建所需表与唯一约束。 */
abstract class PlatformAdminPostgresSupport {

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    /**
     * 注册独立测试数据源，避免不同测试类因建表次序不同而缺列。
     *
     * @param registry 测试上下文配置
     */
    @DynamicPropertySource
    static void registerDatasourceProperties(DynamicPropertyRegistry registry) {
        String url;
        String username;
        String password;
        if (!EXTERNAL_URL.isBlank()) {
            url = EXTERNAL_URL;
            username = EXTERNAL_USER;
            password = EXTERNAL_PASS;
        } else {
            if (pgContainer == null) {
                DockerImageName image = DockerImageName.parse("pgvector/pgvector:pg18")
                        .asCompatibleSubstituteFor("postgres");
                pgContainer = new PostgreSQLContainer(image)
                        .withDatabaseName("cudx_admin_pg_it")
                        .withUsername("cudx")
                        .withPassword("cudx123456");
                pgContainer.start();
            }
            url = pgContainer.getJdbcUrl();
            username = pgContainer.getUsername();
            password = pgContainer.getPassword();
        }
        ensureTablesInitialized(url, username, password);
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    /**
     * 仅提取测试依赖的建表和索引语句，不执行全库迁移及种子数据。
     *
     * @param url 测试库地址
     * @param username 测试账号
     * @param password 测试密码
     */
    private static void ensureTablesInitialized(String url, String username, String password) {
        try (var connection = DriverManager.getConnection(url, username, password);
             var statement = connection.createStatement()) {
            String sql = Files.readString(Path.of("../../deploy/postgres/init.sql"));
            connection.setAutoCommit(false);
            statement.execute("CREATE SCHEMA IF NOT EXISTS platform_admin");
            for (String table : List.of("model_provider", "model_definition", "model_config_snapshot",
                    "release_candidate_bundle", "eval_run", "agent_trace_receipt", "agent_app",
                    "agent_app_version", "agent_app_version_asset", "role_asset_grant",
                    "ai_token_usage_ledger", "prompt_template", "prompt_version")) {
                statement.execute(extract(sql, "CREATE TABLE IF NOT EXISTS platform_admin." + table + " ("));
            }
            for (String index : List.of("uk_model_config_snapshot_rev", "uk_release_bundle_pilot_version",
                    "uk_release_bundle_active_pilot", "uk_agent_trace_receipt_trace", "uk_agent_app_version_published_no")) {
                statement.execute(extract(sql, "CREATE UNIQUE INDEX IF NOT EXISTS " + index));
            }
            connection.commit();
        } catch (IOException | SQLException ex) {
            throw new IllegalStateException("初始化管理服务测试库失败", ex);
        }
    }

    /**
     * 提取以分号结尾的单条建表或索引语句。
     *
     * @param sql 初始化脚本
     * @param prefix 语句开头
     * @return 完整语句
     */
    private static String extract(String sql, String prefix) {
        int start = sql.indexOf(prefix);
        int end = sql.indexOf(';', start);
        if (start < 0 || end < 0) {
            throw new IllegalStateException("测试依赖的表或索引未找到：" + prefix);
        }
        return sql.substring(start, end + 1);
    }
}
