package com.cudx.cloud.common.mybatis.pg;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PostgreSQL Testcontainers 集成测试：验证 Flyway 版本化数据库迁移全生命周期
 * 以及项目真实 {@code deploy/postgres/init.sql} 在全新 PostgreSQL 18（pgvector）上的幂等迁移。
 */
class PostgresMigrationTest extends PostgresTestcontainersSupport {

    private static final String FLYWAY_SCHEMA = "cudx_tc_flyway";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Flyway 顺序执行 V1/V2/V3 迁移、重复执行幂等、并可检测历史脚本校验和篡改")
    void flywayMigration_appliesVersionsIdempotentlyAndDetectsChecksumTampering() {
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + FLYWAY_SCHEMA + " CASCADE");
        jdbcTemplate.execute("CREATE SCHEMA " + FLYWAY_SCHEMA);

        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl(), jdbcUsername(), jdbcPassword())
                .schemas(FLYWAY_SCHEMA)
                .defaultSchema(FLYWAY_SCHEMA)
                .locations("classpath:db/migration/pgtest")
                .load();

        MigrateResult firstRun = flyway.migrate();
        assertEquals(3, firstRun.migrationsExecuted, "首次迁移应顺序执行 V1、V2、V3 三个版本");
        assertEquals("3", firstRun.targetSchemaVersion);

        MigrationInfo[] applied = flyway.info().applied();
        assertEquals(3, applied.length);
        for (MigrationInfo info : applied) {
            assertEquals(MigrationState.SUCCESS, info.getState());
        }

        // 验证 V3 种子数据与 V2 新增的 JSONB 列均已正确落库
        Integer seedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + FLYWAY_SCHEMA + ".migration_audit_item WHERE metadata->>'source' = 'flyway'",
                Integer.class);
        assertEquals(2, seedCount);

        // 二次执行应完全幂等，无新增迁移
        MigrateResult secondRun = flyway.migrate();
        assertEquals(0, secondRun.migrationsExecuted, "重复执行 Flyway migrate 应幂等且不再执行已应用版本");
        flyway.validate();

        // 模拟篡改历史表中的校验和，Flyway validate 必须拦截并抛出 FlywayValidateException
        jdbcTemplate.update(
                "UPDATE " + FLYWAY_SCHEMA + ".flyway_schema_history SET checksum = checksum + 999 WHERE version = '2'");
        assertThrows(FlywayValidateException.class, flyway::validate,
                "篡改已执行迁移校验和后，Flyway validate 必须失败");

        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + FLYWAY_SCHEMA + " CASCADE");
    }

    @Test
    @DisplayName("项目真实 deploy/postgres/init.sql 在 PostgreSQL 18 容器中连续执行两次完全幂等无报错")
    void projectInitSql_executesCleanlyAndIdempotentlyOnPostgres18() throws Exception {
        // 仅在独立 Testcontainers 容器中执行全量 init.sql，避免污染任何外部共享开发库
        if (hasExternalDatabase()) {
            return;
        }
        Path initSqlPath = resolveInitSqlPath();
        assertTrue(Files.exists(initSqlPath), "应能定位到项目根目录 deploy/postgres/init.sql: " + initSqlPath);
        String initSql = Files.readString(initSqlPath, StandardCharsets.UTF_8);

        try (Connection conn = DriverManager.getConnection(jdbcUrl(), jdbcUsername(), jdbcPassword());
             Statement stmt = conn.createStatement()) {
            stmt.execute(initSql);
        }

        Integer providerSeedBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM system_admin.sys_permission", Integer.class);
        assertNotNull(providerSeedBefore);
        assertTrue(providerSeedBefore > 0, "init.sql 应初始化系统权限种子数据");

        // 第二次重复执行必须完全幂等（无主键冲突、无重复菜单、无 DDL 报错）
        try (Connection conn = DriverManager.getConnection(jdbcUrl(), jdbcUsername(), jdbcPassword());
             Statement stmt = conn.createStatement()) {
            stmt.execute(initSql);
        }

        Integer providerSeedAfter = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM system_admin.sys_permission", Integer.class);
        assertEquals(providerSeedBefore, providerSeedAfter, "重复执行 init.sql 后权限种子行数应保持完全一致");

        List<String> schemas = jdbcTemplate.queryForList(
                "SELECT schema_name FROM information_schema.schemata "
                        + "WHERE schema_name IN ('platform_admin','system_admin','agent_runtime','retrieval',"
                        + "'audit_center','file_storage','auth_center','notify_center','job_center','workflow_center')",
                String.class);
        assertEquals(10, schemas.size(), "全部 10 个微服务逻辑 Schema 必须就绪");
    }

    /**
     * 向上遍历目录定位仓库根目录的 {@code deploy/postgres/init.sql}。
     *
     * @return {@code init.sql} 路径
     * @throws IOException 无法解析工作目录时抛出
     */
    private Path resolveInitSqlPath() throws IOException {
        Path current = Path.of("").toAbsolutePath().normalize();
        for (int i = 0; i < 6 && current != null; i++) {
            Path candidate = current.resolve("deploy/postgres/init.sql");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        return Path.of("deploy/postgres/init.sql").toAbsolutePath();
    }
}
