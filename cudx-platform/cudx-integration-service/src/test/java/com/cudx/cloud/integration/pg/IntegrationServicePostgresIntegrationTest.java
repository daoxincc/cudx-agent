package com.cudx.cloud.integration.pg;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.dto.IntegrationEndpointQuery;
import com.cudx.cloud.integration.engine.AuthResolver;
import com.cudx.cloud.integration.engine.IntegrationGuardService;
import com.cudx.cloud.integration.engine.SecretCryptoService;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.cudx.cloud.integration.mapper.IntEndpointMapper;
import com.cudx.cloud.integration.mapper.IntInvokeLogMapper;
import com.cudx.cloud.integration.mapper.IntSystemMapper;
import com.cudx.cloud.integration.service.impl.IntegrationServiceImpl;
import com.cudx.cloud.integration.dto.IntegrationLogQuery;
import com.cudx.cloud.integration.entity.IntInvokeLogEntity;
import com.cudx.cloud.integration.service.IntegrationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证外部端点及日志在双租户与多组织下的真实 SQL 数据隔离。 */
@Slf4j
@Import({IntegrationServiceImpl.class, IntegrationSecurityProperties.class})
@Transactional(rollbackFor = Exception.class)
@ExtendWith(IntegrationPostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = IntegrationPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class IntegrationServicePostgresIntegrationTest {

    private final String tenantA = "it-a-" + UUID.randomUUID();
    private final String tenantB = "it-b-" + UUID.randomUUID();

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private IntSystemMapper systemMapper;

    @Autowired
    private IntEndpointMapper endpointMapper;

    @Autowired
    private IntInvokeLogMapper logMapper;

    @Autowired
    private IntegrationService integrationService;
    @MockitoBean
    private SecretCryptoService crypto;
    @MockitoBean
    private AuthResolver authResolver;
    @MockitoBean
    private IntegrationGuardService guard;

    /**
     * 检查是否可用外部测试库或容器。
     * @return 是否具备测试环境
     */

    static boolean isDatabaseAvailable() {
        if (!EXTERNAL_URL.isBlank()) {
            return true;
        }
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Exception ex) {
            log.debug("测试容器不可用", ex);
            return false;
        }
    }

    /**
     * 配置隔离测试库。
     * @param registry 测试属性注册器
     */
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
                        .withDatabaseName("cudx_int_pg_it")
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

    /**
     * 初始化测试表。
     * @param url 测试库连接地址
     * @param username 测试账号
     * @param password 测试密码
     */
    private static void ensureTablesInitialized(String url, String username, String password) {
        String ddl = """
                CREATE SCHEMA IF NOT EXISTS integration_center;

                CREATE TABLE IF NOT EXISTS integration_center.int_system (
                    id UUID PRIMARY KEY,
                    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
                    org_id UUID,
                    system_code VARCHAR(64) NOT NULL,
                    system_name VARCHAR(128) NOT NULL,
                    base_url VARCHAR(512) NOT NULL,
                    default_protocol VARCHAR(32) NOT NULL DEFAULT 'REST',
                    auth_type VARCHAR(32) NOT NULL DEFAULT 'NONE',
                    auth_config_enc TEXT NOT NULL DEFAULT '',
                    timeout_ms INT NOT NULL DEFAULT 15000,
                    description VARCHAR(512) NOT NULL DEFAULT '',
                    status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
                    created_by VARCHAR(64) NOT NULL DEFAULT 'system',
                    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    updated_by VARCHAR(64) NOT NULL DEFAULT 'system',
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    deleted BOOLEAN NOT NULL DEFAULT FALSE
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_int_system_tenant_code
                    ON integration_center.int_system (tenant_id, system_code)
                    WHERE deleted = FALSE;

                CREATE TABLE IF NOT EXISTS integration_center.int_endpoint (
                    id UUID PRIMARY KEY,
                    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
                    org_id UUID,
                    system_id UUID NOT NULL,
                    endpoint_code VARCHAR(100) NOT NULL,
                    endpoint_name VARCHAR(128) NOT NULL,
                    protocol VARCHAR(32) NOT NULL DEFAULT 'REST',
                    http_method VARCHAR(16) NOT NULL DEFAULT 'POST',
                    path VARCHAR(512) NOT NULL DEFAULT '',
                    soap_action VARCHAR(256) NOT NULL DEFAULT '',
                    content_type VARCHAR(128) NOT NULL DEFAULT '',
                    headers_template TEXT NOT NULL DEFAULT '{}',
                    query_template TEXT NOT NULL DEFAULT '{}',
                    body_template TEXT NOT NULL DEFAULT '',
                    success_rule TEXT NOT NULL DEFAULT '{}',
                    extract_rules TEXT NOT NULL DEFAULT '{}',
                    timeout_ms INT NOT NULL DEFAULT 0,
                    description VARCHAR(512) NOT NULL DEFAULT '',
                    status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
                    controlled_write_action BOOLEAN NOT NULL DEFAULT FALSE,
                    created_by VARCHAR(64) NOT NULL DEFAULT 'system',
                    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    updated_by VARCHAR(64) NOT NULL DEFAULT 'system',
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    deleted BOOLEAN NOT NULL DEFAULT FALSE
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_int_endpoint_tenant_code
                    ON integration_center.int_endpoint (tenant_id, endpoint_code)
                    WHERE deleted = FALSE;

                CREATE TABLE IF NOT EXISTS integration_center.int_invoke_log (
                    id UUID PRIMARY KEY,
                    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
                    org_id UUID,
                    system_id UUID,
                    system_code VARCHAR(64) NOT NULL DEFAULT '',
                    endpoint_id UUID,
                    endpoint_code VARCHAR(100) NOT NULL DEFAULT '',
                    endpoint_name VARCHAR(128) NOT NULL DEFAULT '',
                    protocol VARCHAR(32) NOT NULL DEFAULT 'REST',
                    caller_module VARCHAR(32) NOT NULL DEFAULT 'DEBUG',
                    caller_ref_id VARCHAR(128) NOT NULL DEFAULT '',
                    request_url VARCHAR(1024) NOT NULL DEFAULT '',
                    http_method VARCHAR(16) NOT NULL DEFAULT 'POST',
                    request_headers TEXT NOT NULL DEFAULT '{}',
                    request_body TEXT NOT NULL DEFAULT '',
                    request_params TEXT NOT NULL DEFAULT '{}',
                    status_code INT NOT NULL DEFAULT 0,
                    response_body TEXT NOT NULL DEFAULT '',
                    extracted_data TEXT NOT NULL DEFAULT '{}',
                    success BOOLEAN NOT NULL DEFAULT FALSE,
                    error_message TEXT NOT NULL DEFAULT '',
                    duration_ms BIGINT NOT NULL DEFAULT 0,
                    sanitized_flag BOOLEAN,
                    has_extra_headers BOOLEAN,
                    created_by VARCHAR(64) NOT NULL DEFAULT 'system',
                    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                );
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化外部集成中心测试表结构失败", ex);
        }
    }

    /** 确保测试使用 Spring 代理的业务实现。 */
    @BeforeEach
    void setUp() {
        assertTrue(AopUtils.isAopProxy(integrationService));
    }

    /** 组织范围和本人范围分别验证可见端点集合。 */
    @Test
    @DisplayName("真实 DB：pageEndpoints 在双租户 + 双组织（ORG / SELF）下严格执行真实 SQL 数据权限过滤")
    void pageEndpoints_enforcesTenantAndOrgAndSelfDataScope() {
        UUID orgA = UuidV7Util.nextId();
        UUID orgB = UuidV7Util.nextId();
        UUID sysA = insertSystem(tenantA, orgA, "sys_a");
        UUID sysB = insertSystem(tenantB, orgA, "sys_b");

        UUID epOrgAAlice = insertEndpoint(tenantA, orgA, sysA, "u-alice");
        UUID epOrgABob = insertEndpoint(tenantA, orgA, sysA, "u-bob");
        insertEndpoint(tenantA, orgB, sysA, "u-charlie");
        insertEndpoint(tenantB, orgA, sysB, "u-alice");

        IntegrationEndpointQuery query = new IntegrationEndpointQuery(null, null, null, 1, 20);

        // ORG 范围管理员（仅可见 orgA）：看到租户 A + orgA 的 2 条，看不到 orgB 与租户 B
        UserContext orgMgr = new UserContext(
                "u-mgr-a", "mgr_a", tenantA,
                Set.of("ORG_ADMIN"), Set.of("integration:endpoint:list"), false,
                orgA.toString(), "ORG_A", DataScopeType.ORG, Set.of(orgA.toString())
        );
        PageResult<IntEndpointEntity> orgPage = integrationService.pageEndpoints(orgMgr, query);
        assertEquals(2L, orgPage.total());
        assertEquals(Set.of(epOrgAAlice, epOrgABob),
                orgPage.records().stream().map(IntEndpointEntity::getId).collect(java.util.stream.Collectors.toSet()));

        // SELF 用户 alice（激活 orgA）：只看到本人在租户 A + orgA 创建的 1 条
        UserContext selfAlice = new UserContext(
                "u-alice", "alice", tenantA,
                Set.of("USER"), Set.of("integration:endpoint:list"), false,
                orgA.toString(), "ORG_A", DataScopeType.SELF, Set.of(orgA.toString())
        );
        PageResult<IntEndpointEntity> selfPage = integrationService.pageEndpoints(selfAlice, query);
        assertEquals(1L, selfPage.total());
        assertEquals(epOrgAAlice, selfPage.records().get(0).getId());
    }

    /**
     * 插入测试系统。
     * @param tenantId 租户编号
     * @param orgId 组织编号
     * @param code 编码前缀
     * @return 系统编号
     */
    private UUID insertSystem(String tenantId, UUID orgId, String code) {
        UUID id = UuidV7Util.nextId();
        IntSystemEntity s = new IntSystemEntity();
        s.setId(id);
        s.setTenantId(tenantId);
        s.setOrgId(orgId);
        s.setSystemCode(code + "_" + id);
        s.setSystemName("IT-" + code);
        s.setBaseUrl("http://127.0.0.1");
        s.setDefaultProtocol("REST");
        s.setAuthType("NONE");
        s.setTimeoutMs(5000);
        s.setStatus("ENABLED");
        s.setCreatedBy("pg_it");
        s.setCreatedAt(OffsetDateTime.now());
        s.setUpdatedBy("pg_it");
        s.setUpdatedAt(OffsetDateTime.now());
        s.setDeleted(false);
        systemMapper.insert(s);
        return id;
    }

    /**
     * 插入测试端点。
     * @param tenantId 租户编号
     * @param orgId 组织编号
     * @param systemId 系统编号
     * @param createdBy 创建者
     * @return 端点编号
     */
    private UUID insertEndpoint(String tenantId, UUID orgId, UUID systemId, String createdBy) {
        UUID id = UuidV7Util.nextId();
        IntEndpointEntity e = new IntEndpointEntity();
        e.setId(id);
        e.setTenantId(tenantId);
        e.setOrgId(orgId);
        e.setSystemId(systemId);
        e.setEndpointCode("ep_" + id);
        e.setEndpointName("IT-" + id);
        e.setProtocol("REST");
        e.setHttpMethod("GET");
        e.setPath("/v1/ping");
        e.setTimeoutMs(0);
        e.setStatus("ENABLED");
        e.setCreatedBy(createdBy);
        e.setCreatedAt(OffsetDateTime.now());
        e.setUpdatedBy(createdBy);
        e.setUpdatedAt(OffsetDateTime.now());
        e.setDeleted(false);
        endpointMapper.insert(e);
        return id;
    }

    /** 本人可见当前组织或无组织的个人日志，组织管理员还可见同组织他人日志。 */
    @Test
    void logScopeAndFailureFilter() {
        UUID org = UuidV7Util.nextId();
        UUID own = insertLog(tenantA, org, "u-alice", false);
        UUID legacy = insertLog(tenantA, null, "alice", false);
        UUID peer = insertLog(tenantA, org, "bob", false);
        insertLog(tenantA, null, "bob", false);
        insertLog(tenantA, org, "alice", true);
        insertLog(tenantA, UuidV7Util.nextId(), "alice", false);
        insertLog(tenantB, org, "u-alice", false);

        assertVisibleFailures(org, DataScopeType.SELF, Set.of(own, legacy));
        assertVisibleFailures(org, DataScopeType.ORG, Set.of(own, legacy, peer));
    }

    /**
     * 核对失败日志总数与实际编号集合。
     * @param org 激活组织
     * @param scope 数据范围
     * @param expected 预期日志编号
     */
    private void assertVisibleFailures(UUID org, DataScopeType scope, Set<UUID> expected) {
        UserContext user = new UserContext("u-alice", "alice", tenantA, Set.of(), Set.of(), false,
                org.toString(), "ORG_A", scope, Set.of(org.toString()));
        IntegrationLogQuery query = new IntegrationLogQuery("orders", " rest ", " debug ", false, 1, 20);
        PageResult<IntInvokeLogEntity> page = integrationService.pageLogs(user, query);
        assertEquals(expected.size(), page.total());
        assertEquals(expected, page.records().stream().map(IntInvokeLogEntity::getId)
                .collect(java.util.stream.Collectors.toSet()));
    }

    /**
     * 插入调用记录。
     * @param tenantId 租户编号
     * @param orgId 所属组织
     * @param owner 创建者
     * @param success 调用结果
     * @return 日志编号
     */
    private UUID insertLog(String tenantId, UUID orgId, String owner, boolean success) {
        IntInvokeLogEntity entry = new IntInvokeLogEntity();
        entry.setId(UuidV7Util.nextId());
        entry.setTenantId(tenantId);
        entry.setOrgId(orgId);
        entry.setEndpointCode("orders");
        entry.setProtocol("REST");
        entry.setCallerModule("DEBUG");
        entry.setCreatedBy(owner);
        entry.setCreatedAt(OffsetDateTime.now());
        entry.setSuccess(success);
        logMapper.insert(entry);
        return entry.getId();
    }
}
