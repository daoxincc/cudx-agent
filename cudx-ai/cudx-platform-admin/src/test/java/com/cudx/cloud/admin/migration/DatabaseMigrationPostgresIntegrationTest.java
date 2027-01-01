package com.cudx.cloud.admin.migration;

import org.testcontainers.DockerClientFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.containers.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.images.builder.Transferable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 PostgreSQL 18 容器化迁移集成测试（覆盖 DB-01 与 DEP-01）。
 * <p>
 * 验证：
 * 1. 空库单事务执行 {@code deploy/postgres/init.sql} 零错误通过；
 * 2. 存量旧库（含 {@code granted_by} 列、历史重复正式版本号、缺失 Wave 1 新增列、发布指针与资产关联）
 *    执行 {@code deploy/postgres/init.sql} 单事务原地升级成功，发布指针与资产关联保持原主键无损，且重编号映射完整落库；
 * 3. 重复执行 {@code deploy/postgres/init.sql} 幂等成功；
 * 4. 迁移脚本出错时 {@code ON_ERROR_STOP=1} 返回非零退出码并整体回滚。
 */
@EnabledIf(value = "dockerAvailable", disabledReason = "完整迁移测试需要独立容器与 psql")
class DatabaseMigrationPostgresIntegrationTest {

    private static final Path REPO_ROOT = Path.of("").toAbsolutePath().getParent().getParent();
    private static final Path INIT_SQL = REPO_ROOT.resolve("deploy/postgres/init.sql");

    @Test
    void shouldInitializeFreshDbAndUpgradeLegacySchemaIdempotentlyWithRollbackOnFailure() throws Exception {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer(
                DockerImageName.parse("pgvector/pgvector:pg18").asCompatibleSubstituteFor("postgres")
        )
                .withDatabaseName("cudx_mig_test")
                .withUsername("cudx")
                .withPassword("cudx_test_pwd")
                .withCopyFileToContainer(MountableFile.forHostPath(INIT_SQL), "/sql/init.sql")) {
            postgres.start();

            // 1. 空库单事务初始化 init.sql（脚本自身包含 BEGIN; ... COMMIT; 事务边界）
            Container.ExecResult initRes = postgres.execInContainer(
                    "psql", "-U", "cudx", "-d", "cudx_mig_test", "-v", "ON_ERROR_STOP=1", "-f", "/sql/init.sql");
            assertEquals(0, initRes.getExitCode(), "init.sql failed: " + initRes.getStderr());

            // 2. 在独立旧库 legacy_db 中构造旧 Schema（含 granted_by 旧列、无唯一索引、重复正式版本号、发布指针与资产关联）
            Container.ExecResult createLegacy = postgres.execInContainer(
                    "psql", "-U", "cudx", "-d", "postgres", "-v", "ON_ERROR_STOP=1",
                    "-c", "CREATE DATABASE legacy_db;");
            assertEquals(0, createLegacy.getExitCode(), createLegacy.getStderr());

            Container.ExecResult seedLegacy = postgres.execInContainer(
                    "psql", "-U", "cudx", "-d", "legacy_db", "-v", "ON_ERROR_STOP=1", "-f", "/sql/init.sql");
            assertEquals(0, seedLegacy.getExitCode(), seedLegacy.getStderr());

            UUID appId = UUID.randomUUID();
            UUID publishedVerId = UUID.randomUUID();
            UUID duplicateVerId = UUID.randomUUID();

            String jdbcLegacyUrl = postgres.getJdbcUrl().replace("cudx_mig_test", "legacy_db");
            try (Connection conn = DriverManager.getConnection(jdbcLegacyUrl, postgres.getUsername(), postgres.getPassword());
                 Statement st = conn.createStatement()) {
                // 回退到旧版 Schema 形态：删唯一索引、删新列与新表、将 created_by 改回 granted_by
                st.execute("DROP INDEX IF EXISTS platform_admin.uk_agent_app_version_published_no");
                st.execute("DROP TABLE IF EXISTS platform_admin.agent_app_version_renumber_log");
                st.execute("ALTER TABLE platform_admin.role_asset_grant RENAME COLUMN created_by TO granted_by");
                st.execute("ALTER TABLE system_admin.sys_role_skill_grant RENAME COLUMN created_by TO granted_by");
                st.execute("ALTER TABLE job_center.job_info DROP COLUMN IF EXISTS schedule_version");
                st.execute("DROP TABLE IF EXISTS file_storage.file_gc_task");
                st.execute("ALTER TABLE integration_center.int_invoke_log DROP COLUMN IF EXISTS sanitized_flag");
                st.execute("ALTER TABLE integration_center.int_invoke_log DROP COLUMN IF EXISTS has_extra_headers");
                st.execute("ALTER TABLE integration_center.int_endpoint DROP COLUMN IF EXISTS controlled_write_action");
                st.execute("ALTER TABLE workflow_center.wf_instance DROP COLUMN IF EXISTS request_id");
                st.execute("ALTER TABLE workflow_center.wf_instance DROP COLUMN IF EXISTS request_digest");
                st.execute("ALTER TABLE workflow_center.wf_instance DROP COLUMN IF EXISTS frozen_dependencies");
                st.execute("ALTER TABLE workflow_center.wf_task DROP COLUMN IF EXISTS action_id");
                st.execute("ALTER TABLE workflow_center.wf_task DROP COLUMN IF EXISTS remind_at");
                st.execute("ALTER TABLE workflow_center.wf_controlled_action DROP COLUMN IF EXISTS source_agent_app_id");
                st.execute("ALTER TABLE platform_admin.model_definition DROP COLUMN IF EXISTS config_revision");

                // 制造历史重复正式版本（两条均为 version_no = 1），其中 publishedVerId 为发布指针指向版本
                st.execute("INSERT INTO platform_admin.agent_app (id, tenant_id, app_code, name, published_version_id) "
                        + "VALUES ('" + appId + "', 'default', 'legacy-dup-app', '历史重复应用', '" + publishedVerId + "')");
                st.execute("INSERT INTO platform_admin.agent_app_version (id, tenant_id, app_id, version_no, is_draft, published_at) "
                        + "VALUES ('" + publishedVerId + "', 'default', '" + appId + "', 1, FALSE, NOW() - INTERVAL '2 hours'), "
                        + "('" + duplicateVerId + "', 'default', '" + appId + "', 1, FALSE, NOW() - INTERVAL '1 hour')");
                st.execute("INSERT INTO platform_admin.agent_app_version_asset (tenant_id, app_id, version_id, asset_type, asset_id) "
                        + "VALUES ('default', '" + appId + "', '" + publishedVerId + "', 'TOOL', 'tool-a'), "
                        + "('default', '" + appId + "', '" + duplicateVerId + "', 'TOOL', 'tool-b')");
            }

            // 在真实升级脚本提交前插入可识别错误，不能依赖 psql 额外开启事务。
            String script = Files.readString(INIT_SQL);
            int commit = script.lastIndexOf("\nCOMMIT;");
            assertTrue(commit > 0);
            String broken = script.substring(0, commit)
                    + "\nDO $$ BEGIN RAISE EXCEPTION 'migration_rollback_probe'; END $$;\n"
                    + script.substring(commit);
            postgres.copyFileToContainer(Transferable.of(broken), "/sql/failing.sql");
            Container.ExecResult failure = postgres.execInContainer(
                    "psql", "-U", "cudx", "-d", "legacy_db", "-v", "ON_ERROR_STOP=1", "-f", "/sql/failing.sql");
            assertNotEquals(0, failure.getExitCode());
            assertTrue(failure.getStderr().contains("migration_rollback_probe"), failure.getStderr());
            try (Connection conn = DriverManager.getConnection(jdbcLegacyUrl, postgres.getUsername(), postgres.getPassword());
                 Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("""
                         SELECT version_no, to_regclass('platform_admin.agent_app_version_renumber_log') IS NULL AS reverted
                         FROM platform_admin.agent_app_version WHERE id = '%s'
                         """.formatted(duplicateVerId))) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt("version_no"));
                assertTrue(rs.getBoolean("reverted"));
            }

            // 3. 执行单一真相源 init.sql 单事务原地升级（脚本自身包含 BEGIN; ... COMMIT;）
            Container.ExecResult migRes1 = postgres.execInContainer(
                    "psql", "-U", "cudx", "-d", "legacy_db", "-v", "ON_ERROR_STOP=1", "-f", "/sql/init.sql");
            assertEquals(0, migRes1.getExitCode(), "init.sql legacy upgrade first run failed: " + migRes1.getStderr());

            // 4. 重复执行 init.sql 验证幂等
            Container.ExecResult migRes2 = postgres.execInContainer(
                    "psql", "-U", "cudx", "-d", "legacy_db", "-v", "ON_ERROR_STOP=1", "-f", "/sql/init.sql");
            assertEquals(0, migRes2.getExitCode(), "init.sql legacy upgrade second run failed: " + migRes2.getStderr());

            try (Connection conn = DriverManager.getConnection(jdbcLegacyUrl, postgres.getUsername(), postgres.getPassword());
                 Statement st = conn.createStatement()) {
                // 校验发布指针保留 version_no = 1，重复行被重编号为 2 且写入映射表
                try (ResultSet rs = st.executeQuery(
                        "SELECT version_no FROM platform_admin.agent_app_version WHERE id = '" + publishedVerId + "'")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                }
                try (ResultSet rs = st.executeQuery(
                        "SELECT version_no FROM platform_admin.agent_app_version WHERE id = '" + duplicateVerId + "'")) {
                    assertTrue(rs.next());
                    assertEquals(2, rs.getInt(1));
                }
                try (ResultSet rs = st.executeQuery(
                        "SELECT old_version_no, new_version_no FROM platform_admin.agent_app_version_renumber_log WHERE version_id = '"
                                + duplicateVerId + "'")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt("old_version_no"));
                    assertEquals(2, rs.getInt("new_version_no"));
                }
                // 校验发布指针与两个版本的资产关联完整
                try (ResultSet rs = st.executeQuery(
                        """
                        SELECT a.published_version_id, v.version_id, v.asset_id
                        FROM platform_admin.agent_app a
                        JOIN platform_admin.agent_app_version_asset v ON v.app_id = a.id AND v.tenant_id = a.tenant_id
                        WHERE a.id = '%s' ORDER BY v.asset_id
                        """.formatted(appId))) {
                    assertTrue(rs.next());
                    assertEquals(publishedVerId, rs.getObject("published_version_id", UUID.class));
                    assertEquals(publishedVerId, rs.getObject("version_id", UUID.class));
                    assertEquals("tool-a", rs.getString("asset_id"));
                    assertTrue(rs.next());
                    assertEquals(duplicateVerId, rs.getObject("version_id", UUID.class));
                    assertEquals("tool-b", rs.getString("asset_id"));
                    assertFalse(rs.next());
                }
                // 校验 granted_by -> created_by 已完成
                try (ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='platform_admin' "
                                + "AND table_name='role_asset_grant' AND column_name='created_by'")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                }
            }
        }
    }

    /**
     * 迁移用例会重建数据库结构，不能复用外部测试库。
     *
     * @return 本机是否能启动独立容器
     */
    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }
}
