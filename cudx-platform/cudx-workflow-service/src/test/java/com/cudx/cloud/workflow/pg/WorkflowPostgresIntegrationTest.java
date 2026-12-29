package com.cudx.cloud.workflow.pg;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.service.impl.WorkflowDefinitionServiceImpl;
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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 工作流引擎真实 PostgreSQL 18 集成测试：
 * 1. 验证 {@link PgJsonbStringTypeHandler} 在 {@code INSERT} 与 {@code LambdaUpdateWrapper} 定向局部更新下的 JSONB 类型安全；
 * 2. 验证流程定义在双租户、双组织（{@code ORG} / {@code SELF}）下的真实 SQL 数据权限隔离。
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
class WorkflowPostgresIntegrationTest {

    private static final String TENANT_A = "tc_wf_pg_a";
    private static final String TENANT_B = "tc_wf_pg_b";

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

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
    private JdbcTemplate jdbcTemplate;

    private WorkflowDefinitionServiceImpl definitionService;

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
                        .withDatabaseName("cudx_wf_pg_it")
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

                CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_definition_code
                    ON workflow_center.wf_definition (tenant_id, flow_code)
                    WHERE deleted = FALSE;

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

                CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_def_version
                    ON workflow_center.wf_definition_version (definition_id, version);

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
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化工作流中心测试表结构失败", ex);
        }
    }

    @BeforeEach
    void setUp() {
        UserContextHolder.clear();
        cleanTestData();
        definitionService = new WorkflowDefinitionServiceImpl(
                definitionMapper, versionMapper, mock(WorkflowEngine.class));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：wf_instance 与 wf_node_execution 的 JSONB 字段支持 INSERT 与 LambdaUpdateWrapper 显式 TypeHandler 定向局部更新")
    void jsonbInsertAndTargetedUpdate_succeedsWithoutPgTypeMismatch() {
        UUID defId = insertDefinition(TENANT_A, UuidV7Util.nextId(), "wf_jsonb_test", "u-starter", "PUBLISHED");
        UUID instId = UuidV7Util.nextId();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId(TENANT_A);
        inst.setOrgId(UuidV7Util.nextId());
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setFlowCode("wf_jsonb_test");
        inst.setFlowName("JSONB 测试流程");
        inst.setTitle("测试标题");
        inst.setStarterId("u-starter");
        inst.setStarterName("测试发起人");
        inst.setStatus("RUNNING");
        inst.setCurrentNodeIds("[\"start_1\"]");
        inst.setFormData("{\"reason\":\"leave\"}");
        inst.setVariables("{\"days\":3}");
        inst.setStartedAt(OffsetDateTime.now());
        inst.setUpdatedAt(OffsetDateTime.now());
        instanceMapper.insert(inst);

        UUID execId = UuidV7Util.nextId();
        WfNodeExecutionEntity exec = new WfNodeExecutionEntity();
        exec.setId(execId);
        exec.setTenantId(TENANT_A);
        exec.setInstanceId(instId);
        exec.setNodeId("start_1");
        exec.setNodeName("开始");
        exec.setNodeType("START");
        exec.setStatus("RUNNING");
        exec.setInputData("{\"init\":true}");
        exec.setStartedAt(OffsetDateTime.now());
        nodeExecutionMapper.insert(exec);

        // 回归验证：LambdaUpdateWrapper 显式指定 PgJsonbStringTypeHandler 定向更新 output_data/variables
        String mapping = "typeHandler=" + PgJsonbStringTypeHandler.class.getName();
        int updatedExec = nodeExecutionMapper.update(new LambdaUpdateWrapper<WfNodeExecutionEntity>()
                .eq(WfNodeExecutionEntity::getId, execId)
                .set(WfNodeExecutionEntity::getStatus, "COMPLETED")
                .set(WfNodeExecutionEntity::getOutputData, "{\"approved\":true,\"score\":99}", mapping)
                .set(WfNodeExecutionEntity::getFinishedAt, OffsetDateTime.now()));
        assertEquals(1, updatedExec);

        int updatedInst = instanceMapper.update(new LambdaUpdateWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getId, instId)
                .set(WfInstanceEntity::getVariables, "{\"days\":3,\"stage\":\"done\"}", mapping)
                .set(WfInstanceEntity::getCurrentNodeIds, "[\"end_1\"]", mapping));
        assertEquals(1, updatedInst);

        WfNodeExecutionEntity reloadedExec = nodeExecutionMapper.selectById(execId);
        assertNotNull(reloadedExec);
        assertEquals("COMPLETED", reloadedExec.getStatus());
        assertTrue(reloadedExec.getOutputData().contains("\"approved\""));

        WfInstanceEntity reloadedInst = instanceMapper.selectById(instId);
        assertNotNull(reloadedInst);
        assertTrue(reloadedInst.getVariables().contains("\"stage\""));
        assertTrue(reloadedInst.getCurrentNodeIds().contains("end_1"));
    }

    @Test
    @DisplayName("真实 DB：pageDefinitions 在双租户 + 双组织（ORG / SELF）下严格遵守数据权限边界")
    void pageDefinitions_enforcesTenantAndOrgAndSelfBoundaries() {
        UUID orgA = UuidV7Util.nextId();
        UUID orgB = UuidV7Util.nextId();

        UUID defOrgAAlice = insertDefinition(TENANT_A, orgA, "wf_org_a_alice", "u-alice", "PUBLISHED");
        UUID defOrgABob = insertDefinition(TENANT_A, orgA, "wf_org_a_bob", "u-bob", "PUBLISHED");
        insertDefinition(TENANT_A, orgB, "wf_org_b_charlie", "u-charlie", "PUBLISHED");
        insertDefinition(TENANT_B, orgA, "wf_tenant_b_alice", "u-alice", "PUBLISHED");

        // ORG 范围管理员（仅可见 orgA）：看到租户 A + orgA 的 2 条，看不到 orgB 与租户 B
        UserContextHolder.set(new UserContext(
                "u-mgr-a", "mgr_a", TENANT_A,
                Set.of("ORG_ADMIN"), Set.of("workflow:def:list"), false,
                orgA.toString(), "ORG_A", DataScopeType.ORG, Set.of(orgA.toString())
        ));
        PageResult<WfDefinitionEntity> orgPage = definitionService.pageDefinitions(
                TENANT_A, new WorkflowPageQuery(null, null, 1, 20));
        assertEquals(2L, orgPage.total());
        assertEquals(Set.of(defOrgAAlice, defOrgABob),
                orgPage.records().stream().map(WfDefinitionEntity::getId).collect(java.util.stream.Collectors.toSet()));

        // SELF 用户 alice（激活 orgA）：只看到本人在租户 A + orgA 创建的 1 条
        UserContextHolder.set(new UserContext(
                "u-alice", "alice", TENANT_A,
                Set.of("USER"), Set.of("workflow:def:list"), false,
                orgA.toString(), "ORG_A", DataScopeType.SELF, Set.of(orgA.toString())
        ));
        PageResult<WfDefinitionEntity> selfPage = definitionService.pageDefinitions(
                TENANT_A, new WorkflowPageQuery(null, null, 1, 20));
        assertEquals(1L, selfPage.total());
        assertEquals(defOrgAAlice, selfPage.records().get(0).getId());
    }

    private UUID insertDefinition(String tenantId, UUID orgId, String flowCode, String createdBy, String status) {
        UUID id = UuidV7Util.nextId();
        WfDefinitionEntity def = new WfDefinitionEntity();
        def.setId(id);
        def.setTenantId(tenantId);
        def.setOrgId(orgId);
        def.setFlowCode(flowCode + "_" + id.toString().substring(0, 6));
        def.setFlowName("IT-" + flowCode);
        def.setCategory("GENERAL");
        def.setCurrentVersion(1);
        def.setDraftGraph("{\"nodes\":[],\"edges\":[]}");
        def.setDraftForm("[]");
        def.setStatus(status);
        def.setCreatedBy(createdBy);
        def.setCreatedAt(OffsetDateTime.now());
        def.setUpdatedBy(createdBy);
        def.setUpdatedAt(OffsetDateTime.now());
        def.setDeleted(false);
        definitionMapper.insert(def);
        return id;
    }

    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM workflow_center.wf_node_execution WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_instance WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM workflow_center.wf_definition WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
    }
}
