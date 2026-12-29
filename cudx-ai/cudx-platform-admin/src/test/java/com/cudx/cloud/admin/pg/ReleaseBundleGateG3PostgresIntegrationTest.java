package com.cudx.cloud.admin.pg;

import com.cudx.cloud.admin.entity.AgentTraceReceiptEntity;
import com.cudx.cloud.admin.entity.EvalRunEntity;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.mapper.AgentTraceReceiptMapper;
import com.cudx.cloud.admin.mapper.EvalRunMapper;
import com.cudx.cloud.admin.mapper.ModelConfigSnapshotMapper;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.mapper.ReleaseCandidateBundleMapper;
import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.admin.service.impl.ModelAdminServiceImpl;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 1 G3 真实 PostgreSQL 18 验收测试：
 * 1. 同 modelDefinitionId 原地编辑模型/供应商配置递增 config_revision，使旧评测自动失效并被发布门禁 409 拦截；
 * 2. 不可变 model_config_snapshot 使历史版本在回退和在途续跑时完整可加载且不受原地编辑污染；
 * 3. 试点唯一 ACTIVE 入口、组合回退与 Trace 事后回执补记闭环。
 */
@ExtendWith(PlatformAdminPostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = PlatformAdminPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class ReleaseBundleGateG3PostgresIntegrationTest {

    private static final String TENANT = "tc_g3_pg";
    private static final String MASTER_KEY = "cudx-g3-pg-test-secret-master-key-32b";

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private ModelProviderMapper providerMapper;
    @Autowired
    private ModelDefinitionMapper definitionMapper;
    @Autowired
    private ModelConfigSnapshotMapper snapshotMapper;
    @Autowired
    private ReleaseCandidateBundleMapper bundleMapper;
    @Autowired
    private EvalRunMapper evalRunMapper;
    @Autowired
    private AgentTraceReceiptMapper traceReceiptMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private ModelAdminServiceImpl modelAdminService;
    private ReleaseBundleGateService gateService;

    @DynamicPropertySource
    static void registerDatasourceProperties(DynamicPropertyRegistry registry) {
        if (pgContainer == null) {
            DockerImageName image = DockerImageName.parse("pgvector/pgvector:pg18")
                    .asCompatibleSubstituteFor("postgres");
            pgContainer = new PostgreSQLContainer(image)
                    .withDatabaseName("cudx_admin_g3_it")
                    .withUsername("cudx")
                    .withPassword("cudx123456");
            pgContainer.start();
        }
        ensureTablesInitialized(pgContainer.getJdbcUrl(), pgContainer.getUsername(), pgContainer.getPassword());
        registry.add("spring.datasource.url", pgContainer::getJdbcUrl);
        registry.add("spring.datasource.username", pgContainer::getUsername);
        registry.add("spring.datasource.password", pgContainer::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    private static void ensureTablesInitialized(String url, String username, String password) {
        String ddl = """
                CREATE SCHEMA IF NOT EXISTS platform_admin;

                CREATE TABLE IF NOT EXISTS platform_admin.model_provider (
                    id                UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
                    name              VARCHAR(128) NOT NULL,
                    provider_type     VARCHAR(32)  NOT NULL,
                    base_url          VARCHAR(512) NOT NULL,
                    health_check_path VARCHAR(256),
                    api_key           VARCHAR(512),
                    timeout_ms        INT          NOT NULL DEFAULT 30000,
                    max_retries       INT          NOT NULL DEFAULT 2,
                    enabled           BOOLEAN      NOT NULL DEFAULT TRUE,
                    health_status     VARCHAR(32)  NOT NULL DEFAULT 'UNKNOWN',
                    last_checked_at   TIMESTAMPTZ,
                    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS platform_admin.model_definition (
                    id                    UUID           PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id             VARCHAR(64)    NOT NULL DEFAULT 'default',
                    provider_id           UUID           NOT NULL,
                    model_name            VARCHAR(128)   NOT NULL,
                    display_name          VARCHAR(128)   NOT NULL,
                    model_type            VARCHAR(32)    NOT NULL DEFAULT 'CHAT',
                    supports_tool_calling BOOLEAN        NOT NULL DEFAULT TRUE,
                    supports_thinking     BOOLEAN        NOT NULL DEFAULT FALSE,
                    context_window        INT            NOT NULL DEFAULT 32768,
                    max_output_tokens     INT,
                    input_price_per_1k    NUMERIC(12,6)  NOT NULL DEFAULT 0,
                    output_price_per_1k   NUMERIC(12,6)  NOT NULL DEFAULT 0,
                    cached_price_per_1k   NUMERIC(12,6)  NOT NULL DEFAULT 0,
                    currency              VARCHAR(16)    NOT NULL DEFAULT 'CNY',
                    rate_limit_rpm        INT            NOT NULL DEFAULT 0,
                    rate_limit_tpm        INT            NOT NULL DEFAULT 0,
                    is_default            BOOLEAN        NOT NULL DEFAULT FALSE,
                    enabled               BOOLEAN        NOT NULL DEFAULT TRUE,
                    config_revision       INTEGER        NOT NULL DEFAULT 1,
                    created_at            TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
                    updated_at            TIMESTAMPTZ    NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS platform_admin.model_config_snapshot (
                    id                    UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id             VARCHAR(64)  NOT NULL DEFAULT 'default',
                    model_definition_id   UUID         NOT NULL,
                    config_revision       INTEGER      NOT NULL,
                    provider_id           UUID         NOT NULL,
                    provider_type         VARCHAR(32)  NOT NULL DEFAULT 'OPENAI_COMPATIBLE',
                    base_url              VARCHAR(512) NOT NULL DEFAULT '',
                    api_key_enc           TEXT         NOT NULL DEFAULT '',
                    model_name            VARCHAR(128) NOT NULL,
                    model_type            VARCHAR(32)  NOT NULL DEFAULT 'CHAT',
                    supports_tool_calling BOOLEAN      NOT NULL DEFAULT TRUE,
                    supports_thinking     BOOLEAN      NOT NULL DEFAULT FALSE,
                    context_window        INT          NOT NULL DEFAULT 32768,
                    max_output_tokens     INT,
                    timeout_ms            INT          NOT NULL DEFAULT 30000,
                    max_retries           INT          NOT NULL DEFAULT 2,
                    config_digest         VARCHAR(64)  NOT NULL DEFAULT '',
                    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_model_config_snapshot_rev
                    ON platform_admin.model_config_snapshot (model_definition_id, config_revision);

                CREATE TABLE IF NOT EXISTS platform_admin.release_candidate_bundle (
                    id                     UUID             PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id              VARCHAR(64)      NOT NULL DEFAULT 'default',
                    pilot_code             VARCHAR(100)     NOT NULL,
                    bundle_version         INTEGER          NOT NULL,
                    agent_app_id           UUID,
                    agent_app_version_id   UUID,
                    workflow_definition_id UUID,
                    workflow_version       INTEGER,
                    model_definition_id    UUID,
                    model_snapshot_id      UUID,
                    model_config_revision  INTEGER,
                    prompt_snapshot        TEXT             NOT NULL DEFAULT '',
                    action_contract_digest VARCHAR(64)      NOT NULL DEFAULT '',
                    bundle_fingerprint     VARCHAR(64)      NOT NULL,
                    status                 VARCHAR(32)      NOT NULL DEFAULT 'CANDIDATE',
                    last_eval_run_id       UUID,
                    eval_pass_rate         DOUBLE PRECISION,
                    activated_at           TIMESTAMPTZ,
                    activated_by           VARCHAR(64),
                    created_by             VARCHAR(64)      NOT NULL DEFAULT 'system',
                    created_at             TIMESTAMPTZ      NOT NULL DEFAULT NOW(),
                    updated_at             TIMESTAMPTZ      NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_release_bundle_pilot_version
                    ON platform_admin.release_candidate_bundle (tenant_id, pilot_code, bundle_version);

                CREATE UNIQUE INDEX IF NOT EXISTS uk_release_bundle_active_pilot
                    ON platform_admin.release_candidate_bundle (tenant_id, pilot_code)
                    WHERE status = 'ACTIVE';

                CREATE TABLE IF NOT EXISTS platform_admin.eval_run (
                    id                 UUID             PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id          VARCHAR(64)      NOT NULL DEFAULT 'default',
                    bundle_id          UUID             NOT NULL,
                    bundle_fingerprint VARCHAR(64)      NOT NULL,
                    total_cases        INTEGER          NOT NULL DEFAULT 0,
                    passed_cases       INTEGER          NOT NULL DEFAULT 0,
                    pass_rate          DOUBLE PRECISION NOT NULL DEFAULT 0,
                    threshold          DOUBLE PRECISION NOT NULL DEFAULT 0.9,
                    passed             BOOLEAN          NOT NULL DEFAULT FALSE,
                    detail_json        JSONB            NOT NULL DEFAULT '[]'::jsonb,
                    created_by         VARCHAR(64)      NOT NULL DEFAULT 'system',
                    created_at         TIMESTAMPTZ      NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS platform_admin.agent_trace_receipt (
                    id                  UUID        PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id           VARCHAR(64) NOT NULL DEFAULT 'default',
                    trace_id            VARCHAR(64) NOT NULL,
                    run_id              VARCHAR(64) NOT NULL DEFAULT '',
                    bundle_id           UUID,
                    agent_version_id    UUID,
                    model_snapshot_id   UUID,
                    action_id           UUID,
                    external_receipt_id VARCHAR(128),
                    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_trace_receipt_trace
                    ON platform_admin.agent_trace_receipt (tenant_id, trace_id);
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化 G3 测试表结构失败", ex);
        }
    }

    @BeforeEach
    void setUp() {
        cleanData();
        UserContextHolder.set(new UserContext(
                "u-admin", "admin", TENANT, Set.of("ADMIN"), Set.of("*"),
                true, null, null, DataScopeType.ALL, Set.of()));
        modelAdminService = new ModelAdminServiceImpl(providerMapper, definitionMapper, MASTER_KEY);
        gateService = new ReleaseBundleGateService(
                definitionMapper, providerMapper, snapshotMapper,
                bundleMapper, evalRunMapper, traceReceiptMapper, MASTER_KEY);
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        cleanData();
    }

    @Test
    @DisplayName("G3: 同 modelDefinitionId 原地编辑使旧评测失效(409) + 历史不可变快照可加载 + 组合回退 + Trace 事后回执补记")
    void endToEnd_modelDriftInvalidatesEval_immutableSnapshotRollbackAndTracePatch() {
        // 1. 创建供应商与模型（rev=1）
        UUID providerId = modelAdminService.createProvider(new ModelAdminService.SaveProviderCommand(
                "Pilot-LLM", "OPENAI_COMPATIBLE", "https://llm-v1.example.com", null, "sk-v1-secret", 30000, 2));
        UUID modelId = modelAdminService.createModel(new ModelAdminService.SaveModelCommand(
                providerId, "qwen2.5-14b", "Qwen 14B", "CHAT", true, false, 32768, 4096,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "CNY", 0, 0, true));

        UUID agentId = UUID.randomUUID();
        UUID agentVer1 = UUID.randomUUID();
        UUID wfDefId = UUID.randomUUID();

        // 2. 冻结候选包 B1（绑定 rev=1）
        ReleaseCandidateBundleEntity b1 = gateService.createCandidateBundle(
                new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "pilot_order_change", agentId, agentVer1, wfDefId, 1,
                        modelId, "订单变更提示词 v1", "contract-hash-v1"),
                "admin");
        assertEquals(1, b1.getModelConfigRevision());

        // 未评测禁止激活 -> 409
        assertEquals(409, assertThrows(BusinessException.class,
                () -> gateService.activateBundle(b1.getId(), true, "admin")).getCode());

        // 评测通过 B1
        EvalRunEntity evalB1 = gateService.recordEvalRun(
                b1.getId(), new ReleaseBundleGateService.RecordEvalCommand(20, 19, 0.9, "[]"), "admin");
        assertTrue(evalB1.getPassed());

        // 3. 激活前原地编辑同一 modelDefinitionId（qwen2.5-14b -> qwen2.5-72b，ID 未变但 config_revision 1 -> 2）
        modelAdminService.updateModel(modelId, new ModelAdminService.SaveModelCommand(
                providerId, "qwen2.5-72b", "Qwen 72B", "CHAT", true, true, 65536, 8192,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "CNY", 0, 0, true));
        ModelDefinitionEntity updatedModel = definitionMapper.selectById(modelId);
        assertEquals(2, updatedModel.getConfigRevision());

        // 拿着 B1 的旧评测去严格激活 -> 409 拦截！
        assertEquals(409, assertThrows(BusinessException.class,
                () -> gateService.activateBundle(b1.getId(), true, "admin")).getCode());

        // 4. 基于 rev=2 重新冻结候选包 B2，先跑不通过评测(409拦截)，再跑通过评测并激活 B2
        ReleaseCandidateBundleEntity b2 = gateService.createCandidateBundle(
                new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "pilot_order_change", agentId, UUID.randomUUID(), wfDefId, 2,
                        modelId, "订单变更提示词 v2", "contract-hash-v1"),
                "admin");
        assertEquals(2, b2.getModelConfigRevision());
        assertNotEquals(b1.getBundleFingerprint(), b2.getBundleFingerprint());

        EvalRunEntity failedEval = gateService.recordEvalRun(
                b2.getId(), new ReleaseBundleGateService.RecordEvalCommand(20, 12, 0.9, "[]"), "admin");
        assertFalse(failedEval.getPassed());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> gateService.activateBundle(b2.getId(), true, "admin")).getCode());

        EvalRunEntity passedEvalB2 = gateService.recordEvalRun(
                b2.getId(), new ReleaseBundleGateService.RecordEvalCommand(20, 20, 0.9, "[]"), "admin");
        assertTrue(passedEvalB2.getPassed());
        ReleaseCandidateBundleEntity activeB2 = gateService.activateBundle(b2.getId(), true, "admin");
        assertEquals(ReleaseBundleGateService.STATUS_ACTIVE, activeB2.getStatus());

        // 5. 再次原地修改供应商 baseUrl 与 apiKey（rev 2 -> 3），验证历史不可变快照仍完整还原！
        modelAdminService.updateProvider(providerId, new ModelAdminService.SaveProviderCommand(
                "Pilot-LLM", "OPENAI_COMPATIBLE", "https://llm-v3.example.com", null, "sk-v3-secret", 15000, 1));
        assertEquals(3, definitionMapper.selectById(modelId).getConfigRevision());

        ModelRuntimeConfig snap1Config = gateService.resolveRuntimeConfigBySnapshot(b1.getModelSnapshotId(), TENANT);
        assertEquals("qwen2.5-14b", snap1Config.modelName());
        assertEquals("https://llm-v1.example.com", snap1Config.baseUrl());
        assertEquals("sk-v1-secret", snap1Config.apiKey());

        ModelRuntimeConfig snap2Config = gateService.resolveRuntimeConfigBySnapshot(b2.getModelSnapshotId(), TENANT);
        assertEquals("qwen2.5-72b", snap2Config.modelName());
        assertEquals("https://llm-v1.example.com", snap2Config.baseUrl());
        assertEquals("sk-v1-secret", snap2Config.apiKey());

        // 6. 在途 Run 在 B2 下启动登记 Trace（此时尚无外部回执）
        AgentTraceReceiptEntity trace = gateService.registerTraceStart(TENANT, "trace-g3-001", "run-g3-001", activeB2);
        assertEquals(b2.getId(), trace.getBundleId());
        assertEquals(b2.getModelSnapshotId(), trace.getModelSnapshotId());
        assertNull(trace.getExternalReceiptId());

        // 7. 组合回退至已验收的历史包 B1：B1 成为唯一 ACTIVE，B2 退为 ROLLED_BACK
        ReleaseCandidateBundleEntity rolledBackToB1 = gateService.rollbackToBundle(b1.getId(), "admin");
        assertEquals(ReleaseBundleGateService.STATUS_ACTIVE, rolledBackToB1.getStatus());
        assertEquals(b1.getId(), gateService.getActiveBundle(TENANT, "pilot_order_change").getId());
        assertEquals(ReleaseBundleGateService.STATUS_ROLLED_BACK, bundleMapper.selectById(b2.getId()).getStatus());

        // 8. 原在途 Run 的动作确认生效后，事后补记 Trace 外部回执关联，且仍绑定原启动包 B2 与 snap2！
        UUID actionId = UUID.randomUUID();
        gateService.patchTraceExternalReceipt(TENANT, "trace-g3-001", actionId, "ERP-RCPT-G3-001");
        AgentTraceReceiptEntity patchedTrace = traceReceiptMapper.selectById(trace.getId());
        assertEquals(b2.getId(), patchedTrace.getBundleId());
        assertEquals(actionId, patchedTrace.getActionId());
        assertEquals("ERP-RCPT-G3-001", patchedTrace.getExternalReceiptId());
    }

    private void cleanData() {
        jdbcTemplate.update("DELETE FROM platform_admin.agent_trace_receipt WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM platform_admin.eval_run WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM platform_admin.release_candidate_bundle WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM platform_admin.model_config_snapshot WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM platform_admin.model_definition WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM platform_admin.model_provider WHERE tenant_id = ?", TENANT);
    }
}
