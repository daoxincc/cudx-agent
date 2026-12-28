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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * 审计中心真实 PostgreSQL 18 集成测试：
 * 验证 {@link AuditAgentTraceMapper#sumSessionTokens(String, String)} 跨租户同会话 ID 绝不串算，
 * 以及 {@link AuditServiceImpl#queryAgentTraces(AuditAgentTraceQuery)} 在双租户与 {@code SELF}/{@code ALL} 下的真实 SQL 隔离。
 */
@ExtendWith(AuditPostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = AuditPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class AuditServicePostgresIntegrationTest {

    private static final String TENANT_A = "tc_audit_pg_a";
    private static final String TENANT_B = "tc_audit_pg_b";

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

    private AuditServiceImpl auditService;

    static boolean isDatabaseAvailable() {
        if (!EXTERNAL_URL.isBlank()) {
            return true;
        }
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable ex) {
            return false;
        }
    }

    @DynamicPropertySource
    static void registerDatasourceProperties(DynamicPropertyRegistry registry) {
        if (!EXTERNAL_URL.isBlank()) {
            registry.add("spring.datasource.url", () -> EXTERNAL_URL);
            registry.add("spring.datasource.username", () -> EXTERNAL_USER);
            registry.add("spring.datasource.password", () -> EXTERNAL_PASS);
            registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
            return;
        }
        if (pgContainer == null) {
            pgContainer = new PostgreSQLContainer("postgres:18-alpine")
                    .withDatabaseName("cudx_audit_pg_it")
                    .withUsername("cudx")
                    .withPassword("cudx123456");
            pgContainer.start();
        }
        registry.add("spring.datasource.url", pgContainer::getJdbcUrl);
        registry.add("spring.datasource.username", pgContainer::getUsername);
        registry.add("spring.datasource.password", pgContainer::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @BeforeEach
    void setUp() {
        UserContextHolder.clear();
        cleanTestData();
        auditService = new AuditServiceImpl(
                dataChangeMapper,
                agentTraceMapper,
                loginLogMapper,
                alertMapper,
                new ObjectMapper(),
                mock(AuditHashChainSupport.class),
                mock(AuditAlertSupport.class),
                mock(AuditArchiveExportSupport.class)
        );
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
        insertTrace(TENANT_A, sharedSessionId, "u-alice", "alice", 1200);
        insertTrace(TENANT_A, sharedSessionId, "u-alice", "alice", 800);
        insertTrace(TENANT_B, sharedSessionId, "u-bob", "bob", 5000);

        assertEquals(2000L, agentTraceMapper.sumSessionTokens(TENANT_A, sharedSessionId));
        assertEquals(5000L, agentTraceMapper.sumSessionTokens(TENANT_B, sharedSessionId));
        assertEquals(0L, agentTraceMapper.sumSessionTokens("tc_non_existent", sharedSessionId));
    }

    @Test
    @DisplayName("真实 DB：queryAgentTraces 在双租户与 SELF/ALL 数据权限下严格执行真实 SQL 过滤")
    void queryAgentTraces_enforcesTenantAndSelfDataScopeInRealSql() {
        String sessA = "sess-scope-" + UUID.randomUUID();
        insertTrace(TENANT_A, sessA, "u-alice", "alice", 100);
        insertTrace(TENANT_A, sessA, "u-bob", "bob", 200);
        insertTrace(TENANT_B, sessA, "u-alice", "alice", 300);

        // 租户 A 的 SELF 用户 alice：只能看到自己在租户 A 的 1 条，绝看不到租户 A 的 bob 或租户 B 同名 alice
        UserContextHolder.set(new UserContext(
                "u-alice", "alice", TENANT_A,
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
                "u-admin", "admin", TENANT_A,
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
        jdbcTemplate.update("DELETE FROM audit_center.audit_agent_trace WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
    }
}
