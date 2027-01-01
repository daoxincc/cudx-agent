package com.cudx.cloud.audit.pg;

import com.cudx.cloud.audit.dto.AgentTraceQuery;
import com.cudx.cloud.audit.controller.AuditController;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.dto.JobExecuteRequest;
import com.cudx.cloud.api.job.enums.JobBlockStrategy;
import com.cudx.cloud.audit.job.AuditArchiveJobHandler;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.web.CommonGlobalExceptionHandler;
import com.cudx.cloud.common.web.SecurityPermissionInterceptor;
import com.cudx.cloud.export.core.ExcelExporter;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import java.util.ArrayList;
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
@Import({AuditPolicyService.class, AuditServiceImpl.class, AuditArchiveExportSupport.class, AuditController.class, AuditArchiveJobHandler.class})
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
    private ExcelExporter exporter;
    @Autowired
    private AuditController controller;
    @Autowired
    private AuditArchiveJobHandler archiveJob;
    @TempDir
    static Path archiveDir;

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
        registry.add("cudx.audit.archive-dir", () -> archiveDir.toString());
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    /**
     * 复用项目初始化脚本中的审计表结构和归档租户升级语句。
     * @param url 隔离测试库地址
     * @param username 测试账号
     * @param password 测试密码
     */
    private static void ensureTablesInitialized(String url, String username, String password) {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("deploy/postgres/init.sql"))) {
            root = root.getParent();
        }
        if (root == null) {
            throw new IllegalStateException("未找到项目数据库初始化脚本");
        }
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            String sql = Files.readString(root.resolve("deploy/postgres/init.sql"));
            stmt.execute("CREATE SCHEMA IF NOT EXISTS audit_center");
            for (String table : List.of("audit_policy_config", "audit_agent_trace", "audit_data_change",
                    "audit_login_log", "audit_archive_log")) {
                int start = sql.indexOf("CREATE TABLE IF NOT EXISTS audit_center." + table + " (");
                stmt.execute(sql.substring(start, sql.indexOf(");", start) + 2));
            }
            int start = sql.indexOf("ALTER TABLE audit_center.audit_archive_log ADD COLUMN IF NOT EXISTS tenant_id");
            stmt.execute(sql.substring(start, sql.indexOf(';', start)));
        } catch (SQLException | IOException ex) {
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
        jdbcTemplate.update("DELETE FROM audit_center.audit_policy_config WHERE tenant_id IN (?, ?, ?)", policyTenant, tenantA, tenantB);
        jdbcTemplate.update("DELETE FROM audit_center.audit_archive_log WHERE tenant_id IN (?, ?)", tenantA, tenantB);
        jdbcTemplate.update("DELETE FROM audit_center.audit_data_change WHERE tenant_id IN (?, ?)", tenantA, tenantB);
        jdbcTemplate.update("DELETE FROM audit_center.audit_login_log WHERE tenant_id IN (?, ?)", tenantA, tenantB);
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

    /** 手动归档只处理当前租户的过期记录，查询和执行使用独立权限。 */
    @Test
    void archiveHttpTenantBoundary() throws Exception {
        policies.savePolicy(tenantA, retention(10), "alice");
        for (String tenant : List.of(tenantA, tenantB)) {
            seedArchiveRows(tenant);
        }
        String permissions = AuthHeaderConstants.HEADER_USER_PERMISSIONS;
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .defaultRequest(get("/").header(AuthHeaderConstants.HEADER_USER_ID, "u-alice")
                        .header(AuthHeaderConstants.HEADER_USER_NAME, "alice"))
                .addInterceptors(new SecurityPermissionInterceptor())
                .setControllerAdvice(new CommonGlobalExceptionHandler()).build();
        mvc.perform(post("/audit/archives/run").header(AuthHeaderConstants.HEADER_TENANT_ID, tenantA)
                .header(permissions, "menu:audit:overview")).andExpect(status().isForbidden());
        mvc.perform(post("/audit/archives/run").header(AuthHeaderConstants.HEADER_TENANT_ID, tenantA)
                .header(permissions, "audit:archive:run")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].recordCount").value(1));
        mvc.perform(get("/audit/archives").header(AuthHeaderConstants.HEADER_TENANT_ID, tenantB)
                .header(permissions, "menu:audit:overview")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(get("/audit/archives").header(AuthHeaderConstants.HEADER_TENANT_ID, tenantA)
                .header(permissions, "menu:audit:overview")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3));
        for (String table : List.of("audit_data_change", "audit_agent_trace", "audit_login_log")) {
            String count = "SELECT count(*) FROM audit_center." + table + " WHERE tenant_id = ? AND archived";
            assertEquals(1, jdbcTemplate.queryForObject(count, Integer.class, tenantA));
            assertEquals(0, jdbcTemplate.queryForObject(count, Integer.class, tenantB));
        }
        List<String> paths = jdbcTemplate.queryForList(
                "SELECT archive_path FROM audit_center.audit_archive_log WHERE tenant_id = ?", String.class, tenantA);
        assertEquals(3, paths.size());
        for (String path : paths) {
            var lines = Files.readAllLines(Path.of(path));
            assertEquals(1, lines.size());
            assertTrue(lines.getFirst().contains(tenantA));
        }
    }

    /**
     * 写入三类已超过十天且未超过默认保留期的热数据。
     * @param tenant 租户编号
     */
    private void seedArchiveRows(String tenant) {
        jdbcTemplate.update("""
                INSERT INTO audit_center.audit_data_change
                    (tenant_id, biz_module, biz_table, action, prev_hash, record_hash, created_at)
                VALUES (?, 'test', 'orders', 'UPDATE', 'GENESIS', 'test', now() - interval '20 days')
                """, tenant);
        jdbcTemplate.update("""
                INSERT INTO audit_center.audit_agent_trace (tenant_id, step_type, prev_hash, record_hash, created_at)
                VALUES (?, 'LLM_CALL', 'GENESIS', 'test', now() - interval '20 days')
                """, tenant);
        jdbcTemplate.update("""
                INSERT INTO audit_center.audit_login_log (tenant_id, username, created_at)
                VALUES (?, 'alice', now() - interval '20 days')
                """, tenant);
    }

    /** 两个事务同时触发归档，每类数据只允许成功写入一个文件，另一个批次应跳过。 */
    @Test
    void archiveConcurrentRuns() throws Exception {
        seedArchiveRows(tenantA);
        UserContextHolder.set(new UserContext("u-alice", "alice", tenantA, Set.of(), Set.of(), false,
                null, null, DataScopeType.ALL, Set.of()));
        CyclicBarrier start = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var action = UserContextHolder.wrapCallable(() -> {
                start.await(5, TimeUnit.SECONDS);
                return auditService.runArchive(10, "alice").stream().mapToLong(row -> row.getRecordCount()).sum();
            });
            var first = pool.submit(action);
            var second = pool.submit(action);
            assertEquals(Set.of(0L, 3L), Set.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)));
        }
        var history = auditService.listArchiveLogs();
        assertEquals(6, history.size());
        assertEquals(3, history.stream().filter(row -> "SUCCESS".equals(row.getStatus())).count());
        assertEquals(3, history.stream().filter(row -> "SKIPPED".equals(row.getStatus())).count());
    }

    /** 归档任务应使用调度定义的租户，忽略参数中的租户，结束后恢复原上下文。 */
    @Test
    void scheduledArchiveUsesJobTenant() {
        seedArchiveRows(tenantA);
        seedArchiveRows(tenantB);
        policies.savePolicy(tenantA, retention(10), "alice");
        UserContext previous = new UserContext("u-bob", "bob", tenantB, Set.of(), Set.of(), false);
        UserContextHolder.set(previous);
        JobExecuteRequest request = new JobExecuteRequest(UuidV7Util.nextId(), UuidV7Util.nextId(), "audit",
                "auditColdHotArchiveJob", "{\"tenantId\":\"" + tenantB + "\"}", 0, 1, 60,
                JobBlockStrategy.SERIAL, tenantA, "trace");
        assertTrue(archiveJob.archiveColdHot(new JobContext(request)).ok());
        assertEquals(previous, UserContextHolder.get());
        assertTrue(auditService.listArchiveLogs().isEmpty());
        assertEquals(3, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_center.audit_archive_log
                WHERE tenant_id = ? AND status = 'SUCCESS' AND record_count = 1
                """, Integer.class, tenantA));
    }

    /** 外层事务回滚后删除本批文件，重试仍能完整归档并保留已提交文件。 */
    @Test
    void rollbackRemovesUncommittedArchiveFiles() {
        seedArchiveRows(tenantA);
        UserContextHolder.set(new UserContext("u-alice", "alice", tenantA, Set.of(), Set.of(), false,
                null, null, DataScopeType.ALL, Set.of()));
        List<Path> created = new ArrayList<>();
        transactions.executeWithoutResult(status -> {
            var rows = auditService.runArchive(10, "alice");
            assertEquals(3, rows.size());
            for (var row : rows) {
                assertEquals("SUCCESS", row.getStatus());
                Path file = Path.of(row.getArchivePath());
                assertTrue(Files.isRegularFile(file));
                created.add(file);
            }
            status.setRollbackOnly();
        });
        assertTrue(auditService.listArchiveLogs().isEmpty());
        assertTrue(created.stream().allMatch(Files::notExists));

        var retry = auditService.runArchive(10, "alice");
        assertEquals(3, retry.size());
        for (var row : retry) {
            assertEquals("SUCCESS", row.getStatus());
            assertEquals(1L, row.getRecordCount());
            assertTrue(Files.isRegularFile(Path.of(row.getArchivePath())));
        }
    }
}
