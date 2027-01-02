package com.cudx.cloud.workflow.pg;

import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.api.workflow.ai.WorkflowActiveBundleSnapshot;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.api.workflow.ai.WorkflowTraceReceiptPatchRequest;
import com.cudx.cloud.api.workflow.ai.WorkflowTraceStartRequest;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.ReconcileActionRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.executor.ApprovalNodeExecutor;
import com.cudx.cloud.workflow.engine.executor.ParallelNodeExecutor;
import com.cudx.cloud.workflow.engine.executor.EndNodeExecutor;
import com.cudx.cloud.workflow.engine.executor.StartNodeExecutor;
import com.cudx.cloud.workflow.entity.WfActionWritebackLedgerEntity;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.WorkflowOutboxEventType;
import com.cudx.cloud.workflow.enums.WorkflowOutboxStatus;
import com.cudx.cloud.workflow.form.WorkflowFormService;
import com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper;
import com.cudx.cloud.workflow.mapper.WfBizDocumentStatusMapper;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.api.system.dto.SystemUserAuthDTO;
import com.cudx.cloud.workflow.controlledaction.ControlledActionExecutionGuard;
import com.cudx.cloud.workflow.controlledaction.SystemAuthPreExecutionVerifier;
import com.cudx.cloud.workflow.controlledaction.ExternalResultQueryPort;
import com.cudx.cloud.workflow.controlledaction.WorkflowBusinessWritebackHandler;
import com.cudx.cloud.workflow.service.impl.WorkflowCcSupport;
import com.cudx.cloud.workflow.controlledaction.WorkflowControlledActionCoordinator;
import com.cudx.cloud.workflow.controlledaction.ControlledActionWritebackHandler;
import com.cudx.cloud.workflow.service.impl.WorkflowDetailViewSupport;
import com.cudx.cloud.workflow.service.impl.WorkflowRuntimeServiceImpl;
import com.cudx.cloud.workflow.task.WorkflowTaskActionSupport;
import com.cudx.cloud.api.notify.NoticeSender;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.client.support.HttpRequestWrapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Wave 1 G2 真实 PostgreSQL 18 故障注入与幂等恢复集成测试。
 */
@ExtendWith(WorkflowPostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = {WorkflowPgTestApplication.class, WorkflowControlledActionG2PostgresIntegrationTest.G2TestConfig.class},
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class WorkflowControlledActionG2PostgresIntegrationTest {

    @TestConfiguration
    @Import({WorkflowTaskActionSupport.class, ApprovalNodeExecutor.class, WorkflowControlledActionCoordinator.class})
    static class G2TestConfig {
        @Bean
        ObjectMapper g2ObjectMapper() {
            return new ObjectMapper();
        }

        @Bean
        WorkflowFormService g2WorkflowFormService(ObjectMapper objectMapper) {
            return new WorkflowFormService(objectMapper);
        }

        @Bean
        WorkflowEngine g2WorkflowEngine(
                WfInstanceMapper instanceMapper,
                WfNodeExecutionMapper nodeExecutionMapper,
                ObjectMapper objectMapper,
                ApprovalNodeExecutor approvalExecutor
        ) {
            return new WorkflowEngine(
                    List.of(new StartNodeExecutor(), approvalExecutor, new ParallelNodeExecutor(nodeExecutionMapper, objectMapper), new EndNodeExecutor()),
                    instanceMapper,
                    nodeExecutionMapper,
                    mock(WorkflowListenerDispatcher.class),
                    objectMapper
            );
        }

        @Bean
        WorkflowRuntimeServiceImpl g2WorkflowRuntimeService(
                WfDefinitionMapper definitionMapper,
                WfDefinitionVersionMapper versionMapper,
                WfInstanceMapper instanceMapper,
                WfNodeExecutionMapper nodeExecutionMapper,
                WfTaskMapper taskMapper,
                WorkflowEngine workflowEngine,
                WorkflowFormService formService,
                ObjectMapper objectMapper,
                WfControlledActionMapper actionMapper,
                WorkflowReleaseBundleClient releaseBundleClient,
                WfOutboxEventMapper outboxMapper
        ) {
            return new WorkflowRuntimeServiceImpl(
                    definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                    workflowEngine, formService, objectMapper,
                    mock(WorkflowDetailViewSupport.class),
                    mock(WorkflowTaskActionSupport.class),
                    mock(WorkflowCcSupport.class),
                    actionMapper, releaseBundleClient, outboxMapper
            );
        }
    }

    private static final String TENANT = "tc_wf_g2_pg";
    private static final String SECRET = "wave1-g2-pg-test-secret";

    @Autowired
    private WfDefinitionMapper definitionMapper;
    @Autowired
    private PlatformTransactionManager transactionManager;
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
    private WfBizDocumentStatusMapper bizDocumentStatusMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private WorkflowEngine workflowEngine;
    @Autowired
    private WorkflowRuntimeServiceImpl runtimeService;
    @Autowired
    private WorkflowControlledActionCoordinator recoveryCoordinator;
    @MockitoBean
    private ControlledActionExecutionGuard executionGuard;
    @MockitoBean
    private ControlledActionWritebackHandler writebackHandler;
    @Autowired
    private WorkflowTaskActionSupport approvalActions;
    @MockitoBean
    private WorkflowParticipantResolver participants;
    @MockitoBean
    private WorkflowListenerDispatcher listeners;
    @MockitoBean
    private NoticeSender notices;
    @MockitoBean
    private WorkflowReleaseBundleClient releaseBundleClient;

    @DynamicPropertySource
    static void registerDatasourceProperties(DynamicPropertyRegistry registry) {
        WorkflowPostgresEnvAvailableCondition.registerDatabase(registry, "cudx_wf_g2_it",
                WorkflowControlledActionG2PostgresIntegrationTest::ensureTablesInitialized);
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
                    node_execution_id         UUID,
                    run_id                    VARCHAR(64),
                    source_agent_app_id       UUID,
                    source_agent_app_code     VARCHAR(128),
                    source_agent_node_exec_id UUID,
                    action_code               VARCHAR(128) NOT NULL,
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

                CREATE TABLE IF NOT EXISTS workflow_center.wf_task (
                    id                UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id            UUID,
                    instance_id       UUID         NOT NULL,
                    node_execution_id UUID         NOT NULL,
                    action_id         UUID,
                    flow_name         VARCHAR(128) NOT NULL DEFAULT '',
                    instance_title    VARCHAR(255) NOT NULL DEFAULT '',
                    starter_name      VARCHAR(128) NOT NULL DEFAULT '',
                    node_id           VARCHAR(64)  NOT NULL,
                    node_name         VARCHAR(128) NOT NULL DEFAULT '',
                    assignee_id       VARCHAR(64)  NOT NULL,
                    assignee_name     VARCHAR(128) NOT NULL DEFAULT '',
                    approval_mode     VARCHAR(32)  NOT NULL DEFAULT 'ANY',
                    sequence_order    INT          NOT NULL DEFAULT 0,
                    status            VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
                    comment           TEXT,
                    remind_at         TIMESTAMPTZ,
                    due_at            TIMESTAMPTZ,
                    timeout_action    VARCHAR(32),
                    timeout_handled   BOOLEAN      NOT NULL DEFAULT FALSE,
                    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    handled_at        TIMESTAMPTZ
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

                CREATE TABLE IF NOT EXISTS workflow_center.wf_biz_document_status (
                    id                       UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id                VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id                   UUID,
                    biz_object_type          VARCHAR(64)  NOT NULL DEFAULT 'ORDER',
                    biz_object_id            VARCHAR(128) NOT NULL,
                    biz_object_version       VARCHAR(64)  NOT NULL DEFAULT '',
                    business_status          VARCHAR(64)  NOT NULL DEFAULT 'CONFIRMED_EFFECTIVE',
                    last_instance_id         UUID,
                    last_action_id           UUID         NOT NULL,
                    last_action_code         VARCHAR(128) NOT NULL DEFAULT '',
                    last_external_receipt_id VARCHAR(128) NOT NULL DEFAULT '',
                    payload_snapshot         JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    created_at               TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at               TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_biz_document_status_obj
                    ON workflow_center.wf_biz_document_status (tenant_id, biz_object_type, biz_object_id);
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
        reset(releaseBundleClient);
        assertTrue(AopUtils.isAopProxy(runtimeService), "WorkflowRuntimeServiceImpl 必须走 Spring 事务代理 Bean");
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        cleanData();
    }

    /** 并行分支退回上一级必须重走共同上游，不能跳进同时派发的兄弟分支。 */
    @Test
    void parallelReturnReplaysForkAndCompletesJoin() {
        UserContext user = new UserContext("reviewer", "审核人", TENANT, Set.of("USER"), Set.of("*"),
                false, UUID.randomUUID().toString(), "研发部", DataScopeType.SELF, Set.of());
        UserContextHolder.set(user);
        when(listeners.dispatch(any())).thenReturn(Map.of());
        when(participants.resolve(any(), any(), any()))
                .thenReturn(List.of(new WorkflowParticipantResolver.ResolvedParticipant("reviewer", "审核人")));
        UUID definition = insertPublishedSimpleFlow("""
                {"nodes":[{"id":"start","type":"START"},{"id":"head","type":"APPROVAL"},
                  {"id":"fork","type":"PARALLEL","config":{"mode":"FORK"}},
                  {"id":"a","type":"APPROVAL"},{"id":"b","type":"APPROVAL","config":{"rejectStrategy":"PREVIOUS"}},
                  {"id":"join","type":"PARALLEL","config":{"mode":"JOIN","joinStrategy":"ALL"}},
                  {"id":"end","type":"END"}],
                 "edges":[{"source":"start","target":"head"},{"source":"head","target":"fork"},
                  {"source":"fork","target":"a"},{"source":"fork","target":"b"},
                  {"source":"a","target":"join"},{"source":"b","target":"join"},{"source":"join","target":"end"}]}
                """);
        UUID id = runtimeService.startInstance(user,
                new StartInstanceRequest(definition, "退回复核", "parallel-return", Map.of(), "parallel-return")).getId();
        HandleTaskRequest approve = new HandleTaskRequest(TaskHandleAction.APPROVE, "通过", null);
        approvalActions.handleTask(user, pendingTaskId(id, "head"), approve);
        approvalActions.returnTask(user, pendingTaskId(id, "b"), new ReturnTaskRequest(null, "重新审核"));
        approvalActions.handleTask(user, pendingTaskId(id, "head"), approve);
        approvalActions.handleTask(user, pendingTaskId(id, "a"), approve);
        approvalActions.handleTask(user, pendingTaskId(id, "b"), approve);
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instanceMapper.selectById(id).getStatus());
    }

    /**
     * 获取指定节点的唯一待办。
     *
     * @param instanceId 实例标识
     * @param nodeId 节点标识
     * @return 待办标识
     */
    private UUID pendingTaskId(UUID instanceId, String nodeId) {
        WfTaskEntity task = taskMapper.selectOne(new LambdaQueryWrapper<WfTaskEntity>()
                .eq(WfTaskEntity::getInstanceId, instanceId)
                .eq(WfTaskEntity::getNodeId, nodeId)
                .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name()));
        assertNotNull(task, "未找到预期待办：" + nodeId);
        return task.getId();
    }

    /** 回写恢复已提交后即使立即重试再次失败，挂起实例也不能保留上一次的终态信息。 */
    @Test
    void retryRestoresActiveInstanceWithoutFailureMetadata() throws Exception {
        assertTrue(AopUtils.isAopProxy(recoveryCoordinator));
        UUID definition = insertPublishedSimpleFlow("""
                {"nodes":[{"id":"start","type":"START"},{"id":"act1","type":"HTTP"},{"id":"end","type":"END"}],
                 "edges":[{"source":"start","target":"act1"},{"source":"act1","target":"end"}]}
                """);
        UUID instanceId = insertWaitingActionInstance(definition, "act1", false);
        UUID executionId = insertNodeExecution(instanceId, "act1", "FAILED");
        UUID actionId = insertApprovedAction(instanceId, executionId, Map.of("orderId", "retry-1"));
        jdbcTemplate.update("""
                UPDATE workflow_center.wf_instance SET status = 'FAILED', error_message = 'old failure',
                finished_at = NOW() WHERE id = ?
                """, instanceId);
        jdbcTemplate.update("""
                UPDATE workflow_center.wf_controlled_action SET status = 'CONFIRMED', writeback_status = 'FAILED'
                WHERE id = ?
                """, actionId);
        when(writebackHandler.applyBusinessWriteback(any(), any())).thenThrow(new IllegalStateException("模拟回写失败"));
        recoveryCoordinator.retryFailedWriteback(actionId, "operator");
        WfInstanceEntity restored = instanceMapper.selectById(instanceId);
        assertEquals(WorkflowInstanceStatus.WAITING_ACTION.name(), restored.getStatus());
        assertNull(restored.getErrorMessage());
        assertNull(restored.getFinishedAt());
    }

    /** 从发起到完结，验证延期、转人工与真实超时在事务入口的分界。 */
    @Test
    void staleAutoApprovalCannotCompleteHumanTask() {
        assertTrue(AopUtils.isAopProxy(approvalActions));
        UserContext approver = new UserContext("u-test", "审批人", TENANT, Set.of("USER"), Set.of("*"),
                false, UUID.randomUUID().toString(), "研发部", DataScopeType.SELF, Set.of());
        UserContextHolder.set(approver);
        when(listeners.dispatch(any())).thenReturn(Map.of());
        when(participants.resolve(any(), any(), any()))
                .thenReturn(List.of(new WorkflowParticipantResolver.ResolvedParticipant("u-test", "审批人")));
        UUID defId = insertPublishedSimpleFlow("""
                {"nodes":[{"id":"start","type":"START","label":"开始"},
                {"id":"review","type":"APPROVAL","label":"审核","config":{"timeoutAction":"AUTO_APPROVE","timeoutHours":24}},
                {"id":"end","type":"END","label":"结束"}],
                "edges":[{"source":"start","target":"review"},{"source":"review","target":"end"}]}
                """);
        WfInstanceEntity instance = runtimeService.startInstance(approver,
                new StartInstanceRequest(defId, "超时复核", "timeout-review", Map.of(), "timeout-review"));
        WfTaskEntity task = taskMapper.selectOne(new LambdaQueryWrapper<WfTaskEntity>()
                .eq(WfTaskEntity::getInstanceId, instance.getId()));
        assertTrue(task.getDueAt().isAfter(OffsetDateTime.now()));
        assertThrows(BusinessException.class,
                () -> approvalActions.autoApproveOverdueTask(approver, task.getId(), "未到期"));

        // 模拟另一个调度转人工，清除截止时间后旧调用不能再自动办理。
        TransactionTemplate handoff = new TransactionTemplate(transactionManager);
        handoff.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertNotNull(taskMapper.selectById(task.getId()).getDueAt());
            handoff.executeWithoutResult(other -> assertEquals(1, taskMapper.update(
                    new LambdaUpdateWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getId, task.getId()).set(WfTaskEntity::getDueAt, null))));
            instanceMapper.lockInstanceExclusive(instance.getId());
            assertNull(taskMapper.selectById(task.getId()).getDueAt(), "实例锁后必须重新读取已提交的待办状态");
        });
        assertThrows(BusinessException.class,
                () -> approvalActions.autoApproveOverdueTask(approver, task.getId(), "过期扫描结果"));
        assertEquals(WorkflowTaskStatus.PENDING.name(), taskMapper.selectById(task.getId()).getStatus());
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), instanceMapper.selectById(instance.getId()).getStatus());

        // 恢复已到期配置后，合法自动通过仍能持续推进到结束节点。
        assertEquals(1, taskMapper.update(new LambdaUpdateWrapper<WfTaskEntity>()
                .eq(WfTaskEntity::getId, task.getId()).set(WfTaskEntity::getDueAt, OffsetDateTime.now().minusHours(1))));
        approvalActions.autoApproveOverdueTask(approver, task.getId(), "审批超时");
        assertEquals(WorkflowTaskStatus.APPROVED.name(), taskMapper.selectById(task.getId()).getStatus());
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instanceMapper.selectById(instance.getId()).getStatus());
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

        ControlledActionExecutionGuard.PreExecutionVerifier allowTestVerifier =
                new ControlledActionExecutionGuard.PreExecutionVerifier() {
                    @Override
                    public boolean hasRequiredPermission(String tenantId, String userId, String actionCode, UUID orgId) {
                        return true;
                    }

                    @Override
                    public String fetchCurrentBizObjectVersion(String tenantId, String actionCode, String bizObjectId) {
                        return "v3";
                    }
                };
        ControlledActionExecutionGuard guard = new ControlledActionExecutionGuard(
                actionMapper, faultyErpClient, objectMapper, allowTestVerifier, SECRET);
        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, guard, queryPort,
                new WorkflowBusinessWritebackHandler(instanceMapper, objectMapper),
                transactionManager, objectMapper);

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
        assertEquals(WorkflowOutboxStatus.DONE.name(), outboxMapper.selectById(outbox.getId()).getStatus());
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instanceMapper.selectById(instId).getStatus());

        // 4. 重复补偿续跑幂等安全
        coordinator.resumeActionIfWritebackDone(actionId);
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instanceMapper.selectById(instId).getStatus());
    }

    /**
     * 建立回调顺序测试使用的流程实例与动作。
     *
     * @param initial 接收通知前的动作状态
     * @return 受控动作标识
     * @throws Exception 测试数据初始化失败
     */
    private UUID insertCallbackAction(ControlledActionStatus initial) throws Exception {
        UUID definition = insertPublishedSimpleFlow("""
                {"nodes":[{"id":"start","type":"START"},{"id":"act1","type":"HTTP"}],
                 "edges":[{"source":"start","target":"act1"}]}
                """);
        UUID instance = insertWaitingActionInstance(definition, "act1", false);
        UUID execution = insertNodeExecution(instance, "act1", "WAITING_ACTION");
        UUID action = insertApprovedAction(instance, execution, Map.of("orderId", "SO-CALLBACK"));
        jdbcTemplate.update("UPDATE workflow_center.wf_controlled_action SET status = ? WHERE id = ?", initial.name(), action);
        return action;
    }

    /** 缺少回执的查证和回调都不能回写，合法回执晚到后只生成一次回写事件。 */
    @Test
    void requireRealReceiptBeforeEnqueuingWriteback() throws Exception {
        UUID action = insertCallbackAction(ControlledActionStatus.ACCEPTED);
        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, mock(ControlledActionExecutionGuard.class),
                snapshot -> ExternalResultQueryPort.QueryResult.confirmedEffective(null, "无回执"), objectMapper);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertEquals(ControlledActionStatus.ACCEPTED, coordinator.recoverByExternalVerification(action, "worker"));
        assertEquals(ControlledActionStatus.ACCEPTED, tx.execute(status -> coordinator.handleExternalCallback(
                action, ExternalResultQueryPort.QueryResult.confirmedEffective("  ", "空回执"))));
        // 重复未知回调不代表主动查证，不能消耗查证次数。
        for (int i = 0; i < WorkflowControlledActionCoordinator.MAX_VERIFY_UNKNOWN_ATTEMPTS; i++) {
            assertEquals(ControlledActionStatus.ACCEPTED, tx.execute(status -> coordinator.handleExternalCallback(
                    action, ExternalResultQueryPort.QueryResult.unknown("重复通知"))));
        }
        assertEquals(1, actionMapper.selectById(action).getAttemptCount());
        assertEquals(ControlledActionStatus.ACCEPTED, coordinator.recoverByExternalVerification(action, "worker"));
        assertEquals(0L, outboxMapper.selectCount(null));
        assertEquals(ControlledActionStatus.RESULT_UNKNOWN, coordinator.recoverByExternalVerification(action, "worker"));
        ExternalResultQueryPort.QueryResult confirmed = ExternalResultQueryPort.QueryResult.confirmedEffective(
                "ERP-REAL", "外部确认");
        assertEquals(ControlledActionStatus.CONFIRMED, tx.execute(status -> coordinator.handleExternalCallback(action, confirmed)));
        assertEquals(ControlledActionStatus.CONFIRMED, tx.execute(status -> coordinator.handleExternalCallback(action, confirmed)));
        assertEquals("ERP-REAL", actionMapper.selectById(action).getExternalReceiptId());
        assertEquals(1L, outboxMapper.selectCount(null));
    }

    /**
     * 验证尚未发起外部执行的动作不接受提前回调，也不允许查证推进状态。
     *
     * @param initial 未执行的动作状态
     * @throws Exception 测试数据初始化失败
     */
    @ParameterizedTest
    @EnumSource(value = ControlledActionStatus.class, names = {"PENDING_APPROVAL", "APPROVED"})
    void earlyExternalResultsCannotBypassExecution(ControlledActionStatus initial) throws Exception {
        UUID action = insertCallbackAction(initial);
        AtomicInteger queries = new AtomicInteger();
        ExternalResultQueryPort.QueryResult early = ExternalResultQueryPort.QueryResult.confirmedEffective(
                "ERP-EARLY", "提前到达的结果");
        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, mock(ControlledActionExecutionGuard.class), snapshot -> {
                    queries.incrementAndGet();
                    return early;
                }, objectMapper);

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertEquals(initial, tx.execute(status -> coordinator.handleExternalCallback(action, early)));
        assertEquals(initial, coordinator.recoverByExternalVerification(action, "worker"));
        assertEquals(0, queries.get());
        assertEquals(initial.name(), actionMapper.selectById(action).getStatus());
        assertEquals(0L, outboxMapper.selectCount(null));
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

        // 人工对账期间，乱序到达的旧受理通知不能重新开启自动查证。
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertEquals(ControlledActionStatus.RESULT_UNKNOWN, tx.execute(status -> coordinator.handleExternalCallback(
                actionId, ExternalResultQueryPort.QueryResult.acceptedPending("晚到的受理通知"))));
        assertEquals(ControlledActionStatus.RESULT_UNKNOWN.name(), actionMapper.selectById(actionId).getStatus());

        // 2. 指定对账人（reconcile-admin）人工对账裁决 CONFIRMED_EFFECTIVE -> 落库 RECONCILED_CONFIRMED
        WfControlledActionEntity reconciled = coordinator.reconcileAction(
                actionId, new ReconcileActionRequest("CONFIRMED_EFFECTIVE", "ERP-MANUAL-999", "财务人工核实已入账"), "reconcile-admin");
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

    @Test
    @DisplayName("G2-4: 多线程真实并发提交同一 request_id 不触发 PostgreSQL 25P02 事务中止且仅创建 1 条实例")
    void startInstance_trueConcurrentRequestId_noPg25P02Abort() throws Exception {
        UUID defId = insertPublishedSimpleFlow("""
                {"nodes":[{"id":"start","type":"START","label":"开始"},{"id":"end","type":"END","label":"结束"}],
                 "edges":[{"source":"start","target":"end"}]}
                """);
        UUID orgA = UUID.randomUUID();
        UserContext alice = new UserContext("u-alice", "alice", TENANT, Set.of("USER"), Set.of("*"),
                false, orgA.toString(), "研发部", DataScopeType.SELF, Set.of());
        StartInstanceRequest req = new StartInstanceRequest(
                defId, "并发幂等订单变更", "SO-CONC-001", Map.of("amount", 888), "req-concurrent-001");

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<UUID>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                UserContextHolder.set(alice);
                try {
                    ready.countDown();
                    startGate.await();
                    return runtimeService.startInstance(alice, req).getId();
                } finally {
                    UserContextHolder.clear();
                }
            }));
        }
        ready.await();
        startGate.countDown();

        UUID firstId = null;
        for (Future<UUID> f : futures) {
            UUID id = f.get();
            assertNotNull(id);
            if (firstId == null) {
                firstId = id;
            } else {
                assertEquals(firstId, id);
            }
        }
        pool.shutdownNow();
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM workflow_center.wf_instance WHERE tenant_id = ? AND request_id = ?",
                Integer.class, TENANT, "req-concurrent-001");
        assertEquals(1, count);
    }

    /** 审批后执行时的授权场景。 */
    private enum ExecutionCase {
        AUTHORIZED, AGENT_REVOKED, WRONG_ENDPOINT
    }

    /**
     * 从发起、转办和审批进入执行复核，验证拒绝时零外部写入，授权时正常回写并完结。
     * @param scenario 执行前授权场景
     */
    @ParameterizedTest
    @EnumSource(ExecutionCase.class)
    @DisplayName("G1/G2 端到端闭环：审批后复核节点绑定和实时 Agent 授权")
    void endToEnd_startApproveAndRecheckAuthorization(ExecutionCase scenario) throws Exception {
        WorkflowListenerDispatcher listenerDispatcher = mock(WorkflowListenerDispatcher.class);
        when(listenerDispatcher.dispatch(any())).thenReturn(Map.of());
        WorkflowParticipantResolver participantResolver = mock(WorkflowParticipantResolver.class);
        when(participantResolver.resolve(any(), any(), any()))
                .thenReturn(List.of(new WorkflowParticipantResolver.ResolvedParticipant("u-approver", "审批人")));
        when(participantResolver.resolveUserDisplayNames(any(), any()))
                .thenReturn(Map.of("u-approver", "审批人", "u-delegate", "受托审批人"));
        NoticeSender noticeSender = mock(NoticeSender.class);

        ApprovalNodeExecutor approvalExecutor = new ApprovalNodeExecutor(
                taskMapper, noticeSender, participantResolver, listenerDispatcher);
        approvalExecutor.setControlledActionMapper(actionMapper);
        WorkflowEngine fullEngine = new WorkflowEngine(
                List.of(new StartNodeExecutor(), approvalExecutor, new EndNodeExecutor()),
                instanceMapper, nodeExecutionMapper, listenerDispatcher, objectMapper);
        WorkflowFormService formService = new WorkflowFormService(objectMapper);

        WorkflowTaskActionSupport taskActionSupport = new WorkflowTaskActionSupport(
                versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                fullEngine, formService, participantResolver, listenerDispatcher, noticeSender, objectMapper);
        taskActionSupport.setControlledActionMapper(actionMapper);
        String graphJson = """
                {"nodes":[
                  {"id":"start","type":"START","label":"开始"},
                  {"id":"appr1","type":"APPROVAL","label":"受控订单审批","config":{
                    "approvalMode":"ANY",
                    "approverType":"USERS",
                    "approverIds":["u-approver"],
                    "controlledActionCode":"erp.order.modify",
                    "controlledEndpointCode":"erp.order.modify",
                    "controlledActionVersion":"v1"
                  }},
                  {"id":"end","type":"END","label":"结束","config":{
                    "controlledActionCode":"erp.order.modify","controlledEndpointCode":"other.endpoint"
                  }}
                ],"edges":[
                  {"source":"start","target":"appr1"},
                  {"source":"appr1","target":"end"}
                ]}
                """;
        UUID defId = insertPublishedSimpleFlow(graphJson);

        UUID activeBundleId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        UUID activeAgentVerId = UUID.randomUUID();
        UUID activeModelSnapId = UUID.randomUUID();
        AtomicReference<WorkflowTraceStartRequest> capturedTraceStart = new AtomicReference<>();
        AtomicReference<WorkflowTraceReceiptPatchRequest> capturedTracePatch = new AtomicReference<>();
        WorkflowReleaseBundleClient bundleClient = mock(WorkflowReleaseBundleClient.class);
        when(bundleClient.getActiveBundle(any(), any())).thenReturn(R.ok(new WorkflowActiveBundleSnapshot(
                activeBundleId, "pilot_order_change", 1, agentId, activeAgentVerId,
                defId, 1, UUID.randomUUID(), activeModelSnapId, "fp-active-v1")));
        when(bundleClient.registerTraceStart(any())).thenAnswer(inv -> {
            capturedTraceStart.set(inv.getArgument(0));
            return R.ok();
        });
        when(bundleClient.patchTraceReceipt(any())).thenAnswer(inv -> {
            capturedTracePatch.set(inv.getArgument(0));
            return R.ok();
        });

        WorkflowRuntimeServiceImpl fullRuntime = new WorkflowRuntimeServiceImpl(
                definitionMapper, versionMapper, instanceMapper, nodeExecutionMapper, taskMapper,
                fullEngine, formService, objectMapper,
                mock(WorkflowDetailViewSupport.class), taskActionSupport, mock(WorkflowCcSupport.class),
                actionMapper, bundleClient);
        UUID orgId = UUID.randomUUID();
        UserContext starter = new UserContext("u-starter", "starter", TENANT, Set.of("USER"), Set.of("*"),
                false, orgId.toString(), "业务部", DataScopeType.ALL, Set.of());
        UserContext approver = new UserContext("u-approver", "approver", TENANT, Set.of("USER"), Set.of("*"),
                false, orgId.toString(), "业务部", DataScopeType.ALL, Set.of());
        UserContext delegateApprover = new UserContext("u-delegate", "delegate", TENANT, Set.of("USER"), Set.of("*"),
                false, orgId.toString(), "业务部", DataScopeType.ALL, Set.of());

        // 1. 正常发起流程（即使请求体传了伪造 bundleId，服务端也必须强制锁定试点生效包并登记 Trace 启动）
        UserContextHolder.set(starter);
        WfInstanceEntity started = fullRuntime.startInstance(starter, new StartInstanceRequest(
                defId, "订单金额变更", "SO-E2E-001", Map.of("orderId", "SO-E2E-001", "amount", 5200),
                "req-e2e-001", Map.of("bundleId", UUID.randomUUID().toString())));
        assertEquals(WorkflowInstanceStatus.WAITING_HUMAN.name(), started.getStatus());
        assertTrue(started.getFrozenDependencies().contains(activeBundleId.toString()));
        assertTrue(started.getFrozenDependencies().contains(activeModelSnapId.toString()));
        assertNotNull(capturedTraceStart.get());
        assertEquals(activeBundleId, capturedTraceStart.get().bundleId());

        List<WfTaskEntity> tasks = taskMapper.selectList(null);
        assertEquals(1, tasks.size());
        WfTaskEntity originTask = tasks.getFirst();
        assertNotNull(originTask.getActionId());

        // 2. P0·G1 转办场景：原始审批人转办给 u-delegate，复制任务必须保留 actionId，新审批人通过后进入 WAITING_ACTION！
        UserContextHolder.set(approver);
        taskActionSupport.transferTask(approver, originTask.getId(),
                new TransferTaskRequest("u-delegate", "delegate", "请代理审批"));
        List<WfTaskEntity> pendingAfterTransfer = taskMapper.selectList(null).stream()
                .filter(t -> "PENDING".equals(t.getStatus())).toList();
        assertEquals(1, pendingAfterTransfer.size());
        WfTaskEntity transferredTask = pendingAfterTransfer.getFirst();
        assertEquals(originTask.getActionId(), transferredTask.getActionId());

        UserContextHolder.set(delegateApprover);
        WfInstanceEntity afterApprove = taskActionSupport.handleTask(
                delegateApprover, transferredTask.getId(), new HandleTaskRequest(TaskHandleAction.APPROVE, "同意变更", null));
        assertEquals(WorkflowInstanceStatus.WAITING_ACTION.name(), afterApprove.getStatus());
        assertEquals(ControlledActionStatus.APPROVED.name(), actionMapper.selectById(transferredTask.getActionId()).getStatus());
        assertEquals("WAITING_ACTION", nodeExecutionMapper.selectById(transferredTask.getNodeExecutionId()).getStatus());

        // 3. 验证三阶段拆离事务 + 业务终态校验：
        // 模拟动作端点与审批快照不一致，只有结束节点声明了该端点。
        if (scenario == ExecutionCase.WRONG_ENDPOINT) {
            assertEquals(1, actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                    .eq(WfControlledActionEntity::getId, transferredTask.getActionId())
                    .set(WfControlledActionEntity::getEndpointCode, "other.endpoint")));
        }
        AtomicReference<String> dbStatusDuringHttp = new AtomicReference<>();
        IntegrationClient erpClient = mock(IntegrationClient.class);
        when(erpClient.invoke(any(IntegrationInvokeRequest.class))).thenAnswer(inv -> {
            String committedStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM workflow_center.wf_controlled_action WHERE id = ?",
                    String.class, transferredTask.getActionId());
            dbStatusDuringHttp.set(committedStatus);
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 15L,
                    "{\"receiptId\":\"ERP-E2E-RCPT-001\",\"status\":\"CONFIRMED_EFFECTIVE\"}",
                    Map.of("receiptId", "ERP-E2E-RCPT-001", "status", "CONFIRMED_EFFECTIVE"), ""));
        });

        SystemAuthClient authClient = mock(SystemAuthClient.class);
        when(authClient.loadUserByUsername(starter.userId())).thenReturn(R.ok(new SystemUserAuthDTO(
                UUID.randomUUID(), TENANT, starter.userId(), "发起人", "", "", "ACTIVE", false,
                orgId, "biz", "业务部", null, List.of(), List.of("USER"), List.of("wf:action:execute"))));
        String endpoint = scenario == ExecutionCase.WRONG_ENDPOINT ? "other.endpoint" : "erp.order.modify";
        when(bundleClient.isAgentActionAuthorized(TENANT, agentId, null, "erp.order.modify", endpoint))
                .thenReturn(R.ok(scenario != ExecutionCase.AGENT_REVOKED));
        SystemAuthPreExecutionVerifier verifier = new SystemAuthPreExecutionVerifier(
                authClient, instanceMapper, versionMapper, nodeExecutionMapper, bundleClient, objectMapper);
        ControlledActionExecutionGuard guard = new ControlledActionExecutionGuard(
                actionMapper, erpClient, objectMapper, verifier, SECRET);
        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                fullEngine, guard, ExternalResultQueryPort.DEFAULT_UNKNOWN,
                new WorkflowBusinessWritebackHandler(instanceMapper, bizDocumentStatusMapper, objectMapper),
                transactionManager, bundleClient, objectMapper);

        assertTrue(coordinator.claimAndExecuteApproved(transferredTask.getActionId(), "worker-e2e"));
        verify(authClient).loadUserByUsername(starter.userId());
        if (scenario == ExecutionCase.WRONG_ENDPOINT) {
            verify(bundleClient, never()).isAgentActionAuthorized(any(), any(), any(), any(), any());
        } else {
            verify(bundleClient).isAgentActionAuthorized(TENANT, agentId, null, "erp.order.modify", endpoint);
        }
        if (scenario != ExecutionCase.AUTHORIZED) {
            verifyNoInteractions(erpClient);
            assertEquals(ControlledActionStatus.PRECHECK_FAILED.name(),
                    actionMapper.selectById(transferredTask.getActionId()).getStatus());
            assertEquals(WorkflowInstanceStatus.FAILED.name(), instanceMapper.selectById(started.getId()).getStatus());
            return;
        }
        verify(erpClient).invoke(any(IntegrationInvokeRequest.class));
        assertEquals(ControlledActionStatus.EXECUTING.name(), dbStatusDuringHttp.get());
        assertEquals(ControlledActionStatus.CONFIRMED.name(), actionMapper.selectById(transferredTask.getActionId()).getStatus());
        assertNotNull(capturedTracePatch.get());
        assertEquals("ERP-E2E-RCPT-001", capturedTracePatch.get().externalReceiptId());

        // 4. Outbox 执行本地业务回写（含试点业务单据状态表 wf_biz_document_status）并续跑流程至最终 COMPLETED
        WfOutboxEventEntity outbox = outboxMapper.selectList(null).getFirst();
        assertTrue(coordinator.processOutboxEvent(outbox.getId()));
        WfInstanceEntity finalInst = instanceMapper.selectById(started.getId());
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), finalInst.getStatus());
        assertTrue(finalInst.getVariables().contains("ERP-E2E-RCPT-001"));
        assertTrue(finalInst.getVariables().contains("businessWriteback"));

        String docStatus = jdbcTemplate.queryForObject(
                "SELECT business_status FROM workflow_center.wf_biz_document_status WHERE tenant_id = ? AND biz_object_id = ?",
                String.class, TENANT, "SO-E2E-001");
        assertEquals("CONFIRMED_EFFECTIVE", docStatus);
    }

    @Test
    @DisplayName("G2-6: 写接口普通 2xx 缺少业务终态转 ACCEPTED + 混合等待终止流程自动取消 APPROVED 动作且保护 EXECUTING 动作")
    void plain2xxWithoutTerminalStatusTransitionsToAccepted_andMixedWaitTerminateCancelsApprovedAction() throws Exception {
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

        // 场景 A：写接口返回普通 200 + receiptId 但无明确业务终态 -> 必须转 ACCEPTED 而非 CONFIRMED
        UUID instA = insertWaitingActionInstance(defId, "act1", false);
        UUID execA = insertNodeExecution(instA, "act1", "WAITING_ACTION");
        Map<String, Object> paramsA = Map.of("orderId", "SO-2XX-01", "amount", 100);
        UUID actionA = insertApprovedAction(instA, execA, paramsA);

        IntegrationClient plain2xxClient = mock(IntegrationClient.class);
        when(plain2xxClient.invoke(any(IntegrationInvokeRequest.class))).thenReturn(R.ok(
                new IntegrationInvokeResponse(UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 10L,
                        "{\"receiptId\":\"RCPT-NO-STATUS\"}", Map.of("receiptId", "RCPT-NO-STATUS"), "")));
        ControlledActionExecutionGuard.PreExecutionVerifier allowAll = new ControlledActionExecutionGuard.PreExecutionVerifier() {
            @Override
            public boolean hasRequiredPermission(String tenantId, String userId, String actionCode, UUID orgId) {
                return true;
            }

            @Override
            public String fetchCurrentBizObjectVersion(String tenantId, String actionCode, String bizObjectId) {
                return null;
            }
        };
        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, new ControlledActionExecutionGuard(actionMapper, plain2xxClient, objectMapper, allowAll, SECRET),
                ExternalResultQueryPort.DEFAULT_UNKNOWN,
                new WorkflowBusinessWritebackHandler(instanceMapper, bizDocumentStatusMapper, objectMapper),
                transactionManager, objectMapper);
        assertTrue(coordinator.claimAndExecuteApproved(actionA, "worker-2xx"));
        assertEquals(ControlledActionStatus.ACCEPTED.name(), actionMapper.selectById(actionA).getStatus());

        // 场景 B：混合等待（WAITING_HUMAN + 已 APPROVED 受控动作）终止流程 -> 动作同步 CANCELLED，阻止恢复任务认领
        UUID instB = insertWaitingActionInstance(defId, "act1", true);
        UUID execB = insertNodeExecution(instB, "act1", "WAITING_ACTION");
        UUID actionB = insertApprovedAction(instB, execB, Map.of("orderId", "SO-TERM-01"));
        UserContext starter = new UserContext("starter-1", "starter", TENANT, Set.of("USER"), Set.of("*"),
                false, null, null, DataScopeType.ALL, Set.of());
        UserContextHolder.set(starter);
        runtimeService.terminateInstance(starter, instB, "业务撤销");
        assertEquals(WorkflowInstanceStatus.CANCELLED.name(), instanceMapper.selectById(instB).getStatus());
        assertEquals(ControlledActionStatus.CANCELLED.name(), actionMapper.selectById(actionB).getStatus());

        // 场景 C：若已进入 EXECUTING，终止流程必须 409 拒绝
        UUID instC = insertWaitingActionInstance(defId, "act1", true);
        UUID execC = insertNodeExecution(instC, "act1", "WAITING_ACTION");
        UUID actionC = insertApprovedAction(instC, execC, Map.of("orderId", "SO-TERM-02"));
        jdbcTemplate.update("UPDATE workflow_center.wf_controlled_action SET status = 'EXECUTING' WHERE id = ?", actionC);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> runtimeService.terminateInstance(starter, instC, "强行终止")).getCode());
    }

    @Test
    @DisplayName("G2-7: 试点门禁 fail-closed + 终止与认领双线程并发互斥 + 人工对账状态与对账人校验 + Trace Outbox 持久化补偿")
    void releaseGateFailClosed_concurrentTerminateVsClaim_reconcileGuardAndTraceOutboxRetry() throws Exception {
        // 1. P0-1：受控试点流程（pilot_ 前缀）在发布门禁查询异常或无 ACTIVE 包时，必须 fail-closed 拒绝发起，绝不降级（走真实 Spring 代理 Bean）
        UUID pilotDefId = insertPublishedFlowWithCode("pilot_order_gated_01", """
                {"nodes":[{"id":"start","type":"START","label":"开始"},{"id":"end","type":"END","label":"结束"}],
                 "edges":[{"source":"start","target":"end"}]}
                """);
        reset(releaseBundleClient);
        when(releaseBundleClient.getActiveBundle(any(), any())).thenThrow(new RuntimeException("admin service timeout"));
        UserContext starter = new UserContext("starter-1", "starter", TENANT, Set.of("USER"), Set.of("*"),
                false, null, null, DataScopeType.ALL, Set.of());
        UserContextHolder.set(starter);
        assertEquals(503, assertThrows(BusinessException.class, () ->
                runtimeService.startInstance(starter, new StartInstanceRequest(
                        pilotDefId, "试点单", "SO-PILOT-1", Map.of(), null,
                        Map.of("bundleId", UUID.randomUUID().toString())))).getCode());

        // 1b. P0-1：发布包绑定了另一条流程（workflowDefinitionId 不匹配）或缺少 workflowVersion 时，均 409 拒绝
        reset(releaseBundleClient);
        when(releaseBundleClient.getActiveBundle(any(), any())).thenReturn(R.ok(new WorkflowActiveBundleSnapshot(
                UUID.randomUUID(), "pilot_order_gated_01", 1, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), 1, UUID.randomUUID(), UUID.randomUUID(), "fp-other-flow")));
        assertEquals(409, assertThrows(BusinessException.class, () ->
                runtimeService.startInstance(starter, new StartInstanceRequest(
                        pilotDefId, "试点单", "SO-PILOT-WRONG", Map.of()))).getCode());

        // 1c. P1：历史已激活的残缺包缺少冻结 agentAppVersionId 时，新实例启动也必须 409 拒绝，严禁退化读取最新可变 Agent 版本
        reset(releaseBundleClient);
        when(releaseBundleClient.getActiveBundle(any(), any())).thenReturn(R.ok(new WorkflowActiveBundleSnapshot(
                UUID.randomUUID(), "pilot_order_gated_01", 1, UUID.randomUUID(), null,
                pilotDefId, 1, UUID.randomUUID(), UUID.randomUUID(), "fp-missing-agent-ver")));
        assertEquals(409, assertThrows(BusinessException.class, () ->
                runtimeService.startInstance(starter, new StartInstanceRequest(
                        pilotDefId, "试点单", "SO-PILOT-MISSING-VER", Map.of()))).getCode());

        // 1d. P1：真实 HTTP 409（控制面拒绝残缺生效包）必须作为 409 业务冲突透传，不能被吞成 503，
        // 且普通非受控编码流程同样必须 409 阻断（绝不降级回退默认版本继续启动）；对比真实 HTTP 503 则按既有故障分支处理
        UUID regularNonGatedDefId = insertPublishedFlowWithCode("regular_order_non_gated_01", """
                {"nodes":[{"id":"start","type":"START","label":"开始"},{"id":"end","type":"END","label":"结束"}],
                 "edges":[{"source":"start","target":"end"}]}
                """);
        AtomicInteger mockAdminHttpStatus = new AtomicInteger(409);
        HttpServer mockAdminServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockAdminServer.createContext("/api/v1/admin/internal/release-bundles/active", exchange -> {
            int status = mockAdminHttpStatus.get();
            String body = status == 409
                    ? "{\"code\":409,\"messageCode\":\"admin.bundle.incomplete\",\"message\":\"历史生效发布包缺少冻结版本，禁止启动\"}"
                    : "{\"code\":503,\"messageCode\":\"common.service.unavailable\",\"message\":\"控制面服务暂不可用\"}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        mockAdminServer.start();
        try {
            int mockPort = mockAdminServer.getAddress().getPort();
            RestClient realRestClient = RestClient.builder()
                    .requestInterceptor((request, body, execution) -> {
                        URI rewritten = UriComponentsBuilder.fromUri(request.getURI())
                                .scheme("http")
                                .host("127.0.0.1")
                                .port(mockPort)
                                .build(true)
                                .toUri();
                        return execution.execute(new HttpRequestWrapper(request) {
                            @Override
                            public URI getURI() {
                                return rewritten;
                            }
                        }, body);
                    })
                    .build();
            WorkflowReleaseBundleClient realHttpBundleClient = HttpServiceProxyFactory
                    .builderFor(RestClientAdapter.create(realRestClient))
                    .build()
                    .createClient(WorkflowReleaseBundleClient.class);

            reset(releaseBundleClient);
            when(releaseBundleClient.getActiveBundle(any(), any()))
                    .thenAnswer(inv -> realHttpBundleClient.getActiveBundle(inv.getArgument(0), inv.getArgument(1)));

            // 真实 HTTP 409：受控试点流程必须返回 409（而非 503）
            BusinessException gatedConflict = assertThrows(BusinessException.class, () ->
                    runtimeService.startInstance(starter, new StartInstanceRequest(
                            pilotDefId, "试点单-真实409", "SO-PILOT-HTTP-409", Map.of())));
            assertEquals(409, gatedConflict.getCode(), "受控流程收到真实 HTTP 409 必须透传 409 而非误报 503");
            assertTrue(gatedConflict.getMessage().contains("历史生效发布包缺少冻结版本"));

            // 真实 HTTP 409：普通非受控编码流程同样必须 409 阻断，绝不降级回默认版本
            BusinessException regularConflict = assertThrows(BusinessException.class, () ->
                    runtimeService.startInstance(starter, new StartInstanceRequest(
                            regularNonGatedDefId, "普通单-真实409", "SO-REG-HTTP-409", Map.of())));
            assertEquals(409, regularConflict.getCode(), "普通编码流程收到真实 HTTP 409 必须阻断，禁止回退默认版本");
            assertTrue(regularConflict.getMessage().contains("历史生效发布包缺少冻结版本"));

            // 真实 HTTP 503：受控试点流程仍按 fail-closed 抛 503，普通非受控流程可降级启动
            mockAdminHttpStatus.set(503);
            assertEquals(503, assertThrows(BusinessException.class, () ->
                    runtimeService.startInstance(starter, new StartInstanceRequest(
                            pilotDefId, "试点单-真实503", "SO-PILOT-HTTP-503", Map.of()))).getCode());
            WfInstanceEntity regularFallbackInst = runtimeService.startInstance(starter, new StartInstanceRequest(
                    regularNonGatedDefId, "普通单-真实503降级", "SO-REG-HTTP-503", Map.of()));
            assertEquals(WorkflowInstanceStatus.COMPLETED.name(), regularFallbackInst.getStatus());
        } finally {
            mockAdminServer.stop(0);
        }

        // 2. P1：Trace 启动登记失败时自动落库 TRACE_START_SYNC Outbox，远程恢复后通过 processOutboxEvent 补偿成功
        reset(releaseBundleClient);
        UUID activeBundleId = UUID.randomUUID();
        when(releaseBundleClient.getActiveBundle(any(), any())).thenReturn(R.ok(new WorkflowActiveBundleSnapshot(
                activeBundleId, "pilot_order_gated_01", 1, UUID.randomUUID(), UUID.randomUUID(),
                pilotDefId, 1, UUID.randomUUID(), UUID.randomUUID(), "fp-gated")));
        AtomicInteger traceStartCalls = new AtomicInteger(0);
        when(releaseBundleClient.registerTraceStart(any())).thenAnswer(inv -> {
            if (traceStartCalls.incrementAndGet() == 1) {
                throw new RuntimeException("transient trace network error");
            }
            return R.ok();
        });
        runtimeService.startInstance(starter, new StartInstanceRequest(pilotDefId, "试点单", "SO-PILOT-2", Map.of()));
        List<WfOutboxEventEntity> traceOutboxes = outboxMapper.selectList(null).stream()
                .filter(e -> WorkflowOutboxEventType.TRACE_START_SYNC.name().equals(e.getEventType())).toList();
        assertEquals(1, traceOutboxes.size());
        WorkflowReleaseBundleClient flakyTraceClient = releaseBundleClient;

        ControlledActionExecutionGuard.PreExecutionVerifier allowAll = new ControlledActionExecutionGuard.PreExecutionVerifier() {
            @Override
            public boolean hasRequiredPermission(String tenantId, String userId, String actionCode, UUID orgId) {
                return true;
            }

            @Override
            public String fetchCurrentBizObjectVersion(String tenantId, String actionCode, String bizObjectId) {
                return null;
            }
        };
        IntegrationClient erpClient = mock(IntegrationClient.class);
        when(erpClient.invoke(any(IntegrationInvokeRequest.class))).thenReturn(R.ok(
                new IntegrationInvokeResponse(UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 10L,
                        "{\"status\":\"CONFIRMED_EFFECTIVE\",\"receiptId\":\"ERP-CONC-1\"}",
                        Map.of("status", "CONFIRMED_EFFECTIVE", "receiptId", "ERP-CONC-1"), "")));
        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, new ControlledActionExecutionGuard(actionMapper, erpClient, objectMapper, allowAll, SECRET),
                ExternalResultQueryPort.DEFAULT_UNKNOWN,
                new WorkflowBusinessWritebackHandler(instanceMapper, bizDocumentStatusMapper, objectMapper),
                transactionManager, flakyTraceClient, objectMapper);
        assertTrue(coordinator.processOutboxEvent(traceOutboxes.getFirst().getId()));
        assertEquals(WorkflowOutboxStatus.DONE.name(),
                outboxMapper.selectById(traceOutboxes.getFirst().getId()).getStatus());

        // 3. P1：人工对账边界校验 —— 禁止对 PENDING_APPROVAL/APPROVED 对账(409)，且非指定对账人被拒绝(403)
        UUID normalDefId = insertPublishedSimpleFlow("""
                {"nodes":[{"id":"start","type":"START","label":"开始"},{"id":"act1","type":"HTTP","label":"写入"},{"id":"end","type":"END","label":"结束"}],
                 "edges":[{"source":"start","target":"act1"},{"source":"act1","target":"end"}]}
                """);
        UUID instRec = insertWaitingActionInstance(normalDefId, "act1", false);
        UUID execRec = insertNodeExecution(instRec, "act1", "WAITING_ACTION");
        UUID actRec = insertApprovedAction(instRec, execRec, Map.of("orderId", "SO-REC-1"));
        assertEquals(409, assertThrows(BusinessException.class, () ->
                coordinator.reconcileAction(actRec,
                        new ReconcileActionRequest("CONFIRMED_EFFECTIVE", "RCPT-1", "跳过审批"), "admin")).getCode());

        jdbcTemplate.update("UPDATE workflow_center.wf_controlled_action SET status = 'RESULT_UNKNOWN', reconcile_assignee = 'finance-auditor' WHERE id = ?", actRec);
        assertEquals(403, assertThrows(BusinessException.class, () ->
                coordinator.reconcileAction(actRec,
                        new ReconcileActionRequest("CONFIRMED_REJECTED", "", "越权对账"), "random-user")).getCode());

        // 4. P0-3：终止流程 vs 后台认领 真实双线程并发互斥（绝不允许出现「实例 CANCELLED 且动作 EXECUTING/CONFIRMED」）
        UUID instConc = insertWaitingActionInstance(normalDefId, "act1", true);
        UUID execConc = insertNodeExecution(instConc, "act1", "WAITING_ACTION");
        UUID actConc = insertApprovedAction(instConc, execConc, Map.of("orderId", "SO-CONC-1"));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Boolean> terminateOutcome = pool.submit(() -> {
            UserContextHolder.set(starter);
            ready.countDown();
            go.await();
            try {
                runtimeService.terminateInstance(starter, instConc, "并发撤销");
                return true;
            } catch (BusinessException ex) {
                return false;
            } finally {
                UserContextHolder.clear();
            }
        });
        Future<Boolean> claimOutcome = pool.submit(() -> {
            ready.countDown();
            go.await();
            return coordinator.claimAndExecuteApproved(actConc, "worker-concurrent");
        });
        ready.await();
        go.countDown();
        boolean terminated = terminateOutcome.get();
        boolean claimed = claimOutcome.get();
        pool.shutdown();

        // 严格互斥：二者绝不能同时成功！
        assertTrue(terminated ^ claimed, "终止与认领必须严格互斥，terminated=" + terminated + ", claimed=" + claimed);
        WfInstanceEntity finalConcInst = instanceMapper.selectById(instConc);
        WfControlledActionEntity finalConcAct = actionMapper.selectById(actConc);
        if (terminated) {
            assertEquals(WorkflowInstanceStatus.CANCELLED.name(), finalConcInst.getStatus());
            assertEquals(ControlledActionStatus.CANCELLED.name(), finalConcAct.getStatus());
        } else {
            assertTrue(!WorkflowInstanceStatus.CANCELLED.name().equals(finalConcInst.getStatus()));
            assertEquals(ControlledActionStatus.CONFIRMED.name(), finalConcAct.getStatus());
        }

        // 5. P0-3：终止流程 vs Outbox 回写续跑 真实双线程并发（固定锁顺序 wf_instance -> wf_controlled_action，零死锁！）
        UUID instWb = insertWaitingActionInstance(normalDefId, "act1", false);
        UUID execWb = insertNodeExecution(instWb, "act1", "WAITING_ACTION");
        UUID actWb = insertApprovedAction(instWb, execWb, Map.of("orderId", "SO-WB-CONC-1"));
        jdbcTemplate.update("UPDATE workflow_center.wf_controlled_action SET status = 'CONFIRMED', external_receipt_id = 'ERP-WB-01' WHERE id = ?", actWb);
        WfOutboxEventEntity wbOutbox = new WfOutboxEventEntity();
        wbOutbox.setId(UUID.randomUUID());
        wbOutbox.setTenantId(TENANT);
        wbOutbox.setActionId(actWb);
        wbOutbox.setInstanceId(instWb);
        wbOutbox.setEventType(WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name());
        wbOutbox.setDedupKey("wb:conc:" + actWb);
        wbOutbox.setPayloadJson("{}");
        wbOutbox.setStatus(WorkflowOutboxStatus.PENDING.name());
        wbOutbox.setRetryCount(0);
        wbOutbox.setNextRetryAt(OffsetDateTime.now());
        wbOutbox.setCreatedAt(OffsetDateTime.now());
        wbOutbox.setUpdatedAt(OffsetDateTime.now());
        outboxMapper.insert(wbOutbox);

        CountDownLatch wbReady = new CountDownLatch(2);
        CountDownLatch wbGo = new CountDownLatch(1);
        ExecutorService wbPool = Executors.newFixedThreadPool(2);
        Future<Integer> wbTerminateCode = wbPool.submit(() -> {
            UserContextHolder.set(starter);
            wbReady.countDown();
            wbGo.await();
            try {
                runtimeService.terminateInstance(starter, instWb, "并发终止已确认回写");
                return 200;
            } catch (BusinessException ex) {
                return ex.getCode();
            } finally {
                UserContextHolder.clear();
            }
        });
        Future<Boolean> wbProcessOk = wbPool.submit(() -> {
            wbReady.countDown();
            wbGo.await();
            return coordinator.processOutboxEvent(wbOutbox.getId());
        });
        wbReady.await();
        wbGo.countDown();
        int termCode = wbTerminateCode.get();
        boolean processed = wbProcessOk.get();
        wbPool.shutdown();

        // 绝无死锁，回写成功推进至 COMPLETED，终止被 409 或 400（已完结）拒绝
        assertTrue(processed);
        assertTrue(termCode == 409 || termCode == 400, "终止应被 409/400 拒绝，实际=" + termCode);
        assertEquals(WorkflowInstanceStatus.COMPLETED.name(), instanceMapper.selectById(instWb).getStatus());

        // 6. P0-2：失败分支并发锁顺序验证 —— 终止流程 vs (Outbox 重试耗尽 / 外部核对确认拒绝 / 人工裁决拒绝) 零死锁！
        // 6a) 终止 vs recordOutboxFailure（第 5 次重试耗尽触发失败续跑）
        UUID instFail1 = insertWaitingActionInstance(normalDefId, "act1", false);
        UUID execFail1 = insertNodeExecution(instFail1, "act1", "WAITING_ACTION");
        UUID actFail1 = insertApprovedAction(instFail1, execFail1, Map.of("orderId", "SO-FAIL-CONC-1"));
        jdbcTemplate.update("UPDATE workflow_center.wf_controlled_action SET status = 'CONFIRMED', external_receipt_id = 'ERP-F1' WHERE id = ?", actFail1);
        WfOutboxEventEntity failOutbox = new WfOutboxEventEntity();
        failOutbox.setId(UUID.randomUUID());
        failOutbox.setTenantId(TENANT);
        failOutbox.setActionId(actFail1);
        failOutbox.setInstanceId(instFail1);
        failOutbox.setEventType(WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name());
        failOutbox.setDedupKey("wb:failconc:" + actFail1);
        failOutbox.setPayloadJson("{}");
        failOutbox.setStatus(WorkflowOutboxStatus.PENDING.name());
        failOutbox.setRetryCount(WorkflowControlledActionCoordinator.MAX_OUTBOX_RETRIES - 1);
        failOutbox.setNextRetryAt(OffsetDateTime.now());
        failOutbox.setCreatedAt(OffsetDateTime.now());
        failOutbox.setUpdatedAt(OffsetDateTime.now());
        outboxMapper.insert(failOutbox);

        CountDownLatch f1Ready = new CountDownLatch(2);
        CountDownLatch f1Go = new CountDownLatch(1);
        ExecutorService f1Pool = Executors.newFixedThreadPool(2);
        Future<Integer> f1Term = f1Pool.submit(() -> {
            UserContextHolder.set(starter);
            f1Ready.countDown();
            f1Go.await();
            try {
                runtimeService.terminateInstance(starter, instFail1, "并发终止-重试耗尽");
                return 200;
            } catch (BusinessException ex) {
                return ex.getCode();
            } finally {
                UserContextHolder.clear();
            }
        });
        Future<Boolean> f1Exhaust = f1Pool.submit(() -> {
            f1Ready.countDown();
            f1Go.await();
            coordinator.recordOutboxFailure(failOutbox.getId(), "模拟回写持久失败");
            return true;
        });
        f1Ready.await();
        f1Go.countDown();
        int f1TermCode = f1Term.get();
        assertTrue(f1Exhaust.get());
        f1Pool.shutdown();
        assertTrue(f1TermCode == 409 || f1TermCode == 400);
        assertEquals(WorkflowInstanceStatus.FAILED.name(), instanceMapper.selectById(instFail1).getStatus());

        // 6b) 终止 vs 人工裁决拒绝（reconcileAction CONFIRMED_REJECTED）零死锁
        UUID instFail2 = insertWaitingActionInstance(normalDefId, "act1", false);
        UUID execFail2 = insertNodeExecution(instFail2, "act1", "WAITING_ACTION");
        UUID actFail2 = insertApprovedAction(instFail2, execFail2, Map.of("orderId", "SO-FAIL-CONC-2"));
        jdbcTemplate.update("UPDATE workflow_center.wf_controlled_action SET status = 'RESULT_UNKNOWN', reconcile_assignee = 'reconcile-admin' WHERE id = ?", actFail2);

        CountDownLatch f2Ready = new CountDownLatch(2);
        CountDownLatch f2Go = new CountDownLatch(1);
        ExecutorService f2Pool = Executors.newFixedThreadPool(2);
        Future<Integer> f2Term = f2Pool.submit(() -> {
            UserContextHolder.set(starter);
            f2Ready.countDown();
            f2Go.await();
            try {
                runtimeService.terminateInstance(starter, instFail2, "并发终止-人工拒绝");
                return 200;
            } catch (BusinessException ex) {
                return ex.getCode();
            } finally {
                UserContextHolder.clear();
            }
        });
        Future<WfControlledActionEntity> f2Reconcile = f2Pool.submit(() -> {
            f2Ready.countDown();
            f2Go.await();
            return coordinator.reconcileAction(actFail2,
                    new ReconcileActionRequest("CONFIRMED_REJECTED", "", "外部未落账"), "reconcile-admin");
        });
        f2Ready.await();
        f2Go.countDown();
        int f2TermCode = f2Term.get();
        WfControlledActionEntity f2Act = f2Reconcile.get();
        f2Pool.shutdown();
        assertTrue(f2TermCode == 409 || f2TermCode == 400);
        assertEquals(ControlledActionStatus.RECONCILED_FAILED.name(), f2Act.getStatus());
        assertEquals(WorkflowInstanceStatus.FAILED.name(), instanceMapper.selectById(instFail2).getStatus());
    }

    private UUID insertPublishedSimpleFlow(String graphJson) {
        return insertPublishedFlowWithCode("normal_order_flow_" + UUID.randomUUID().toString().substring(0, 6), graphJson);
    }

    private UUID insertPublishedFlowWithCode(String flowCode, String graphJson) {
        UUID defId = UUID.randomUUID();
        WfDefinitionEntity def = new WfDefinitionEntity();
        def.setId(defId);
        def.setTenantId(TENANT);
        def.setFlowCode(flowCode);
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
        action.setWritebackStatus(ControlledActionWritebackStatus.PENDING.name());
        action.setAttemptCount(0);
        action.setCreatedAt(OffsetDateTime.now());
        action.setUpdatedAt(OffsetDateTime.now());
        actionMapper.insert(action);
        return actionId;
    }

    private void cleanData() {
        jdbcTemplate.update("DELETE FROM workflow_center.wf_biz_document_status WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_action_writeback_ledger WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_outbox_event WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_controlled_action WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_task WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_node_execution WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_instance WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_definition_version WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_definition WHERE tenant_id = ?", TENANT);
    }
}
