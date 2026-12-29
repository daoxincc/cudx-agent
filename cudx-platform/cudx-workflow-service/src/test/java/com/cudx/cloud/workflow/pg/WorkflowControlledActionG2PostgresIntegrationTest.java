package com.cudx.cloud.workflow.pg;

import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.dto.ReconcileActionRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.executor.EndNodeExecutor;
import com.cudx.cloud.workflow.engine.executor.StartNodeExecutor;
import com.cudx.cloud.workflow.entity.WfActionWritebackLedgerEntity;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.service.impl.ControlledActionExecutionGuard;
import com.cudx.cloud.workflow.service.impl.ExternalResultQueryPort;
import com.cudx.cloud.workflow.service.impl.WorkflowCcSupport;
import com.cudx.cloud.workflow.service.impl.WorkflowControlledActionCoordinator;
import com.cudx.cloud.workflow.service.impl.WorkflowDetailViewSupport;
import com.cudx.cloud.workflow.service.impl.WorkflowRuntimeServiceImpl;
import com.cudx.cloud.workflow.service.impl.WorkflowTaskActionSupport;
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
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Wave 1 G2 真实 PostgreSQL 18 故障注入与幂等恢复集成测试。
 */
@ExtendWith(WorkflowPostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = WorkflowPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class WorkflowControlledActionG2PostgresIntegrationTest {

    private static final String TENANT = "tc_wf_g2_pg";
    private static final String SECRET = "wave1-g2-pg-test-secret";

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private WfDefinitionMapper definitionMapper;
    @Autowired
    private WfDefinitionVersionMapper versionMapper;
    @Autowired
    private WfInstanceMapper instanceMapper;
    @Autowired
    private WfNodeExecutionMapper nodeExecutionMapper;
    @Autowired
    private WfTaskMapper taskMapper;
    @Autowired
    private WfControlledActionMapper actionMapper;
    @Autowired
    private WfOutboxEventMapper outboxMapper;
    @Autowired
    private WfActionWritebackLedgerMapper ledgerMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private WorkflowEngine workflowEngine;
    private WorkflowRuntimeServiceImpl runtimeService;

    @DynamicPropertySource
    static void registerDatasourceProperties(DynamicPropertyRegistry registry) {
        if (pgContainer == null) {
            DockerImageName image = DockerImageName.parse("pgvector/pgvector:pg18")
                    .asCompatibleSubstituteFor("postgres");
            pgContainer = new PostgreSQLContainer(image)
                    .withDatabaseName("cudx_wf_g2_it")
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
                CREATE SCHEMA IF NOT EXISTS workflow_center;

                CREATE TABLE IF NOT EXISTS workflow_center.wf_definition (
                    id              UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id       VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id          UUID,
                    cost_org_id     UUID,
                    flow_code       VARCHAR(100) NOT NULL,
                    flow_name       VARCHAR(128) NOT NULL,
                    category        VARCHAR(64)  NOT NULL DEFAULT 'APPROVAL',
                    icon            VARCHAR(64)  NOT NULL DEFAULT 'Share',
                    description     VARCHAR(500) NOT NULL DEFAULT '',
                    current_version INTEGER      NOT NULL DEFAULT 1,
                    draft_graph     JSONB        NOT NULL DEFAULT '{"nodes":[],"edges":[]}'::jsonb,
                    draft_form      JSONB        NOT NULL DEFAULT '[]'::jsonb,
                    status          VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
                    created_by      VARCHAR(64)  NOT NULL DEFAULT 'system',
                    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_by      VARCHAR(64)  NOT NULL DEFAULT 'system',
                    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    deleted         BOOLEAN      NOT NULL DEFAULT FALSE
                );

                CREATE TABLE IF NOT EXISTS workflow_center.wf_definition_version (
                    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id     VARCHAR(64)  NOT NULL DEFAULT 'default',
                    definition_id UUID         NOT NULL,
                    version       INTEGER      NOT NULL,
                    graph_json    JSONB        NOT NULL DEFAULT '{"nodes":[],"edges":[]}'::jsonb,
                    form_schema   JSONB        NOT NULL DEFAULT '[]'::jsonb,
                    published_by  VARCHAR(64)  NOT NULL DEFAULT 'system',
                    published_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS workflow_center.wf_instance (
                    id               UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id        VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id           UUID,
                    definition_id    UUID         NOT NULL,
                    version          INTEGER      NOT NULL,
                    flow_code        VARCHAR(100) NOT NULL,
                    flow_name        VARCHAR(128) NOT NULL,
                    title            VARCHAR(256) NOT NULL,
                    biz_key          VARCHAR(128) NOT NULL DEFAULT '',
                    request_id       VARCHAR(128),
                    request_digest   VARCHAR(64),
                    starter_id       VARCHAR(64)  NOT NULL,
                    starter_name     VARCHAR(128) NOT NULL DEFAULT '',
                    status           VARCHAR(32)  NOT NULL DEFAULT 'RUNNING',
                    current_node_ids JSONB        NOT NULL DEFAULT '[]'::jsonb,
                    form_data           JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    variables           JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    frozen_dependencies JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    error_message       TEXT,
                    started_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    finished_at      TIMESTAMPTZ,
                    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_instance_tenant_request_id
                    ON workflow_center.wf_instance (tenant_id, request_id)
                    WHERE request_id IS NOT NULL AND request_id <> '';

                CREATE TABLE IF NOT EXISTS workflow_center.wf_node_execution (
                    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id     VARCHAR(64)  NOT NULL DEFAULT 'default',
                    instance_id   UUID         NOT NULL,
                    node_id       VARCHAR(100) NOT NULL,
                    node_name     VARCHAR(128) NOT NULL DEFAULT '',
                    node_type     VARCHAR(32)  NOT NULL,
                    status        VARCHAR(32)  NOT NULL DEFAULT 'RUNNING',
                    input_data    JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    output_data   JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    token_usage   JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    duration_ms   BIGINT       NOT NULL DEFAULT 0,
                    error_message TEXT,
                    started_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    finished_at   TIMESTAMPTZ
                );

                CREATE TABLE IF NOT EXISTS workflow_center.wf_controlled_action (
                    id                  UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id           VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id              UUID,
                    instance_id         UUID         NOT NULL,
                    node_execution_id   UUID,
                    run_id              VARCHAR(64),
                    action_code         VARCHAR(128) NOT NULL,
                    action_version      VARCHAR(32)  NOT NULL DEFAULT 'v1',
                    endpoint_code       VARCHAR(100) NOT NULL DEFAULT '',
                    biz_object_id       VARCHAR(128) NOT NULL DEFAULT '',
                    biz_object_version  VARCHAR(64)  NOT NULL DEFAULT '',
                    normalized_params   JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    params_hash         VARCHAR(64)  NOT NULL DEFAULT '',
                    starter_id          VARCHAR(64)  NOT NULL DEFAULT '',
                    approver_id         VARCHAR(64),
                    approved_at         TIMESTAMPTZ,
                    status              VARCHAR(32)  NOT NULL DEFAULT 'PENDING_APPROVAL',
                    external_receipt_id VARCHAR(128),
                    external_message    TEXT,
                    writeback_status    VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
                    reconcile_assignee  VARCHAR(64),
                    attempt_count       INT          NOT NULL DEFAULT 0,
                    lease_owner         VARCHAR(128),
                    lease_until         TIMESTAMPTZ,
                    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS workflow_center.wf_outbox_event (
                    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id     VARCHAR(64)  NOT NULL DEFAULT 'default',
                    action_id     UUID         NOT NULL,
                    instance_id   UUID         NOT NULL,
                    event_type    VARCHAR(64)  NOT NULL DEFAULT 'ACTION_CONFIRMED_WRITEBACK',
                    dedup_key     VARCHAR(128) NOT NULL,
                    payload_json  JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    status        VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
                    retry_count   INT          NOT NULL DEFAULT 0,
                    next_retry_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    last_error    TEXT,
                    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_outbox_tenant_dedup
                    ON workflow_center.wf_outbox_event (tenant_id, dedup_key);

                CREATE TABLE IF NOT EXISTS workflow_center.wf_action_writeback_ledger (
                    id                  UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id           VARCHAR(64)  NOT NULL DEFAULT 'default',
                    dedup_key           VARCHAR(128) NOT NULL,
                    action_id           UUID         NOT NULL,
                    instance_id         UUID         NOT NULL,
                    external_receipt_id VARCHAR(128) NOT NULL DEFAULT '',
                    payload_json        JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_writeback_ledger_dedup
                    ON workflow_center.wf_action_writeback_ledger (tenant_id, dedup_key);
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化 G2 测试表结构失败", ex);
        }
    }

    @BeforeEach
    void setUp() {
        UserContextHolder.clear();
        cleanData();
        WorkflowListenerDispatcher listenerDispatcher = mock(WorkflowListenerDispatcher.class);
        List<NodeExecutor> executors = List.of(new StartNodeExecutor(), new EndNodeExecutor());
        workflowEngine = new WorkflowEngine(executors, instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper);
        WorkflowFormService formService = mock(WorkflowFormService.class);
        when(formService.filterAndValidateForStart(any(), any(), any())).thenAnswer(inv -> inv.getArgument(2));
        runtimeService = new WorkflowRuntimeServiceImpl(
                definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                workflowEngine, formService, objectMapper,
                mock(WorkflowDetailViewSupport.class), mock(WorkflowTaskActionSupport.class), mock(WorkflowCcSupport.class)
        );
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        cleanData();
    }

    @Test
    @DisplayName("G2-1: 流程发起 request_id 跨 Run 幂等 + 访问权 403 拦截 + 摘要冲突 409 拦截")
    void startInstance_idempotentWithAuthAndDigestChecks() {
        UUID defId = insertPublishedSimpleFlow("""
                {"nodes":[{"id":"start","type":"START","label":"开始"},{"id":"end","type":"END","label":"结束"}],
                 "edges":[{"source":"start","target":"end"}]}
                """);
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UserContext alice = new UserContext("u-alice", "alice", TENANT, Set.of("USER"), Set.of("*"),
                false, orgA.toString(), "研发部", DataScopeType.SELF, Set.of());
        UserContext bob = new UserContext("u-bob", "bob", TENANT, Set.of("USER"), Set.of("*"),
                false, orgB.toString(), "财务部", DataScopeType.SELF, Set.of());

        UserContextHolder.set(alice);
        StartInstanceRequest req1 = new StartInstanceRequest(defId, "订单变更", "SO-1001", Map.of("amount", 500), "req-idem-001");
        WfInstanceEntity inst1 = runtimeService.startInstance(alice, req1);
        WfInstanceEntity inst2 = runtimeService.startInstance(alice, req1);
        assertEquals(inst1.getId(), inst2.getId());
        Integer totalRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM workflow_center.wf_instance WHERE tenant_id = ?", Integer.class, TENANT);
        assertEquals(1, totalRows);

        // 同 requestId 不同参数 -> 409
        StartInstanceRequest diffReq = new StartInstanceRequest(defId, "订单变更", "SO-1001", Map.of("amount", 999), "req-idem-001");
        assertEquals(409, assertThrows(BusinessException.class, () -> runtimeService.startInstance(alice, diffReq)).getCode());

        // 跨用户借已知 requestId 探测 -> 403
        UserContextHolder.set(bob);
        assertEquals(403, assertThrows(BusinessException.class, () -> runtimeService.startInstance(bob, req1)).getCode());
    }

    @Test
    @DisplayName("G2-2: 外部已落账但本地超时 -> 租约过期先核对不重发 -> 同事务防重回写 -> 引擎续跑完结")
    void externalEffectiveButLocalTimeout_verifiesWithoutDoubleWriteAndCompletesFlow() throws Exception {
        UUID defId = insertPublishedSimpleFlow("""
                {"nodes":[
                  {"id":"start","type":"START","label":"开始"},
                  {"id":"act1","type":"HTTP","label":"受控写入"},
                  {"id":"end","type":"END","label":"结束"}
                ],"edges":[
                  {"source":"start","target":"act1"},
                  {"source":"act1","target":"end"}
                ]}
                """);
        UUID instId = insertWaitingActionInstance(defId, "act1", false);
        UUID nodeExecId = insertNodeExecution(instId, "act1", "WAITING_ACTION");

        Map<String, Object> params = Map.of("orderId", "SO-888", "amount", 1200, "bizObjectVersion", "v3");
        UUID actionId = insertApprovedAction(instId, nodeExecId, params);

        // 模拟测试 ERP：第一次写入已实际落账，但返回网络超时 502；绝不允许收到第二次写请求！
        AtomicInteger erpWriteCalls = new AtomicInteger(0);
        IntegrationClient faultyErpClient = mock(IntegrationClient.class);
        when(faultyErpClient.invoke(any(IntegrationInvokeRequest.class))).thenAnswer(inv -> {
            erpWriteCalls.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), false, 504, IntegrationProtocol.REST, 3000L, "", Map.of(), "Gateway Timeout"));
        });

        // 外部核对接口回报：该 actionId 已实际落账，回执号 ERP-RCPT-888
        ExternalResultQueryPort queryPort = action ->
                ExternalResultQueryPort.QueryResult.confirmedEffective("ERP-RCPT-888", "ERP 已落账");

        ControlledActionExecutionGuard guard = new ControlledActionExecutionGuard(
                actionMapper, faultyErpClient, objectMapper, null, SECRET);
        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, guard, queryPort, objectMapper);

        // 1. Worker-A 认领执行 -> 遇 504 保持 EXECUTING，不提前结束实例
        assertTrue(coordinator.claimAndExecuteApproved(actionId, "worker-a"));
        assertEquals(1, erpWriteCalls.get());
        assertEquals(ControlledActionStatus.EXECUTING.name(), actionMapper.selectById(actionId).getStatus());
        assertEquals(WorkflowInstanceStatus.WAITING_ACTION.name(), instanceMapper.selectById(instId).getStatus());

        // 2. 模拟 Worker-A 宕机租约过期 -> Worker-B 恢复：先核对外部结果（不重发写请求）
        jdbcTemplate.update("UPDATE workflow_center.wf_controlled_action SET lease_until = NOW() - INTERVAL '5 seconds' WHERE id = ?", actionId);
        ControlledActionStatus afterVerify = coordinator.recoverByExternalVerification(actionId, "worker-b");
        assertEquals(ControlledActionStatus.CONFIRMED, afterVerify);
        assertEquals(1, erpWriteCalls.get());

        // 3. 模拟「回写已生效、Outbox 未标完成」宕机窗口：先写入一条同 dedup_key 账本，再跑 Outbox 补偿
        WfOutboxEventEntity outbox = outboxMapper.selectList(null).getFirst();
        WfActionWritebackLedgerEntity preLedger = new WfActionWritebackLedgerEntity();
        preLedger.setId(UUID.randomUUID());
        preLedger.setTenantId(TENANT);
        preLedger.setDedupKey(outbox.getDedupKey());
        preLedger.setActionId(actionId);
        preLedger.setInstanceId(instId);
        preLedger.setExternalReceiptId("ERP-RCPT-888");
        preLedger.setPayloadJson("{}");
        preLedger.setCreatedAt(OffsetDateTime.now());
        ledgerMapper.insertIgnoreConflict(preLedger);

        assertTrue(coordinator.processOutboxEvent(outbox.getId()));
        // 防重账本仅 1 条，Outbox 标 DONE，实例已推进至 COMPLETED
        Integer ledgerCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM workflow_center.wf_action_writeback_ledger WHERE tenant_id = ?", Integer.class, TENANT);
        assertEquals(1, ledgerCount);
        assertEquals(WorkflowControlledActionCoordinator.OUTBOX_DONE, outboxMapper.selectById(outbox.getId()).getStatus());
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instanceMapper.selectById(instId).getStatus());

        // 4. 重复补偿续跑幂等安全
        coordinator.resumeActionIfWritebackDone(actionId);
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instanceMapper.selectById(instId).getStatus());
    }

    @Test
    @DisplayName("G2-3: 连续 UNKNOWN(404) 转 RESULT_UNKNOWN 停重试 -> 人工对账裁决 + 晚到回调单调终态保护 + 并行等待保留")
    void unknownEscalatesToManualReconcile_monotonicTerminalAndParallelWaitingPreserved() throws Exception {
        UUID defId = insertPublishedSimpleFlow("""
                {"nodes":[
                  {"id":"start","type":"START","label":"开始"},
                  {"id":"act1","type":"HTTP","label":"受控写入"},
                  {"id":"appr1","type":"APPROVAL","label":"并行人工复核"}
                ],"edges":[
                  {"source":"start","target":"act1"},
                  {"source":"start","target":"appr1"}
                ]}
                """);
        UUID instId = insertWaitingActionInstance(defId, "act1", true);
        UUID actExecId = insertNodeExecution(instId, "act1", "WAITING_ACTION");
        insertNodeExecution(instId, "appr1", "WAITING");

        UUID actionId = insertApprovedAction(instId, actExecId, Map.of("orderId", "SO-999"));
        jdbcTemplate.update("UPDATE workflow_center.wf_controlled_action SET status = 'ACCEPTED' WHERE id = ?", actionId);

        AtomicReference<ExternalResultQueryPort.QueryResult> queryResp =
                new AtomicReference<>(ExternalResultQueryPort.QueryResult.unknown("HTTP 404 暂未查到单据"));
        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, mock(ControlledActionExecutionGuard.class), a -> queryResp.get(), objectMapper);

        // 1. 连续 3 次 UNKNOWN（含普通 404）绝不判拒绝，第 3 次迁入 RESULT_UNKNOWN 移交人工对账
        assertEquals(ControlledActionStatus.ACCEPTED, coordinator.recoverByExternalVerification(actionId, "w1"));
        assertEquals(ControlledActionStatus.ACCEPTED, coordinator.recoverByExternalVerification(actionId, "w1"));
        assertEquals(ControlledActionStatus.RESULT_UNKNOWN, coordinator.recoverByExternalVerification(actionId, "w1"));
        assertNotNull(actionMapper.selectById(actionId).getReconcileAssignee());

        // 2. 人工对账裁决 CONFIRMED_EFFECTIVE -> 落库 RECONCILED_CONFIRMED
        WfControlledActionEntity reconciled = coordinator.reconcileAction(
                actionId, new ReconcileActionRequest("CONFIRMED_EFFECTIVE", "ERP-MANUAL-999", "财务人工核实已入账"), "fin-auditor");
        assertEquals(ControlledActionStatus.RECONCILED_CONFIRMED.name(), reconciled.getStatus());

        // 3. 晚到冲突回调（CONFIRMED_REJECTED）被单调终态保护忽略，绝不覆盖已确认终态！
        assertEquals(ControlledActionStatus.RECONCILED_CONFIRMED,
                coordinator.handleExternalCallback(actionId, ExternalResultQueryPort.QueryResult.confirmedRejected("晚到旧拒绝")));
        assertEquals(ControlledActionStatus.RECONCILED_CONFIRMED.name(), actionMapper.selectById(actionId).getStatus());

        // 4. Outbox 回写推进动作分支后，因并行人工分支 appr1 仍在 WAITING，实例绝不提前结束，保留 WAITING_HUMAN 与 appr1！
        WfOutboxEventEntity outbox = outboxMapper.selectList(null).getFirst();
        assertTrue(coordinator.processOutboxEvent(outbox.getId()));
        WfInstanceEntity afterResume = instanceMapper.selectById(instId);
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), afterResume.getStatus());
        assertTrue(afterResume.getCurrentNodeIds().contains("appr1"));
    }

    private UUID insertPublishedSimpleFlow(String graphJson) {
        UUID defId = UUID.randomUUID();
        WfDefinitionEntity def = new WfDefinitionEntity();
        def.setId(defId);
        def.setTenantId(TENANT);
        def.setFlowCode("pilot_order_change_" + defId.toString().substring(0, 6));
        def.setFlowName("试点订单变更流程");
        def.setCategory("APPROVAL");
        def.setIcon("Share");
        def.setDescription("");
        def.setCurrentVersion(1);
        def.setDraftGraph(graphJson);
        def.setDraftForm("[]");
        def.setStatus("PUBLISHED");
        def.setCreatedBy("admin");
        def.setUpdatedBy("admin");
        def.setCreatedAt(OffsetDateTime.now());
        def.setUpdatedAt(OffsetDateTime.now());
        def.setDeleted(false);
        definitionMapper.insert(def);

        WfDefinitionVersionEntity ver = new WfDefinitionVersionEntity();
        ver.setId(UUID.randomUUID());
        ver.setTenantId(TENANT);
        ver.setDefinitionId(defId);
        ver.setVersion(1);
        ver.setGraphJson(graphJson);
        ver.setFormSchema("[]");
        ver.setPublishedBy("admin");
        ver.setPublishedAt(OffsetDateTime.now());
        versionMapper.insert(ver);
        return defId;
    }

    private UUID insertWaitingActionInstance(UUID defId, String actionNodeId, boolean withParallelHuman) {
        UUID instId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId(TENANT);
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setFlowCode("pilot_order_change");
        inst.setFlowName("试点订单变更流程");
        inst.setTitle("订单变更单");
        inst.setBizKey("SO-TEST");
        inst.setStarterId("starter-1");
        inst.setStarterName("发起人");
        inst.setStatus(withParallelHuman ? WorkflowInstanceStatus.WAITING_HUMAN.name() : WorkflowInstanceStatus.WAITING_ACTION.name());
        inst.setCurrentNodeIds(withParallelHuman ? "[\"" + actionNodeId + "\",\"appr1\"]" : "[\"" + actionNodeId + "\"]");
        inst.setFormData("{}");
        inst.setVariables("{}");
        inst.setStartedAt(OffsetDateTime.now());
        inst.setUpdatedAt(OffsetDateTime.now());
        instanceMapper.insert(inst);
        return instId;
    }

    private UUID insertNodeExecution(UUID instId, String nodeId, String status) {
        UUID id = UUID.randomUUID();
        WfNodeExecutionEntity exec = new WfNodeExecutionEntity();
        exec.setId(id);
        exec.setTenantId(TENANT);
        exec.setInstanceId(instId);
        exec.setNodeId(nodeId);
        exec.setNodeName(nodeId);
        exec.setNodeType("HTTP");
        exec.setStatus(status);
        exec.setInputData("{}");
        exec.setOutputData("{}");
        exec.setTokenUsage("{}");
        exec.setDurationMs(0L);
        exec.setStartedAt(OffsetDateTime.now());
        nodeExecutionMapper.insert(exec);
        return id;
    }

    private UUID insertApprovedAction(UUID instId, UUID nodeExecId, Map<String, Object> params) throws Exception {
        UUID actionId = UUID.randomUUID();
        String canonical = objectMapper.writeValueAsString(ControlledActionTokenSigner.canonicalizeValue(params));
        WfControlledActionEntity action = new WfControlledActionEntity();
        action.setId(actionId);
        action.setTenantId(TENANT);
        action.setInstanceId(instId);
        action.setNodeExecutionId(nodeExecId);
        action.setActionCode("erp.order.modify");
        action.setActionVersion("v1");
        action.setEndpointCode("erp.order.modify");
        action.setBizObjectId(String.valueOf(params.getOrDefault("orderId", "SO-1")));
        action.setBizObjectVersion(String.valueOf(params.getOrDefault("bizObjectVersion", "")));
        action.setNormalizedParams(canonical);
        action.setParamsHash(ControlledActionTokenSigner.sha256Hex(canonical));
        action.setStarterId("starter-1");
        action.setApproverId("approver-1");
        action.setApprovedAt(OffsetDateTime.now());
        action.setStatus(ControlledActionStatus.APPROVED.name());
        action.setWritebackStatus(WorkflowControlledActionCoordinator.WRITEBACK_PENDING);
        action.setAttemptCount(0);
        action.setCreatedAt(OffsetDateTime.now());
        action.setUpdatedAt(OffsetDateTime.now());
        actionMapper.insert(action);
        return actionId;
    }

    private void cleanData() {
        jdbcTemplate.update("DELETE FROM workflow_center.wf_action_writeback_ledger WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_outbox_event WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_controlled_action WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_node_execution WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_instance WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_definition_version WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_definition WHERE tenant_id = ?", TENANT);
    }
}
