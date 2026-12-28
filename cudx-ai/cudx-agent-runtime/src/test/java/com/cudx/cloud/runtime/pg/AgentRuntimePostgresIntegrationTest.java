package com.cudx.cloud.runtime.pg;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.entity.ChatSessionEntity;
import com.cudx.cloud.runtime.entity.ToolExecutionRecordEntity;
import com.cudx.cloud.runtime.mapper.ChatSessionMapper;
import com.cudx.cloud.runtime.mapper.ToolExecutionRecordMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Agent 运行时真实 PostgreSQL 18 集成测试：
 * 1. 验证 {@link ChatSessionMapper} 的局部更新（{@code LambdaUpdateWrapper}）仅修改目标列不覆盖其他字段；
 * 2. 验证 {@link ToolExecutionRecordMapper} 的 JSONB 读写与同租户幂等唯一键防重、跨租户独立隔离。
 */
@ExtendWith(AgentRuntimePostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = AgentRuntimePgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class AgentRuntimePostgresIntegrationTest {

    private static final String TENANT_A = "tc_rt_pg_a";
    private static final String TENANT_B = "tc_rt_pg_b";

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private ChatSessionMapper chatSessionMapper;

    @Autowired
    private ToolExecutionRecordMapper toolRecordMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    static boolean isDatabaseAvailable() {
        if (!EXTERNAL_URL.isBlank()) {
            return true;
        }
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Exception ex) {
            return false;
        }
    }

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
                        .withDatabaseName("cudx_rt_pg_it")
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

    private static void ensureTablesInitialized(String url, String username, String password) {
        String ddl = """
                CREATE SCHEMA IF NOT EXISTS agent_runtime;

                CREATE TABLE IF NOT EXISTS agent_runtime.chat_session (
                    id                   UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id            VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id               UUID,
                    user_id              VARCHAR(64)  NOT NULL DEFAULT 'default_user',
                    title                VARCHAR(256) NOT NULL DEFAULT '新对话',
                    agent_app_id         UUID,
                    agent_version_id     UUID,
                    model_definition_id  UUID,
                    web_search_enabled   BOOLEAN      NOT NULL DEFAULT FALSE,
                    rolling_summary      TEXT,
                    summary_until_msg_id UUID,
                    is_pinned            BOOLEAN      NOT NULL DEFAULT FALSE,
                    pinned_at            TIMESTAMPTZ,
                    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS agent_runtime.tool_execution_record (
                    id                UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
                    idempotency_key   VARCHAR(128) NOT NULL,
                    run_id            VARCHAR(64)  NOT NULL,
                    session_id        UUID,
                    user_id           VARCHAR(64)  NOT NULL,
                    endpoint_code     VARCHAR(100) NOT NULL,
                    http_method       VARCHAR(16)  NOT NULL DEFAULT 'POST',
                    params_json       JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    status            VARCHAR(32)  NOT NULL DEFAULT 'RUNNING',
                    result_payload    TEXT,
                    approved_by       VARCHAR(64),
                    approved_at       TIMESTAMPTZ,
                    reject_reason     VARCHAR(512),
                    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_tool_exec_tenant_idem
                    ON agent_runtime.tool_execution_record (tenant_id, idempotency_key);
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化 Agent 运行时测试表结构失败", ex);
        }
    }

    @BeforeEach
    void setUp() {
        cleanTestData();
    }

    @AfterEach
    void tearDown() {
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：chat_session 定向局部更新 rolling_summary 时绝不覆盖并发修改的 title 与 is_pinned")
    void chatSessionTargetedUpdate_preservesUnrelatedFields() {
        UUID sessionId = UuidV7Util.nextId();
        ChatSessionEntity session = new ChatSessionEntity();
        session.setId(sessionId);
        session.setTenantId(TENANT_A);
        session.setOrgId(UuidV7Util.nextId());
        session.setUserId("u-alice");
        session.setTitle("原始会话标题");
        session.setPinned(true);
        session.setWebSearchEnabled(false);
        session.setCreatedAt(OffsetDateTime.now());
        session.setUpdatedAt(OffsetDateTime.now());
        chatSessionMapper.insert(session);

        int updated = chatSessionMapper.update(new LambdaUpdateWrapper<ChatSessionEntity>()
                .eq(ChatSessionEntity::getId, sessionId)
                .eq(ChatSessionEntity::getTenantId, TENANT_A)
                .set(ChatSessionEntity::getRollingSummary, "阶段性滚动摘要内容"));
        assertEquals(1, updated);

        ChatSessionEntity reloaded = chatSessionMapper.selectById(sessionId);
        assertNotNull(reloaded);
        assertEquals("阶段性滚动摘要内容", reloaded.getRollingSummary());
        assertEquals("原始会话标题", reloaded.getTitle());
        assertTrue(Boolean.TRUE.equals(reloaded.getPinned()));
    }

    @Test
    @DisplayName("真实 DB：tool_execution_record 支持 JSONB 读写，且同租户幂等键唯一防重、跨租户独立允许")
    void toolExecutionRecord_enforcesTenantScopedIdempotencyKeyAndJsonbRoundtrip() {
        String idemKey = "idem-" + UUID.randomUUID();
        UUID recA1 = insertToolRecord(TENANT_A, idemKey, "{\"orderId\":1001}");

        ToolExecutionRecordEntity loaded = toolRecordMapper.selectById(recA1);
        assertNotNull(loaded);
        assertTrue(loaded.getParamsJson().contains("1001"));

        // 同租户重复幂等键必须触发数据库唯一约束异常
        assertThrows(DuplicateKeyException.class,
                () -> insertToolRecord(TENANT_A, idemKey, "{\"orderId\":1001}"));

        // 不同租户允许使用相同的 idempotency_key，互不干扰
        UUID recB1 = insertToolRecord(TENANT_B, idemKey, "{\"orderId\":2002}");
        assertNotNull(toolRecordMapper.selectById(recB1));
    }

    private UUID insertToolRecord(String tenantId, String idemKey, String paramsJson) {
        UUID id = UuidV7Util.nextId();
        ToolExecutionRecordEntity rec = new ToolExecutionRecordEntity();
        rec.setId(id);
        rec.setTenantId(tenantId);
        rec.setIdempotencyKey(idemKey);
        rec.setRunId("run-" + id.toString().substring(0, 6));
        rec.setSessionId(UuidV7Util.nextId());
        rec.setUserId("u-alice");
        rec.setEndpointCode("erp_order_delete");
        rec.setHttpMethod("DELETE");
        rec.setParamsJson(paramsJson);
        rec.setStatus("PENDING_APPROVAL");
        rec.setCreatedAt(OffsetDateTime.now());
        rec.setUpdatedAt(OffsetDateTime.now());
        toolRecordMapper.insert(rec);
        return id;
    }

    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM agent_runtime.tool_execution_record WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM agent_runtime.chat_session WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
    }
}
