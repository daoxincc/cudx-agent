package com.cudx.cloud.audit.pg;

import com.cudx.cloud.audit.dto.AgentTraceQuery;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditAlertMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.mapper.AuditLoginLogMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.audit.service.impl.AuditAlertSupport;
import com.cudx.cloud.audit.service.impl.AuditArchiveExportSupport;
import com.cudx.cloud.audit.service.impl.AuditHashChainSupport;
import com.cudx.cloud.audit.service.impl.AuditServiceImpl;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import com.cudx.cloud.audit.service.AuditPolicyService;
import com.cudx.cloud.audit.service.AuditPolicyService.UpdatePolicyCommand;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 审计中心真实 PostgreSQL 18 集成测试：
 * 验证 {@link AuditAgentTraceMapper#sumSessionTokens(String, String)} 跨租户同会话 ID 绝不串算，
 * 以及 {@link AuditServiceImpl#queryAgentTraces(AgentTraceQuery)} 在双租户与 {@code SELF}/{@code ALL} 下的真实 SQL 隔离。
 */
@ExtendWith(AuditPostgresEnvAvailableCondition.class)
@Import({AuditPolicyService.class, AuditServiceImpl.class})
@SpringBootTest(
        classes = AuditPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class AuditServicePostgresIntegrationTest {

    private final String tenantA = "audit-a-" + UUID.randomUUID();
    private final String tenantB = "audit-b-" + UUID.randomUUID();

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private AuditDataChangeMapper dataChangeMapper;

    @Autowired
    private AuditAgentTraceMapper agentTraceMapper;

    @Autowired
    private AuditLoginLogMapper loginLogMapper;

    @Autowired
    private AuditAlertMapper alertMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AuditPolicyService policies;

    @Autowired
    private TransactionTemplate transactions;

    private final String policyTenant = "it_policy_" + UuidV7Util.nextId();

    @Autowired
    private AuditService auditService;
    @MockitoBean
    private AuditHashChainSupport hashChain;
    @MockitoBean
    private AuditAlertSupport alerts;
    @MockitoBean
    private AuditArchiveExportSupport archives;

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
                        .withDatabaseName("cudx_audit_pg_it")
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
                CREATE SCHEMA IF NOT EXISTS audit_center;
                CREATE TABLE IF NOT EXISTS audit_center.audit_policy_config (
                    id                            UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id                     VARCHAR(64)  NOT NULL UNIQUE,
                    session_token_spike_threshold BIGINT       NOT NULL DEFAULT 50000,
                    tool_failure_window_minutes   INT          NOT NULL DEFAULT 10,
                    tool_failure_threshold        BIGINT       NOT NULL DEFAULT 5,
                    guardrail_window_minutes      INT          NOT NULL DEFAULT 10,
                    guardrail_threshold           BIGINT       NOT NULL DEFAULT 3,
                    login_failure_window_minutes  INT          NOT NULL DEFAULT 5,
                    login_failure_threshold       BIGINT       NOT NULL DEFAULT 5,
                    hot_retention_days            INT          NOT NULL DEFAULT 90,
                    updated_by                    VARCHAR(128) NOT NULL DEFAULT 'system',
                    updated_at                    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS audit_center.audit_agent_trace (
                    id               UUID           PRIMARY KEY DEFAULT uuidv7(),
                    seq_no           BIGSERIAL      UNIQUE NOT NULL,
                    tenant_id        VARCHAR(64)    NOT NULL DEFAULT 'default',
                    org_id           UUID,
                    session_id       VARCHAR(128),
                    turn_id          VARCHAR(128),
                    step_id          VARCHAR(128),
                    step_type        VARCHAR(64)    NOT NULL,
                    trace_id         VARCHAR(128),
                    actor_id         VARCHAR(128),
                    actor_name       VARCHAR(128),
                    agent_name       VARCHAR(128),
                    source_agent     VARCHAR(128),
                    target_agent     VARCHAR(128),
                    handoff_summary  TEXT,
                    handoff_status   VARCHAR(32),
                    tool_name        VARCHAR(128),
                    tool_args        TEXT,
                    tool_result      TEXT,
                    risk_level       VARCHAR(32)    NOT NULL DEFAULT 'LOW',
                    model_name       VARCHAR(128),
                    prompt_version   VARCHAR(64),
                    model_params     TEXT,
                    input_tokens     INTEGER        DEFAULT 0,
                    output_tokens    INTEGER        DEFAULT 0,
                    total_tokens     INTEGER        DEFAULT 0,
                    estimated_cost   NUMERIC(12, 6) DEFAULT 0,
                    latency_ms       BIGINT         DEFAULT 0,
                    status           VARCHAR(32)    NOT NULL DEFAULT 'SUCCESS',
                    error_message    TEXT,
                    approval_status  VARCHAR(32),
                    approver_id      VARCHAR(128),
                    approver_name    VARCHAR(128),
                    approval_comment TEXT,
                    guardrail_type   VARCHAR(64),
                    blocked          BOOLEAN        NOT NULL DEFAULT FALSE,
                    guardrail_detail TEXT,
                    input_summary    TEXT,
                    output_summary   TEXT,
                    prev_hash        VARCHAR(64)    NOT NULL,
                    record_hash      VARCHAR(64)    NOT NULL,
                    archived         BOOLEAN        NOT NULL DEFAULT FALSE,
                    created_at       TIMESTAMPTZ    NOT NULL DEFAULT NOW()
                );
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化审计中心测试表结构失败", ex);
        }
    }

    @BeforeEach
    void setUp() {
        UserContextHolder.clear();
        assertTrue(AopUtils.isAopProxy(auditService));
        assertTrue(AopUtils.isAopProxy(policies));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：不同租户存在相同 sessionId 时，sumSessionTokens 必须按租户严格隔离，绝不串算")
    void sumSessionTokens_isolatesSameSessionIdAcrossTenants() {
        String sharedSessionId = "shared-sess-" + UUID.randomUUID();
        insertTrace(tenantA, sharedSessionId, "u-alice", "alice", 1200);
        insertTrace(tenantA, sharedSessionId, "u-alice", "alice", 800);
        insertTrace(tenantB, sharedSessionId, "u-bob", "bob", 5000);

        assertEquals(2000L, agentTraceMapper.sumSessionTokens(tenantA, sharedSessionId));
        assertEquals(5000L, agentTraceMapper.sumSessionTokens(tenantB, sharedSessionId));
        assertEquals(0L, agentTraceMapper.sumSessionTokens("tc_non_existent", sharedSessionId));
    }

    @Test
    @DisplayName("真实 DB：queryAgentTraces 在双租户与 SELF/ALL 数据权限下严格执行真实 SQL 过滤")
    void queryAgentTraces_enforcesTenantAndSelfDataScopeInRealSql() {
        String sessA = "sess-scope-" + UUID.randomUUID();
        insertTrace(tenantA, sessA, "u-alice", "alice", 100);
        insertTrace(tenantA, sessA, "u-bob", "bob", 200);
        insertTrace(tenantB, sessA, "u-alice", "alice", 300);

        // 租户 A 的 SELF 用户 alice：只能看到自己在租户 A 的 1 条，绝看不到租户 A 的 bob 或租户 B 同名 alice
        UserContextHolder.set(new UserContext(
                "u-alice", "alice", tenantA,
                Set.of("USER"), Set.of("audit:trace:list"), false,
                null, null, DataScopeType.SELF, Set.of()
        ));
        AgentTraceQuery query = new AgentTraceQuery();
        query.setSessionId(sessA);
        query.setPageNum(1);
        query.setPageSize(20);

        PageResult<AuditService.AgentTraceView> selfPage = auditService.queryAgentTraces(query);
        assertEquals(1L, selfPage.total());
        assertEquals("u-alice", selfPage.records().get(0).actorId());

        // 租户 A 的 ALL 管理员：能看到租户 A 全部 2 条，但绝看不到租户 B 的记录
        UserContextHolder.set(new UserContext(
                "u-admin", "admin", tenantA,
                Set.of("ADMIN"), Set.of("audit:trace:list"), true,
                null, null, DataScopeType.ALL, Set.of()
        ));
        PageResult<AuditService.AgentTraceView> allPage = auditService.queryAgentTraces(query);
        assertEquals(2L, allPage.total());
        assertEquals(Set.of("u-alice", "u-bob"),
                allPage.records().stream().map(AuditService.AgentTraceView::actorId).collect(java.util.stream.Collectors.toSet()));
    }

    private void insertTrace(String tenantId, String sessionId, String actorId, String actorName, int totalTokens) {
        AuditAgentTraceEntity e = new AuditAgentTraceEntity();
        e.setId(UuidV7Util.nextId());
        e.setTenantId(tenantId);
        e.setSessionId(sessionId);
        e.setTurnId("turn-1");
        e.setStepId("step-" + e.getId());
        e.setStepType("LLM_CALL");
        e.setTraceId("trace-1");
        e.setActorId(actorId);
        e.setActorName(actorName);
        e.setAgentName("test-agent");
        e.setRiskLevel("LOW");
        e.setModelName("test-model");
        e.setInputTokens(totalTokens / 2);
        e.setOutputTokens(totalTokens - totalTokens / 2);
        e.setTotalTokens(totalTokens);
        e.setEstimatedCost(BigDecimal.ZERO);
        e.setLatencyMs(10L);
        e.setStatus("SUCCESS");
        e.setBlocked(false);
        e.setArchived(false);
        e.setPrevHash("GENESIS");
        e.setRecordHash("hash-" + e.getId());
        e.setCreatedAt(OffsetDateTime.now());
        agentTraceMapper.insert(e);
    }

    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM audit_center.audit_policy_config WHERE tenant_id = ?", policyTenant);
        jdbcTemplate.update("DELETE FROM audit_center.audit_agent_trace WHERE tenant_id IN (?, ?)", tenantA, tenantB);
    }

    /** 事务内可见自身更新，回滚后读取仍为最近一次已提交策略。 */
    @Test
    void policyRollbackKeepsCommittedValues() {
        assertTrue(AopUtils.isAopProxy(policies));
        policies.savePolicy(policyTenant, retention(45), "alice");
        assertEquals(45, policies.getEffectivePolicy(policyTenant).hotRetentionDays());
        transactions.executeWithoutResult(status -> {
            policies.savePolicy(policyTenant, retention(60), "bob");
            assertEquals(60, policies.getEffectivePolicy(policyTenant).hotRetentionDays());
            status.setRollbackOnly();
        });
        assertEquals(45, jdbcTemplate.queryForObject(
                "SELECT hot_retention_days FROM audit_center.audit_policy_config WHERE tenant_id = ?",
                Integer.class, policyTenant));
        assertEquals(45, policies.getEffectivePolicy(policyTenant).hotRetentionDays());
    }

    /** 首次保存和更新均应在提交后替换旧策略，且不影响其他租户。 */
    @Test
    void policyLimitsAndTenantIsolation() {
        var defaults = policies.getEffectivePolicy(policyTenant);
        var high = new UpdatePolicyCommand(Long.MAX_VALUE, 0, 1001L, 1441, 0L, 0, 1001L, 3651);
        policies.savePolicy(" " + policyTenant + " ", high, "alice");
        var saved = policies.getEffectivePolicy(policyTenant);
        assertEquals(10000000L, saved.sessionTokenSpikeThreshold());
        assertEquals(1, saved.toolFailureWindowMinutes());
        assertEquals(1000L, saved.toolFailureThreshold());
        assertEquals(1440, saved.guardrailWindowMinutes());
        assertEquals(1L, saved.guardrailThreshold());
        assertEquals(1, saved.loginFailureWindowMinutes());
        assertEquals(1000L, saved.loginFailureThreshold());
        assertEquals(3650, saved.hotRetentionDays());
        policies.savePolicy(policyTenant, retention(1), "bob");
        assertEquals(7, policies.getEffectivePolicy(policyTenant).hotRetentionDays());
        assertEquals(defaults, policies.getEffectivePolicy(policyTenant + "_other"));
    }

    /**
     * 构造仅指定热数据留存天数的更新命令。
     *
     * @param days 留存天数
     * @return 其余参数采用默认值的策略命令
     */
    private UpdatePolicyCommand retention(int days) {
        return new UpdatePolicyCommand(null, null, null, null, null, null, null, days);
    }

    /** 用独立数据库写入模拟另一实例提交策略，已读租户也必须立即看到新值。 */
    @Test
    void policyReflectsExternalCommit() {
        policies.savePolicy(policyTenant, retention(45), "alice");
        assertEquals(45, policies.getEffectivePolicy(policyTenant).hotRetentionDays());
        assertEquals(1, jdbcTemplate.update("""
                UPDATE audit_center.audit_policy_config SET hot_retention_days = 71, updated_by = 'bob'
                WHERE tenant_id = ?
                """, policyTenant));
        var current = policies.getEffectivePolicy(policyTenant);
        assertEquals(71, current.hotRetentionDays());
        assertEquals("bob", current.updatedBy());
    }

    /** 两个独立事务并发首次保存同租户策略，最终只保留一份完整配置。 */
    @Test
    void concurrentFirstSave() throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(UserContextHolder.wrapCallable(() -> {
                start.await(5, TimeUnit.SECONDS);
                return policies.savePolicy(policyTenant, retention(31), "alice");
            }));
            var second = pool.submit(UserContextHolder.wrapCallable(() -> {
                start.await(5, TimeUnit.SECONDS);
                return policies.savePolicy(policyTenant, retention(42), "bob");
            }));
            var a = first.get(10, TimeUnit.SECONDS);
            var b = second.get(10, TimeUnit.SECONDS);
            assertEquals(31, a.hotRetentionDays());
            assertEquals(42, b.hotRetentionDays());
            assertTrue(Set.of(a, b).contains(policies.getEffectivePolicy(policyTenant)));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM audit_center.audit_policy_config WHERE tenant_id = ?", Integer.class, policyTenant));
        }
    }
}
