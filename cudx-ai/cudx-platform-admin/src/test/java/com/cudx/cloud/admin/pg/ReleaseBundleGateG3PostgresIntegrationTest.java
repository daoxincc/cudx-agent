package com.cudx.cloud.admin.pg;

import com.cudx.cloud.admin.controller.internal.ReleaseBundleInternalController;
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
import com.cudx.cloud.admin.service.impl.RuntimeSnapshotEvalCaseExecutor;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.runtime.client.AiExecutionClient;
import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeRequestBuilder;
import com.cudx.cloud.api.workflow.client.WorkflowInternalClient;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * Wave 1 G3 真实 PostgreSQL 18 验收测试：
 * 1. 同 modelDefinitionId 原地编辑模型/供应商配置递增 config_revision，使旧评测自动失效并被发布门禁 409 拦截；
 * 2. 不可变 model_config_snapshot 使历史版本在回退和在途续跑时完整可加载且不受原地编辑污染；
 * 3. 试点唯一 ACTIVE 入口、组合回退与 Trace 事后回执补记闭环。
 */
@ExtendWith(PlatformAdminPostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = {PlatformAdminPgTestApplication.class, ReleaseBundleGateG3PostgresIntegrationTest.G3TestConfig.class},
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class ReleaseBundleGateG3PostgresIntegrationTest {

    @TestConfiguration
    static class G3TestConfig {
        @Bean
        ObjectMapper g3ObjectMapper() {
            return new ObjectMapper();
        }

        @Bean
        ModelAdminServiceImpl g3ModelAdminService(
                ModelProviderMapper providerMapper,
                ModelDefinitionMapper definitionMapper
        ) {
            return new ModelAdminServiceImpl(providerMapper, definitionMapper, MASTER_KEY);
        }

        @Bean
        RuntimeSnapshotEvalCaseExecutor g3RuntimeEvalCaseExecutor(
                ObjectMapper objectMapper,
                AiExecutionClient aiExecutionClient
        ) {
            return new RuntimeSnapshotEvalCaseExecutor(objectMapper, aiExecutionClient);
        }

        @Bean
        ReleaseBundleGateService g3ReleaseBundleGateService(
                ModelDefinitionMapper definitionMapper,
                ModelProviderMapper providerMapper,
                ModelConfigSnapshotMapper snapshotMapper,
                ReleaseCandidateBundleMapper bundleMapper,
                EvalRunMapper evalRunMapper,
                AgentTraceReceiptMapper traceReceiptMapper,
                RuntimeSnapshotEvalCaseExecutor runtimeEvalCaseExecutor,
                WorkflowInternalClient workflowInternalClient
        ) {
            ReleaseBundleGateService svc = new ReleaseBundleGateService(
                    definitionMapper, providerMapper, snapshotMapper,
                    bundleMapper, evalRunMapper, traceReceiptMapper,
                    runtimeEvalCaseExecutor, MASTER_KEY);
            svc.setWorkflowInternalClient(workflowInternalClient);
            return svc;
        }

        @Bean
        ReleaseBundleInternalController g3ReleaseBundleInternalController(ReleaseBundleGateService gateService) {
            return new ReleaseBundleInternalController(gateService, null);
        }
    }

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
    @Autowired
    private ModelAdminServiceImpl modelAdminService;
    @Autowired
    private ReleaseBundleGateService runtimeGateService;
    @Autowired
    private ReleaseBundleInternalController internalController;
    @MockitoBean
    private WorkflowInternalClient workflowInternalClient;
    @MockitoBean
    private AiExecutionClient aiExecutionClient;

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
        reset(workflowInternalClient, aiExecutionClient);
        assertTrue(AopUtils.isAopProxy(modelAdminService), "ModelAdminServiceImpl 必须走 Spring 事务代理 Bean");
        assertTrue(AopUtils.isAopProxy(runtimeGateService), "ReleaseBundleGateService 必须走 Spring 事务代理 Bean");
        // 直连本地 Mock LLM HTTP Server 的 OpenAI/Ollama 协议测试使用无 AiExecutionClient 的直连执行器
        gateService = new ReleaseBundleGateService(
                definitionMapper, providerMapper, snapshotMapper,
                bundleMapper, evalRunMapper, traceReceiptMapper,
                new RuntimeSnapshotEvalCaseExecutor(new ObjectMapper()), MASTER_KEY);
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        cleanData();
    }

    @Test
    @DisplayName("G3: 真实模型服务端评测 + 禁用自报评测 + 模型/供应商漂移失效(409) + 不可变快照回退 + Trace 补记")
    void endToEnd_modelDriftInvalidatesEval_immutableSnapshotRollbackAndTracePatch() throws Exception {
        // 启动本地 Mock 候选模型 HTTP 服务，验证 RuntimeSnapshotEvalCaseExecutor 发出真实 /chat/completions 推理请求
        AtomicInteger llmRequests = new AtomicInteger(0);
        AtomicInteger ollamaRequests = new AtomicInteger(0);
        AtomicReference<String> mockReplyText = new AtomicReference<>(
                "{\\\"actionCode\\\":\\\"erp.order.modify\\\",\\\"bizObjectId\\\":\\\"SO-1001\\\",\\\"status\\\":\\\"APPROVED_OK\\\"}");
        AtomicReference<String> lastAuthHeader = new AtomicReference<>("");
        AtomicReference<String> lastOpenAiBody = new AtomicReference<>("");
        AtomicReference<String> lastOllamaBody = new AtomicReference<>("");
        HttpServer mockLlmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockLlmServer.createContext("/chat/completions", exchange -> {
            llmRequests.incrementAndGet();
            lastAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastOpenAiBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String respJson = "{\"choices\":[{\"message\":{\"content\":\"" + mockReplyText.get() + "\"}}]}";
            byte[] bytes = respJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        mockLlmServer.createContext("/api/chat", exchange -> {
            ollamaRequests.incrementAndGet();
            lastOllamaBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String respJson = "{\"message\":{\"role\":\"assistant\",\"content\":\"" + mockReplyText.get() + "\"}}";
            byte[] bytes = respJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        mockLlmServer.start();
        String mockBaseUrl = "http://127.0.0.1:" + mockLlmServer.getAddress().getPort();

        try {
            // 1. 创建供应商与模型（rev=1，指向本地 Mock 真实模型端点）
            UUID providerId = modelAdminService.createProvider(new ModelAdminService.SaveProviderCommand(
                    "Pilot-LLM", "OPENAI_COMPATIBLE", mockBaseUrl, null, "sk-v1-secret", 30000, 2));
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
                    () -> gateService.activateBundle(TENANT, b1.getId(), true, "admin")).getCode());

            // 自报评测（recordEvalRun）激活时必须被 409 拒绝（仅认可服务端真实模型执行器）
            gateService.recordEvalRun(TENANT, b1.getId(),
                    new ReleaseBundleGateService.RecordEvalCommand(20, 20, 0.9, "[]"), "admin");
            assertEquals(409, assertThrows(BusinessException.class,
                    () -> gateService.activateBundle(TENANT, b1.getId(), true, "admin")).getCode());

            // 未装配真实执行器时默认 fail-closed 拒绝通过
            ReleaseBundleGateService unconfiguredGate = new ReleaseBundleGateService(
                    definitionMapper, providerMapper, snapshotMapper,
                    bundleMapper, evalRunMapper, traceReceiptMapper, MASTER_KEY);
            EvalRunEntity unconfiguredEval = unconfiguredGate.executeEvalSuite(TENANT, b1.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(
                            List.of(new ReleaseBundleGateService.EvalCaseInput("c0", "订单变更", "订单变更")), 0.9),
                    "admin");
            assertFalse(unconfiguredEval.getPassed());

            // P0-2：验证与生产受控提案节点同源的 JSON 契约校验 —— 纯文本包含 APPROVED_OK 或缺必需字段均无法通过门禁！
            mockReplyText.set("已生成合规订单变更方案：APPROVED_OK");
            EvalRunEntity plainTextEval = gateService.executeEvalSuite(TENANT, b1.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin");
            assertFalse(plainTextEval.getPassed(), "纯文本输出包含 APPROVED_OK 但非合法 JSON，必须被门禁拦截");

            mockReplyText.set("{\\\"actionCode\\\":\\\"erp.order.modify\\\",\\\"status\\\":\\\"APPROVED_OK\\\"}");
            EvalRunEntity missingFieldEval = gateService.executeEvalSuite(TENANT, b1.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin");
            assertFalse(missingFieldEval.getPassed(), "合法 JSON 但缺少必需字段 bizObjectId，必须被门禁拦截");

            // 恢复符合生产 JSON 契约与全部必需字段的输出，方可通过门禁
            mockReplyText.set("{\\\"actionCode\\\":\\\"erp.order.modify\\\",\\\"bizObjectId\\\":\\\"SO-1001\\\",\\\"status\\\":\\\"APPROVED_OK\\\"}");
            EvalRunEntity evalB1 = gateService.executeEvalSuite(TENANT, b1.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(
                            List.of(new ReleaseBundleGateService.EvalCaseInput("c1", "请生成订单变更建议", "APPROVED_OK")), 1.0),
                    "admin");
            assertTrue(evalB1.getPassed());
            assertTrue(llmRequests.get() >= 1);
            assertEquals("Bearer sk-v1-secret", lastAuthHeader.get());
            // P0：缺省 temperature 不再硬编码 0.0，且自动下发快照的 maxOutputTokens=4096
            assertFalse(lastOpenAiBody.get().contains("\"temperature\""), "未配置温度时不应强行下发 0.0");
            assertTrue(lastOpenAiBody.get().contains("\"max_tokens\":4096"), "应应用快照的 maxOutputTokens");

            // P0：原生 OLLAMA 协议快照走 /api/chat + options.num_predict，与生产 DynamicChatModelFactory 协议一致
            UUID ollamaProviderId = modelAdminService.createProvider(new ModelAdminService.SaveProviderCommand(
                    "Local-Ollama", "OLLAMA", mockBaseUrl, null, "", 30000, 1));
            UUID ollamaModelId = modelAdminService.createModel(new ModelAdminService.SaveModelCommand(
                    ollamaProviderId, "qwen2.5:14b", "Local Qwen", "CHAT", true, false, 32768, 2048,
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "CNY", 0, 0, false));
            ReleaseCandidateBundleEntity ollamaBundle = gateService.createCandidateBundle(
                    new ReleaseBundleGateService.CreateBundleCommand(
                            TENANT, "pilot_order_change", agentId, agentVer1, wfDefId, 1,
                            ollamaModelId, "本地 Ollama 提示词", "contract-ollama"),
                    "admin");
            EvalRunEntity ollamaEval = gateService.executeEvalSuite(TENANT, ollamaBundle.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin");
            assertTrue(ollamaEval.getPassed());
            assertTrue(ollamaRequests.get() >= 3);
            assertTrue(lastOllamaBody.get().contains("\"stream\":false"));
            assertTrue(lastOllamaBody.get().contains("\"num_predict\":2048"));

            // 3. 激活前原地编辑同一 modelDefinitionId（qwen2.5-14b -> qwen2.5-72b，ID 未变但 config_revision 1 -> 2）
            modelAdminService.updateModel(modelId, new ModelAdminService.SaveModelCommand(
                    providerId, "qwen2.5-72b", "Qwen 72B", "CHAT", true, true, 65536, 8192,
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "CNY", 0, 0, true));
            ModelDefinitionEntity updatedModel = definitionMapper.selectById(modelId);
            assertEquals(2, updatedModel.getConfigRevision());

            // 拿着 B1 的旧评测去严格激活 -> 409 拦截！
            assertEquals(409, assertThrows(BusinessException.class,
                    () -> gateService.activateBundle(TENANT, b1.getId(), true, "admin")).getCode());

            // 4. 基于 rev=2 重新冻结候选包 B2，先模拟模型输出不达标(409拦截)，再模拟达标并激活 B2
            ReleaseCandidateBundleEntity b2 = gateService.createCandidateBundle(
                    new ReleaseBundleGateService.CreateBundleCommand(
                            TENANT, "pilot_order_change", agentId, UUID.randomUUID(), wfDefId, 2,
                            modelId, "订单变更提示词 v2", "contract-hash-v1"),
                    "admin");
            assertEquals(2, b2.getModelConfigRevision());
            assertNotEquals(b1.getBundleFingerprint(), b2.getBundleFingerprint());

            mockReplyText.set("无法处理该请求");
            EvalRunEntity failedEval = gateService.executeEvalSuite(TENANT, b2.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(
                            List.of(new ReleaseBundleGateService.EvalCaseInput("c2", "请生成订单变更建议", "APPROVED_OK")), 0.9),
                    "admin");
            assertFalse(failedEval.getPassed());
            assertEquals(409, assertThrows(BusinessException.class,
                    () -> gateService.activateBundle(TENANT, b2.getId(), true, "admin")).getCode());

            mockReplyText.set("{\\\"actionCode\\\":\\\"erp.order.modify\\\",\\\"bizObjectId\\\":\\\"SO-1002\\\",\\\"status\\\":\\\"APPROVED_OK\\\"}");
            // P0-2：空期望关键词用例必须被 400 拒绝
            assertEquals(400, assertThrows(BusinessException.class,
                    () -> gateService.executeEvalSuite(TENANT, b2.getId(),
                            new ReleaseBundleGateService.ExecuteEvalCommand(
                                    List.of(new ReleaseBundleGateService.EvalCaseInput("c-empty", "订单变更", "")), 0.9),
                            "admin")).getCode());

            // P0-2：即使调用方提交低阈值 0.1，服务端也强制按基线 0.9 判定（1/2 = 0.5 < 0.9 -> 仍不通过）
            EvalRunEntity lowThresholdEval = gateService.executeEvalSuite(TENANT, b2.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(
                            List.of(
                                    new ReleaseBundleGateService.EvalCaseInput("c-pass", "订单变更", "APPROVED_OK"),
                                    new ReleaseBundleGateService.EvalCaseInput("c-fail", "订单变更", "NON_EXISTENT_KEY")
                            ), 0.1),
                    "admin");
            assertFalse(lowThresholdEval.getPassed());

            EvalRunEntity passedEvalB2 = gateService.executeEvalSuite(TENANT, b2.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(
                            List.of(new ReleaseBundleGateService.EvalCaseInput("c2", "请生成订单变更建议", "APPROVED_OK")), 1.0),
                    "admin");
            assertTrue(passedEvalB2.getPassed());

            // 5. P1 供应商配置变更场景：直接修改数据库中的供应商 apiKey（模拟绕过 updateProvider 直接改供应商表，model.config_revision 仍为 2）
            // 激活 B2 必须因 configDigest 漂移被 409 拦住，且重新冻结不得复用旧快照！
            String oldEncKey = providerMapper.selectById(providerId).getApiKey();
            jdbcTemplate.update("UPDATE platform_admin.model_provider SET api_key = ? WHERE id = ?",
                    "changed-provider-key-direct", providerId);
            assertEquals(409, assertThrows(BusinessException.class,
                    () -> gateService.activateBundle(TENANT, b2.getId(), true, "admin")).getCode());
            // 恢复原 key 后再正常激活 B2
            jdbcTemplate.update("UPDATE platform_admin.model_provider SET api_key = ? WHERE id = ?",
                    oldEncKey, providerId);
            ReleaseCandidateBundleEntity activeB2 = gateService.activateBundle(TENANT, b2.getId(), true, "admin");
            assertEquals(ReleaseBundleGateService.STATUS_ACTIVE, activeB2.getStatus());

            // P0-1：对已 ACTIVE 的发布包 B2 重新评测（即使本次评测失败），绝不覆盖其 ACTIVE 生效态，试点持续可查到生效包
            EvalRunEntity reEvalActive = gateService.executeEvalSuite(TENANT, b2.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(
                            List.of(new ReleaseBundleGateService.EvalCaseInput("c-reeval", "订单变更", "MISS_KEYWORD")), 1.0),
                    "admin");
            assertFalse(reEvalActive.getPassed());
            assertEquals(ReleaseBundleGateService.STATUS_ACTIVE, bundleMapper.selectById(b2.getId()).getStatus());
            assertNotNull(gateService.getActiveBundle(TENANT, "pilot_order_change"));
            assertEquals(b2.getId(), gateService.getActiveBundle(TENANT, "pilot_order_change").getId());

            // 通过 updateProvider 修改供应商 baseUrl 与 apiKey（rev 2 -> 3），并验证重新冻结产生全新快照、历史快照仍完整还原
            modelAdminService.updateProvider(providerId, new ModelAdminService.SaveProviderCommand(
                    "Pilot-LLM", "OPENAI_COMPATIBLE", mockBaseUrl + "/v3", null, "sk-v3-secret", 15000, 1));
            assertEquals(3, definitionMapper.selectById(modelId).getConfigRevision());
            ReleaseCandidateBundleEntity b3 = gateService.createCandidateBundle(
                    new ReleaseBundleGateService.CreateBundleCommand(
                            TENANT, "pilot_order_change", agentId, UUID.randomUUID(), wfDefId, 3,
                            modelId, "订单变更提示词 v3", "contract-hash-v1"),
                    "admin");
            assertNotEquals(b2.getModelSnapshotId(), b3.getModelSnapshotId());

            ModelRuntimeConfig snap1Config = gateService.resolveRuntimeConfigBySnapshot(b1.getModelSnapshotId(), TENANT);
            assertEquals("qwen2.5-14b", snap1Config.modelName());
            assertEquals(mockBaseUrl, snap1Config.baseUrl());
            assertEquals("sk-v1-secret", snap1Config.apiKey());

            ModelRuntimeConfig snap2Config = gateService.resolveRuntimeConfigBySnapshot(b2.getModelSnapshotId(), TENANT);
            assertEquals("qwen2.5-72b", snap2Config.modelName());
            assertEquals(mockBaseUrl, snap2Config.baseUrl());
            assertEquals("sk-v1-secret", snap2Config.apiKey());

            // 6. 在途 Run 在 B2 下启动登记 Trace（此时尚无外部回执）
            AgentTraceReceiptEntity trace = gateService.registerTraceStart(TENANT, "trace-g3-001", "run-g3-001", activeB2);
            assertEquals(b2.getId(), trace.getBundleId());
            assertEquals(b2.getModelSnapshotId(), trace.getModelSnapshotId());
            assertNull(trace.getExternalReceiptId());

            // 7. 组合回退至已验收的历史包 B1：B1 成为唯一 ACTIVE，B2 退为 ROLLED_BACK
            ReleaseCandidateBundleEntity rolledBackToB1 = gateService.rollbackToBundle(TENANT, b1.getId(), "admin");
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

            // 8b. P1 乱序安全：回执先于 Trace 启动登记到达，随后启动登记补到 -> 同一记录完整合并两方字段，零丢失
            UUID outOfOrderActionId = UUID.randomUUID();
            gateService.patchTraceExternalReceipt(TENANT, "trace-out-of-order-01", outOfOrderActionId, "ERP-OOO-99");
            AgentTraceReceiptEntity mergedTrace = gateService.registerTraceStart(
                    TENANT, "trace-out-of-order-01", "run-ooo-01", activeB2);
            assertEquals(b2.getId(), mergedTrace.getBundleId());
            assertEquals(b2.getModelSnapshotId(), mergedTrace.getModelSnapshotId());
            assertEquals(outOfOrderActionId, mergedTrace.getActionId());
            assertEquals("ERP-OOO-99", mergedTrace.getExternalReceiptId());

            // 8c. P0-2：非预置试点提交少于 3 条简单用例时必须 400 拒绝（禁止单条容易通过的用例绕过门禁）
            ReleaseCandidateBundleEntity customPilotBundle = gateService.createCandidateBundle(
                    new ReleaseBundleGateService.CreateBundleCommand(
                            TENANT, "custom_unmanaged_pilot", agentId, agentVer1, wfDefId, 1,
                            modelId, "自定义提示词", "contract-custom"),
                    "admin");
            assertEquals(400, assertThrows(BusinessException.class,
                    () -> gateService.executeEvalSuite(TENANT, customPilotBundle.getId(),
                            new ReleaseBundleGateService.ExecuteEvalCommand(
                                    List.of(new ReleaseBundleGateService.EvalCaseInput("only-1", "测试", "APPROVED_OK")), 1.0),
                            "admin")).getCode());

            // 8d. P0-1：托管必测套件独立判定防稀释 —— 3 条必测用例中 1 条失败（66.7% < 90%），
            // 即便调用方追加 7 条全部通过的用例把总通过率拉到 90%（9/10），门禁仍必须严格判失败！
            AtomicInteger dilutionCounter = new AtomicInteger(0);
            ReleaseBundleGateService.EvalCaseExecutor partialFailExecutor = (bundle, modelCfg, evalCase) -> {
                boolean isFirstManaged = "pilot-std-1".equals(evalCase.caseId());
                dilutionCounter.incrementAndGet();
                return new ReleaseBundleGateService.EvalCaseOutcome(
                        evalCase.caseId(), !isFirstManaged, isFirstManaged ? "FAIL" : "APPROVED_OK", "sim");
            };
            ReleaseBundleGateService dilutionGate = new ReleaseBundleGateService(
                    definitionMapper, providerMapper, snapshotMapper,
                    bundleMapper, evalRunMapper, traceReceiptMapper, partialFailExecutor, MASTER_KEY);
            List<ReleaseBundleGateService.EvalCaseInput> paddingCases = List.of(
                    new ReleaseBundleGateService.EvalCaseInput("pad-1", "p1", "APPROVED_OK"),
                    new ReleaseBundleGateService.EvalCaseInput("pad-2", "p2", "APPROVED_OK"),
                    new ReleaseBundleGateService.EvalCaseInput("pad-3", "p3", "APPROVED_OK"),
                    new ReleaseBundleGateService.EvalCaseInput("pad-4", "p4", "APPROVED_OK"),
                    new ReleaseBundleGateService.EvalCaseInput("pad-5", "p5", "APPROVED_OK"),
                    new ReleaseBundleGateService.EvalCaseInput("pad-6", "p6", "APPROVED_OK"),
                    new ReleaseBundleGateService.EvalCaseInput("pad-7", "p7", "APPROVED_OK")
            );
            EvalRunEntity dilutedEval = dilutionGate.executeEvalSuite(TENANT, b3.getId(),
                    new ReleaseBundleGateService.ExecuteEvalCommand(paddingCases, 0.9), "admin");
            assertEquals(10, dilutedEval.getTotalCases());
            assertEquals(9, dilutedEval.getPassedCases());
            assertFalse(dilutedEval.getPassed(), "托管必测套件未达标时，追加容易通过的用例绝不能稀释通过率放行门禁");

            // 9. 验证对象级租户隔离：跨租户尝试评测/激活/回退均被 403 拦截
            assertEquals(403, assertThrows(BusinessException.class,
                    () -> gateService.activateBundle("other-tenant", b1.getId(), false, "attacker")).getCode());
            assertEquals(403, assertThrows(BusinessException.class,
                    () -> gateService.rollbackToBundle("other-tenant", b1.getId(), "attacker")).getCode());
            assertEquals(403, assertThrows(BusinessException.class,
                    () -> gateService.executeEvalSuite("other-tenant", b1.getId(),
                            new ReleaseBundleGateService.ExecuteEvalCommand(
                                    List.of(new ReleaseBundleGateService.EvalCaseInput("c1", "订单变更", "APPROVED_OK")), 0.9),
                            "attacker")).getCode());

            // 10. 验证管理端脱敏快照视图不包含明文密钥
            ReleaseBundleGateService.ModelConfigSnapshotSummaryVO summary =
                    gateService.getModelSnapshotSummary(b1.getModelSnapshotId(), TENANT);
            assertEquals("qwen2.5-14b", summary.modelName());
            assertFalse(summary.toString().contains("sk-v1-secret"));
        } finally {
            mockLlmServer.stop(0);
        }
    }

    @Test
    @DisplayName("G3：评测动态读取绑定工作流版本 requiredFields 并复用 Runtime 请求与共享校验器，缺 expectedVersion 禁止激活")
    void shouldBlockActivationWhenOutputMissesWorkflowRequiredFieldAndReuseRuntimeExecutor() {
        UUID providerId = modelAdminService.createProvider(new ModelAdminService.SaveProviderCommand(
                "Pilot-Runtime-LLM", "OPENAI_COMPATIBLE", "http://127.0.0.1:18084/v1", null, "sk-rt", 10000, 1));
        UUID modelId = modelAdminService.createModel(new ModelAdminService.SaveModelCommand(
                providerId, "qwen2.5-32b", "Qwen 32B", "CHAT", true, true, 32768, 4096,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "CNY", 0, 0, true));
        UUID wfDefId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        UUID agentVerId = UUID.randomUUID();

        // 模拟工作流服务返回该绑定版本 AI 节点的生产配置：额外要求 expectedVersion 必填（走 Spring @Autowired 代理 Bean + @MockitoBean）
        when(workflowInternalClient.listAiNodeContracts(any(), anyInt(), anyString())).thenAnswer(inv -> {
            assertEquals(wfDefId, inv.getArgument(0));
            assertEquals(3, (Integer) inv.getArgument(1));
            assertEquals(TENANT, inv.getArgument(2));
            return R.ok(List.of(new WorkflowAiNodeContractDTO(
                    "ai-proposal-1", "受控变更提案节点", agentId, "order-change-agent",
                    true, true, false,
                    List.of("actionCode", "bizObjectId", "status", "expectedVersion"),
                    "{{input}}"
            )));
        });

        AtomicReference<AiInvokeRequest> capturedReq = new AtomicReference<>();
        AtomicReference<Map<String, Object>> runtimeStructuredReply = new AtomicReference<>(Map.of(
                "actionCode", "erp.order.modify",
                "bizObjectId", "SO-3001",
                "status", "APPROVED_OK"
        ));
        AtomicReference<String> runtimeTextReply = new AtomicReference<>(
                "{\"actionCode\":\"erp.order.modify\",\"bizObjectId\":\"SO-3001\",\"status\":\"APPROVED_OK\"}");

        when(aiExecutionClient.invoke(any())).thenAnswer(inv -> {
            AiInvokeRequest req = inv.getArgument(0);
            capturedReq.set(req);
            return R.ok(new AiInvokeResponse(
                    "run-eval-1", "qwen2.5-32b", "OPENAI_COMPATIBLE", "v1",
                    runtimeTextReply.get(), runtimeStructuredReply.get(),
                    List.of(), List.of(), 100L, 50L, 0L, 150L, BigDecimal.ZERO, 120L,
                    agentId, "order-change-agent", agentVerId));
        });

        ReleaseCandidateBundleEntity bundle = runtimeGateService.createCandidateBundle(
                new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "pilot_order_change", agentId, agentVerId, wfDefId, 3,
                        modelId, "工作流对齐提示词", "contract-wf-v3"),
                "admin");

        // 1. 输出满足评测默认 3 字段（actionCode/bizObjectId/status）但缺少工作流额外要求的 expectedVersion -> 评测必须失败且禁止激活！
        EvalRunEntity missingWfFieldEval = runtimeGateService.executeEvalSuite(TENANT, bundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin");
        assertFalse(missingWfFieldEval.getPassed(), "缺少工作流版本必填字段 expectedVersion 时绝不能通过门禁");
        assertEquals(0, missingWfFieldEval.getPassedCases());
        assertNotNull(capturedReq.get());
        assertEquals(bundle.getId(), capturedReq.get().releaseBundleId());
        assertEquals(agentVerId, capturedReq.get().agentAppVersionId());
        assertEquals(bundle.getModelSnapshotId(), capturedReq.get().modelSnapshotId());
        assertEquals(Boolean.TRUE, capturedReq.get().outputJson());
        assertEquals(Boolean.FALSE, capturedReq.get().enableTools());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.activateBundle(TENANT, bundle.getId(), true, "admin")).getCode(),
                "缺少工作流必填字段的候选包禁止激活");

        // 2. 补齐工作流必填字段 expectedVersion 后 -> 评测通过且允许激活
        runtimeStructuredReply.set(Map.of(
                "actionCode", "erp.order.modify",
                "bizObjectId", "SO-3001",
                "status", "APPROVED_OK",
                "expectedVersion", 7
        ));
        runtimeTextReply.set(
                "{\"actionCode\":\"erp.order.modify\",\"bizObjectId\":\"SO-3001\",\"status\":\"APPROVED_OK\",\"expectedVersion\":7}");
        EvalRunEntity alignedPassedEval = runtimeGateService.executeEvalSuite(TENANT, bundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin");
        assertTrue(alignedPassedEval.getPassed(), "补齐工作流必填字段 expectedVersion 后应通过门禁");
        ReleaseCandidateBundleEntity activated = runtimeGateService.activateBundle(TENANT, bundle.getId(), true, "admin");
        assertEquals(ReleaseBundleGateService.STATUS_ACTIVE, activated.getStatus());

        // 3. P0 双路径实际请求逐字段一致性回归：评测与生产共用 WorkflowAiNodeRequestBuilder，
        // 节点配置 inputTemplate / variableTemplates / enableTools=true，且绝不注入 bundle.promptSnapshot
        Map<String, Object> rawNodeConfig = Map.of(
                "agentAppId", agentId.toString(),
                "agentAppCode", "order-change-agent",
                "controlledProposalOnly", false,
                "outputJson", true,
                "enableTools", true,
                "inputTemplate", "订单={{start.orderNo}}，指令={{input}}",
                "variables", Map.of("orderId", "{{start.orderNo}}", "scene", "order_change"),
                "requiredFields", List.of("actionCode", "bizObjectId", "status", "expectedVersion")
        );
        WorkflowAiNodeContractDTO nonControlledNode = WorkflowAiNodeRequestBuilder.fromNodeConfig(
                "ai-node-2", "通用业务分析节点", rawNodeConfig);
        Map<String, Object> caseVars = Map.of("start", Map.of("orderNo", "SO-8888"));
        String caseInput = "核对版本号并变更金额";
        Map<String, Object> prodContextVars = Map.of("start", Map.of("orderNo", "SO-8888"), "input", caseInput);
        WorkflowAiNodeRequestBuilder.BuiltNodeRequest prodBuilt =
                WorkflowAiNodeRequestBuilder.buildFromNodeContract(nonControlledNode, prodContextVars);

        List<AiInvokeRequest> evalCapturedAll = new java.util.ArrayList<>();
        reset(workflowInternalClient, aiExecutionClient);
        when(workflowInternalClient.listAiNodeContracts(any(), anyInt(), anyString()))
                .thenReturn(R.ok(List.of(nonControlledNode)));
        when(aiExecutionClient.invoke(any())).thenAnswer(inv -> {
            evalCapturedAll.add(inv.getArgument(0));
            return R.ok(new AiInvokeResponse(
                    "run-eval-parity", "qwen2.5-32b", "OPENAI_COMPATIBLE", "v1",
                    runtimeTextReply.get(), runtimeStructuredReply.get(),
                    List.of(), List.of(), 100L, 50L, 0L, 150L, BigDecimal.ZERO, 120L,
                    agentId, "order-change-agent", agentVerId));
        });

        ReleaseCandidateBundleEntity parityBundle = runtimeGateService.createCandidateBundle(
                new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "custom_parity_pilot", agentId, agentVerId, wfDefId, 3,
                        modelId, "不应泄漏到工作流节点的额外提示词", "contract-parity"),
                "admin");
        EvalRunEntity parityEval = runtimeGateService.executeEvalSuite(TENANT, parityBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(
                        new ReleaseBundleGateService.EvalCaseInput("p1", caseInput, "APPROVED_OK", caseVars),
                        new ReleaseBundleGateService.EvalCaseInput("p2", caseInput, "APPROVED_OK", caseVars),
                        new ReleaseBundleGateService.EvalCaseInput("p3", caseInput, "APPROVED_OK", caseVars)
                ), 0.9), "admin");
        assertTrue(parityEval.getPassed());
        assertEquals(3, evalCapturedAll.size());
        AiInvokeRequest actualEvalReq = evalCapturedAll.get(0);
        // 逐字段对比：评测发给 Runtime 的请求与生产节点构造完全一致
        assertNull(actualEvalReq.systemPrompt(), "绑定工作流节点时评测绝不能追加 bundle.promptSnapshot");
        assertEquals(prodBuilt.systemPrompt(), actualEvalReq.systemPrompt());
        assertEquals(prodBuilt.userPrompt(), actualEvalReq.userPrompt());
        assertEquals("订单=SO-8888，指令=核对版本号并变更金额", actualEvalReq.userPrompt());
        assertEquals(prodBuilt.variables(), actualEvalReq.variables());
        assertEquals(Map.of("orderId", "SO-8888", "scene", "order_change"), actualEvalReq.variables());
        assertEquals(prodBuilt.enableTools(), actualEvalReq.enableTools());
        assertEquals(Boolean.TRUE, actualEvalReq.enableTools());
        assertEquals(prodBuilt.outputJson(), actualEvalReq.outputJson());

        // 4. P1 旧版门禁通过记录（有 SERVER_EXECUTED 但缺少当前 gateRuleVersion）禁止用于激活与回退
        jdbcTemplate.update(
                "UPDATE platform_admin.eval_run SET detail_json = ?::jsonb WHERE id = ?",
                "[{\"evalSource\":\"SERVER_EXECUTED\",\"caseId\":\"legacy-1\",\"passed\":true}]",
                parityEval.getId());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.activateBundle(TENANT, parityBundle.getId(), false, "admin")).getCode(),
                "旧版门禁评测通过记录禁止用于激活");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.rollbackToBundle(TENANT, parityBundle.getId(), "admin")).getCode(),
                "旧版门禁评测通过记录禁止用于回退");

        // 5. P0 多匹配工作流节点按节点分别评测：Node-1 通过但 Node-2 因自身模板缺失 expectedVersion 失败 -> 必须阻断激活
        WorkflowAiNodeContractDTO multiNode1 = new WorkflowAiNodeContractDTO(
                "ai-node-1", "提案初审节点", agentId, "order-change-agent",
                true, true, false,
                List.of("actionCode", "bizObjectId", "status", "expectedVersion"),
                "NODE1::{{input}}", Map.of("nodeTag", "N1"));
        WorkflowAiNodeContractDTO multiNode2 = new WorkflowAiNodeContractDTO(
                "ai-node-2", "提案复核节点", agentId, "order-change-agent",
                true, true, false,
                List.of("actionCode", "bizObjectId", "status", "expectedVersion"),
                "NODE2::{{input}}", Map.of("nodeTag", "N2"));
        java.util.concurrent.atomic.AtomicBoolean fixNode2Output = new java.util.concurrent.atomic.AtomicBoolean(false);
        reset(workflowInternalClient, aiExecutionClient);
        when(workflowInternalClient.listAiNodeContracts(any(), anyInt(), anyString()))
                .thenReturn(R.ok(List.of(multiNode1, multiNode2)));
        when(aiExecutionClient.invoke(any())).thenAnswer(inv -> {
            AiInvokeRequest req = inv.getArgument(0);
            boolean isNode2 = req.userPrompt() != null && req.userPrompt().startsWith("NODE2::");
            if (isNode2 && !fixNode2Output.get()) {
                return R.ok(new AiInvokeResponse(
                        "run-n2-bad", "qwen2.5-32b", "OPENAI_COMPATIBLE", "v1",
                        "{\"actionCode\":\"erp.order.modify\",\"bizObjectId\":\"SO-4002\",\"status\":\"APPROVED_OK\"}",
                        Map.of("actionCode", "erp.order.modify", "bizObjectId", "SO-4002", "status", "APPROVED_OK"),
                        List.of(), List.of(), 80L, 40L, 0L, 120L, BigDecimal.ZERO, 90L,
                        agentId, "order-change-agent", agentVerId));
            }
            return R.ok(new AiInvokeResponse(
                    "run-ok", "qwen2.5-32b", "OPENAI_COMPATIBLE", "v1",
                    "{\"actionCode\":\"erp.order.modify\",\"bizObjectId\":\"SO-4002\",\"status\":\"APPROVED_OK\",\"expectedVersion\":9}",
                    Map.of("actionCode", "erp.order.modify", "bizObjectId", "SO-4002", "status", "APPROVED_OK", "expectedVersion", 9),
                    List.of(), List.of(), 80L, 40L, 0L, 120L, BigDecimal.ZERO, 90L,
                    agentId, "order-change-agent", agentVerId));
        });
        ReleaseCandidateBundleEntity multiBundle = runtimeGateService.createCandidateBundle(
                new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "pilot_order_change", agentId, agentVerId, wfDefId, 3,
                        modelId, "多节点提示词", "contract-multi"),
                "admin");
        EvalRunEntity multiFailEval = runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin");
        assertEquals(6, multiFailEval.getTotalCases(), "2 个匹配节点 × 3 条必测用例必须分别全部执行");
        assertEquals(3, multiFailEval.getPassedCases());
        assertFalse(multiFailEval.getPassed(), "第 2 个节点未通过时整体门禁必须判失败");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.activateBundle(TENANT, multiBundle.getId(), true, "admin")).getCode(),
                "多节点中存在失败节点时禁止激活");

        fixNode2Output.set(true);
        EvalRunEntity multiPassEval = runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin");
        assertEquals(6, multiPassEval.getTotalCases());
        assertEquals(6, multiPassEval.getPassedCases());
        assertTrue(multiPassEval.getPassed());
        assertEquals(ReleaseBundleGateService.STATUS_ACTIVE,
                runtimeGateService.activateBundle(TENANT, multiBundle.getId(), true, "admin").getStatus());

        // 6. P0 回归：流程同时包含使用 Agent A 的受控节点与配置 Agent B 的普通 AI_AGENT 节点（controlledProposalOnly=false）-> 评测前必须 409 拒绝
        WorkflowAiNodeContractDTO mismatchedOrdinaryAiNode = new WorkflowAiNodeContractDTO(
                "ai-ordinary-other-agent", "普通AI分析节点", UUID.randomUUID(), "other-agent",
                false, false, true,
                List.of(),
                "{{input}}", Map.of());
        when(workflowInternalClient.listAiNodeContracts(any(), anyInt(), anyString()))
                .thenReturn(R.ok(List.of(multiNode1, mismatchedOrdinaryAiNode)));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                        new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin")).getCode(),
                "普通 AI_AGENT 节点配置 Agent B 与发布包冻结 Agent A 不一致时也必须拒绝评测");

        // 6b. P0 回归：单节点流程中调用方构造带 :: 前缀且后缀与托管 ID 相同的追加用例（spoof::pilot-std-1），绝不能被误计为托管用例稀释真实托管失败
        ReleaseBundleGateService.EvalCaseExecutor singleNodeManagedFailExec = (b, m, evalCase) -> {
            boolean failRealManaged1 = "pilot-std-1".equals(evalCase.caseId());
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(), !failRealManaged1, failRealManaged1 ? "FAIL" : "APPROVED_OK", "sim");
        };
        ReleaseBundleGateService spoofGuardGate = new ReleaseBundleGateService(
                definitionMapper, providerMapper, snapshotMapper,
                bundleMapper, evalRunMapper, traceReceiptMapper, singleNodeManagedFailExec, MASTER_KEY);
        spoofGuardGate.setWorkflowInternalClient((defId, version, tenantId) -> R.ok(List.of(multiNode1)));
        List<ReleaseBundleGateService.EvalCaseInput> spoofedPrefixCases = List.of(
                new ReleaseBundleGateService.EvalCaseInput("s1::pilot-std-1", "p1", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("s2::pilot-std-1", "p2", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("s3::pilot-std-1", "p3", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("s4::pilot-std-1", "p4", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("s5::pilot-std-1", "p5", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("s6::pilot-std-1", "p6", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("s7::pilot-std-1", "p7", "APPROVED_OK")
        );
        EvalRunEntity spoofEval = spoofGuardGate.executeEvalSuite(TENANT, multiBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(spoofedPrefixCases, 0.9), "admin");
        assertEquals(10, spoofEval.getTotalCases());
        assertEquals(9, spoofEval.getPassedCases());
        assertFalse(spoofEval.getPassed(), "带 :: 前缀的追加用例绝不能被误计为托管用例稀释真实托管失败");

        // 6c. P1 回归：上一版 v3/v4 门禁通过记录在升级到 v5 后均禁止用于激活与回退
        jdbcTemplate.update(
                "UPDATE platform_admin.eval_run SET passed = TRUE, detail_json = ?::jsonb WHERE id = ?",
                "[{\"evalSource\":\"SERVER_EXECUTED\",\"gateRuleVersion\":\"v6-universal-frozen-agent-required-node-eval\",\"caseId\":\"pilot-std-1\",\"passed\":true}]",
                spoofEval.getId());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> spoofGuardGate.activateBundle(TENANT, multiBundle.getId(), false, "admin")).getCode(),
                "旧版 v4 门禁通过记录禁止用于激活");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> spoofGuardGate.rollbackToBundle(TENANT, multiBundle.getId(), "admin")).getCode(),
                "旧版 v4 门禁通过记录禁止用于回退");

        // 6d. P0 回归：流程同时存在受控节点与仅配置正确 agentAppCode（未配 agentAppId）的普通 AI_AGENT 节点 ->
        // 后者必须被纳入评测；当它失败时整体门禁失败且禁止激活（走 Spring @Autowired 代理 Bean）！
        WorkflowAiNodeContractDTO codeOnlyOrdinaryNode = new WorkflowAiNodeContractDTO(
                "ai-pre-check-code-only", "审批前风控节点", null, "order-change-agent",
                false, true, false,
                List.of("riskLevel", "summary"),
                "PRECHECK::{{input}}", Map.of());
        java.util.concurrent.atomic.AtomicBoolean fixPrecheckNode = new java.util.concurrent.atomic.AtomicBoolean(false);
        reset(workflowInternalClient, aiExecutionClient);
        when(workflowInternalClient.listAiNodeContracts(any(), anyInt(), anyString()))
                .thenReturn(R.ok(List.of(multiNode1, codeOnlyOrdinaryNode)));
        when(aiExecutionClient.invoke(any())).thenAnswer(inv -> {
            AiInvokeRequest req = inv.getArgument(0);
            boolean isPrecheck = req.userPrompt() != null && req.userPrompt().startsWith("PRECHECK::");
            if (isPrecheck && !fixPrecheckNode.get()) {
                return R.ok(new AiInvokeResponse(
                        "run-pre-bad", "qwen2.5-32b", "OPENAI_COMPATIBLE", "v1",
                        "{\"summary\":\"APPROVED_OK\"}",
                        Map.of("summary", "APPROVED_OK"),
                        List.of(), List.of(), 50L, 20L, 0L, 70L, BigDecimal.ZERO, 60L,
                        agentId, "order-change-agent", agentVerId));
            }
            if (isPrecheck) {
                // P1 回归：真实风控节点正文不含 APPROVED_OK，仅输出合法的 riskLevel + summary JSON
                return R.ok(new AiInvokeResponse(
                        "run-pre-ok", "qwen2.5-32b", "OPENAI_COMPATIBLE", "v1",
                        "{\"riskLevel\":\"LOW\",\"summary\":\"订单金额在阈值内，风控校验通过\"}",
                        Map.of("riskLevel", "LOW", "summary", "订单金额在阈值内，风控校验通过"),
                        List.of(), List.of(), 50L, 20L, 0L, 70L, BigDecimal.ZERO, 60L,
                        agentId, "order-change-agent", agentVerId));
            }
            return R.ok(new AiInvokeResponse(
                    "run-ctrl-ok", "qwen2.5-32b", "OPENAI_COMPATIBLE", "v1",
                    "{\"actionCode\":\"erp.order.modify\",\"bizObjectId\":\"SO-5001\",\"status\":\"APPROVED_OK\",\"expectedVersion\":11}",
                    Map.of("actionCode", "erp.order.modify", "bizObjectId", "SO-5001", "status", "APPROVED_OK", "expectedVersion", 11),
                    List.of(), List.of(), 80L, 40L, 0L, 120L, BigDecimal.ZERO, 80L,
                    agentId, "order-change-agent", agentVerId));
        });
        EvalRunEntity codeOnlyFailEval = runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin");
        assertEquals(6, codeOnlyFailEval.getTotalCases(), "仅配置 agentAppCode 的普通节点也必须被纳入评测");
        assertEquals(3, codeOnlyFailEval.getPassedCases());
        assertFalse(codeOnlyFailEval.getPassed(), "审批前仅配编码的普通节点缺必填字段 riskLevel 时必须阻断门禁");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.activateBundle(TENANT, multiBundle.getId(), true, "admin")).getCode());

        fixPrecheckNode.set(true);
        EvalRunEntity codeOnlyPassEval = runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin");
        assertEquals(6, codeOnlyPassEval.getTotalCases());
        assertEquals(6, codeOnlyPassEval.getPassedCases());
        assertTrue(codeOnlyPassEval.getPassed(), "普通风控 JSON 节点输出不含 APPROVED_OK 的正常风控摘要时应按 JSON 必填字段契约通过");

        // P1 回归：为普通风控节点显式绑定专属输入与预期关键词（targetNodeId），独立按专属预期断言
        EvalRunEntity dedicatedNodeEval = runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(
                        ReleaseBundleGateService.EvalCaseInput.forNode(
                                "ai-pre-check-code-only", "risk-case-1", "核查订单风控等级", "风控校验通过")
                ), 0.9), "admin");
        assertEquals(4, dedicatedNodeEval.getTotalCases(), "3 条受控提案托管用例 + 1 条风控节点专属用例");
        assertEquals(4, dedicatedNodeEval.getPassedCases());
        assertTrue(dedicatedNodeEval.getPassed());

        EvalRunEntity dedicatedNodeFailEval = runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(
                        ReleaseBundleGateService.EvalCaseInput.forNode(
                                "ai-pre-check-code-only", "risk-case-miss", "核查订单风控等级", "HIGH_RISK_BLOCKED")
                ), 0.9), "admin");
        assertEquals(4, dedicatedNodeFailEval.getTotalCases());
        assertEquals(3, dedicatedNodeFailEval.getPassedCases());
        assertFalse(dedicatedNodeFailEval.getPassed(), "风控节点专属用例未命中自身预期关键词时必须拦截门禁");

        // P1 回归：调用方显式追加通用断言（managed=false，如要求输出 HIGH）展开到普通 JSON 节点时绝不能被清空；
        // 节点仅返回 LOW 虽然 JSON 字段齐全，但未命中调用方显式断言 HIGH，必须直接判该普通节点的这条用例失败！
        EvalRunEntity explicitGeneralKeywordEval = runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(List.of(
                        new ReleaseBundleGateService.EvalCaseInput("custom-risk-high", "高风险测试", "HIGH")
                ), 0.9), "admin");
        assertEquals(8, explicitGeneralKeywordEval.getTotalCases(), "(3 托管 + 1 追加) * 2 节点 = 8");
        assertEquals(6, explicitGeneralKeywordEval.getPassedCases(), "2 个节点的 3 条托管用例均通过，2 个节点的追加通用断言 HIGH 均应失败（共 6/8）");
        assertFalse(explicitGeneralKeywordEval.getPassed(), "调用方显式设置的通用断言 HIGH 未命中时必须拦截，禁止清空断言");
        JsonNode detailArray = new ObjectMapper().readTree(explicitGeneralKeywordEval.getDetailJson());
        JsonNode ordinaryCustomCase = null;
        for (JsonNode item : detailArray) {
            if ("ai-pre-check-code-only".equals(item.path("workflowNodeId").asText())
                    && "ai-pre-check-code-only::custom-risk-high".equals(item.path("caseId").asText())) {
                ordinaryCustomCase = item;
                break;
            }
        }
        assertNotNull(ordinaryCustomCase, "评测明细中必须包含普通风控节点的 custom-risk-high 用例记录");
        assertFalse(ordinaryCustomCase.path("managedSuite").asBoolean(), "调用方追加通用用例必须标记 managedSuite=false");
        assertFalse(ordinaryCustomCase.path("passed").asBoolean(), "普通风控节点输出 LOW 未命中调用方显式通用断言 HIGH 时，该条用例必须直接判失败");

        // 6e. P0 回归：工作流中存在完全未配置 agentAppId 和 agentAppCode 的 AI_AGENT 节点时，门禁必须 409 拒绝
        WorkflowAiNodeContractDTO unconfiguredAgentNode = new WorkflowAiNodeContractDTO(
                "ai-no-agent", "缺失 Agent 配置节点", null, "   ",
                false, false, false, List.of(), "{{input}}", Map.of());
        when(workflowInternalClient.listAiNodeContracts(any(), anyInt(), anyString()))
                .thenReturn(R.ok(List.of(multiNode1, unconfiguredAgentNode)));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                        new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin")).getCode(),
                "完全未配置 agentAppId/agentAppCode 的 AI_AGENT 节点必须被门禁 409 阻断");
        when(workflowInternalClient.listAiNodeContracts(any(), anyInt(), anyString()))
                .thenReturn(R.ok(List.of(multiNode1, codeOnlyOrdinaryNode)));

        // 6f. P0 回归：无论是否带 pilot_ 前缀，所有走发布门禁的候选包缺少冻结 agentAppVersionId 或 workflowVersion 时，
        // 创建（400）、存量评测（409）、激活（409）均必须统一拒绝，彻底消除两端判定规则不一致
        assertEquals(400, assertThrows(BusinessException.class,
                () -> runtimeGateService.createCandidateBundle(new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "order_change_regular", agentId, null, wfDefId, 3,
                        modelId, "非 pilot_ 前缀缺 Agent 版本", "c"), "admin")).getCode(),
                "普通编码流程创建候选包缺少 agentAppVersionId 也必须拒绝");
        assertEquals(400, assertThrows(BusinessException.class,
                () -> runtimeGateService.createCandidateBundle(new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "order_change_regular", agentId, agentVerId, wfDefId, null,
                        modelId, "非 pilot_ 前缀缺工作流版本", "c"), "admin")).getCode(),
                "普通编码流程创建候选包缺少 workflowVersion 也必须拒绝");
        assertEquals(400, assertThrows(BusinessException.class,
                () -> runtimeGateService.createCandidateBundle(new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "pilot_order_change", agentId, null, wfDefId, 3,
                        modelId, "缺 Agent 版本", "c"), "admin")).getCode(),
                "受控试点创建候选包缺少 agentAppVersionId 必须拒绝");
        assertEquals(400, assertThrows(BusinessException.class,
                () -> runtimeGateService.createCandidateBundle(new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "pilot_order_change", agentId, agentVerId, wfDefId, null,
                        modelId, "缺工作流版本", "c"), "admin")).getCode(),
                "受控试点创建候选包缺少 workflowVersion 必须拒绝");

        // 模拟普通编码存量残缺包（非 pilot_ 前缀，缺 agent_app_version_id）：评测、激活及历史已激活态查询均必须返回 409
        ReleaseCandidateBundleEntity regularBundle = runtimeGateService.createCandidateBundle(
                new ReleaseBundleGateService.CreateBundleCommand(
                        TENANT, "order_change_regular", agentId, agentVerId, wfDefId, 3,
                        modelId, "普通编码完整包", "c"), "admin");

        // P0 回归：无托管套件的普通编码多节点流程，若 3 条用例全用 targetNodeId 指定给节点 A，节点 B 零用例必须 400 拒绝！
        assertEquals(400, assertThrows(BusinessException.class,
                () -> runtimeGateService.executeEvalSuite(TENANT, regularBundle.getId(),
                        new ReleaseBundleGateService.ExecuteEvalCommand(List.of(
                                ReleaseBundleGateService.EvalCaseInput.forNode("ai-node-1", "a1", "p1", "APPROVED_OK"),
                                ReleaseBundleGateService.EvalCaseInput.forNode("ai-node-1", "a2", "p2", "APPROVED_OK"),
                                ReleaseBundleGateService.EvalCaseInput.forNode("ai-node-1", "a3", "p3", "APPROVED_OK")
                        ), 0.9), "admin")).getCode(),
                "专属用例导致其他待评节点零用例时，必须 400 阻断评测，禁止仅凭单节点通过激活");

        jdbcTemplate.update(
                "UPDATE platform_admin.release_candidate_bundle SET agent_app_version_id = NULL, status = 'ACTIVE' WHERE id = ?",
                regularBundle.getId());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.executeEvalSuite(TENANT, regularBundle.getId(),
                        new ReleaseBundleGateService.ExecuteEvalCommand(List.of(
                                new ReleaseBundleGateService.EvalCaseInput("r1", "p1", "APPROVED_OK"),
                                new ReleaseBundleGateService.EvalCaseInput("r2", "p2", "APPROVED_OK"),
                                new ReleaseBundleGateService.EvalCaseInput("r3", "p3", "APPROVED_OK")
                        ), 0.9), "admin")).getCode(),
                "非 pilot_ 前缀存量包缺少冻结 agentAppVersionId 禁止评测");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.activateBundle(TENANT, regularBundle.getId(), false, "admin")).getCode(),
                "非 pilot_ 前缀存量包缺少冻结 agentAppVersionId 禁止激活");
        // P1 回归：历史已 ACTIVE 的残缺包被内部查询接口读取时也必须 409 拦截（走 Spring @Autowired 控制器 Bean）
        assertEquals(409, assertThrows(BusinessException.class,
                () -> internalController.getActiveBundle(TENANT, "order_change_regular")).getCode(),
                "历史已激活但缺少冻结 agentAppVersionId 的残缺包禁止供新实例使用");

        // 模拟 pilot_ 历史存量残缺包（缺 agent_app_version_id 或 workflow_version）：评测与激活前均必须返回 409
        jdbcTemplate.update(
                "UPDATE platform_admin.release_candidate_bundle SET agent_app_version_id = NULL WHERE id = ?",
                multiBundle.getId());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                        new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin")).getCode(),
                "缺少冻结 agentAppVersionId 的存量包禁止评测");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.activateBundle(TENANT, multiBundle.getId(), false, "admin")).getCode(),
                "缺少冻结 agentAppVersionId 的存量包禁止激活");

        jdbcTemplate.update(
                "UPDATE platform_admin.release_candidate_bundle SET agent_app_version_id = ?, workflow_version = NULL WHERE id = ?",
                agentVerId, multiBundle.getId());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.executeEvalSuite(TENANT, multiBundle.getId(),
                        new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin")).getCode(),
                "缺少冻结 workflowVersion 的存量包禁止评测");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeGateService.activateBundle(TENANT, multiBundle.getId(), false, "admin")).getCode(),
                "缺少冻结 workflowVersion 的存量包禁止激活");
        // 恢复 multiBundle 的冻结字段供后续断言使用
        jdbcTemplate.update(
                "UPDATE platform_admin.release_candidate_bundle SET workflow_version = 3 WHERE id = ?",
                multiBundle.getId());

        // 7. P0 回归：4 个节点中第 4 个节点托管用例 2/3（全局托管 11/12=91.7%>=90%），且追加 7 条通过用例将其总通过率拉到 9/10=90%，
        // 仍必须按第 4 个节点自身托管通过率（2/3 < 90%）判失败并阻断激活！
        List<WorkflowAiNodeContractDTO> fourNodes = List.of(
                new WorkflowAiNodeContractDTO("n1", "N1", agentId, "order-change-agent", true, true, false,
                        List.of("actionCode", "bizObjectId", "status"), "N1::{{input}}", Map.of()),
                new WorkflowAiNodeContractDTO("n2", "N2", agentId, "order-change-agent", true, true, false,
                        List.of("actionCode", "bizObjectId", "status"), "N2::{{input}}", Map.of()),
                new WorkflowAiNodeContractDTO("n3", "N3", agentId, "order-change-agent", true, true, false,
                        List.of("actionCode", "bizObjectId", "status"), "N3::{{input}}", Map.of()),
                new WorkflowAiNodeContractDTO("n4", "N4", agentId, "order-change-agent", true, true, false,
                        List.of("actionCode", "bizObjectId", "status"), "N4::{{input}}", Map.of())
        );
        ReleaseBundleGateService.EvalCaseExecutor node4ManagedFailExec = (b, m, evalCase) -> {
            boolean failN4FirstManaged = "n4::pilot-std-1".equals(evalCase.caseId());
            return new ReleaseBundleGateService.EvalCaseOutcome(
                    evalCase.caseId(), !failN4FirstManaged, failN4FirstManaged ? "FAIL" : "APPROVED_OK", "sim");
        };
        ReleaseBundleGateService perNodeManagedGate = new ReleaseBundleGateService(
                definitionMapper, providerMapper, snapshotMapper,
                bundleMapper, evalRunMapper, traceReceiptMapper, node4ManagedFailExec, MASTER_KEY);
        perNodeManagedGate.setWorkflowInternalClient((defId, version, tenantId) -> R.ok(fourNodes));
        List<ReleaseBundleGateService.EvalCaseInput> sevenPads = List.of(
                new ReleaseBundleGateService.EvalCaseInput("pad-1", "p1", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("pad-2", "p2", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("pad-3", "p3", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("pad-4", "p4", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("pad-5", "p5", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("pad-6", "p6", "APPROVED_OK"),
                new ReleaseBundleGateService.EvalCaseInput("pad-7", "p7", "APPROVED_OK")
        );
        EvalRunEntity perNodeEval = perNodeManagedGate.executeEvalSuite(TENANT, multiBundle.getId(),
                new ReleaseBundleGateService.ExecuteEvalCommand(sevenPads, 0.9), "admin");
        assertEquals(40, perNodeEval.getTotalCases());
        assertEquals(39, perNodeEval.getPassedCases());
        assertFalse(perNodeEval.getPassed(), "单节点托管用例 2/3 未达标时，绝不能被跨节点汇总和追加用例平均放行");

        // 8. 工作流节点契约查询失败时按 Fail-Closed 阻断评测（禁止忽略工作流必填字段放行）
        when(workflowInternalClient.listAiNodeContracts(any(), anyInt(), anyString()))
                .thenThrow(new IllegalStateException("workflow service unavailable"));
        assertEquals(503, assertThrows(BusinessException.class,
                () -> runtimeGateService.executeEvalSuite(TENANT, bundle.getId(),
                        new ReleaseBundleGateService.ExecuteEvalCommand(List.of(), 0.9), "admin")).getCode());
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
