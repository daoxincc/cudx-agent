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

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * 外部接口集成中心真实 PostgreSQL 18 集成测试：
 * 验证 {@link IntegrationServiceImpl#pageEndpoints(UserContext, EndpointPageQuery)} 在双租户 + 双组织（{@code ORG} / {@code SELF}）
 * 下的真实 SQL 隔离，确保不会跨租户或跨组织泄漏接口定义。
 */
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

    private static final String TENANT_A = "tc_int_pg_a";
    private static final String TENANT_B = "tc_int_pg_b";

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
    private JdbcTemplate jdbcTemplate;

    private IntegrationServiceImpl integrationService;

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
                    .withDatabaseName("cudx_int_pg_it")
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
        cleanTestData();
        integrationService = new IntegrationServiceImpl(
                systemMapper,
                endpointMapper,
                logMapper,
                mock(SecretCryptoService.class),
                mock(AuthResolver.class),
                List.of(),
                new IntegrationSecurityProperties(),
                mock(IntegrationGuardService.class),
                new ObjectMapper()
        );
    }

    @AfterEach
    void tearDown() {
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：pageEndpoints 在双租户 + 双组织（ORG / SELF）下严格执行真实 SQL 数据权限过滤")
    void pageEndpoints_enforcesTenantAndOrgAndSelfDataScope() {
        UUID orgA = UuidV7Util.nextId();
        UUID orgB = UuidV7Util.nextId();
        UUID sysA = insertSystem(TENANT_A, orgA, "sys_a");
        UUID sysB = insertSystem(TENANT_B, orgA, "sys_b");

        UUID epOrgAAlice = insertEndpoint(TENANT_A, orgA, sysA, "ep_a_alice", "u-alice");
        UUID epOrgABob = insertEndpoint(TENANT_A, orgA, sysA, "ep_a_bob", "u-bob");
        insertEndpoint(TENANT_A, orgB, sysA, "ep_b_charlie", "u-charlie");
        insertEndpoint(TENANT_B, orgA, sysB, "ep_tb_alice", "u-alice");

        IntegrationEndpointQuery query = new IntegrationEndpointQuery(null, null, null, 1, 20);

        // ORG 范围管理员（仅可见 orgA）：看到租户 A + orgA 的 2 条，看不到 orgB 与租户 B
        UserContext orgMgr = new UserContext(
                "u-mgr-a", "mgr_a", TENANT_A,
                Set.of("ORG_ADMIN"), Set.of("integration:endpoint:list"), false,
                orgA.toString(), "ORG_A", DataScopeType.ORG, Set.of(orgA.toString())
        );
        PageResult<IntEndpointEntity> orgPage = integrationService.pageEndpoints(orgMgr, query);
        assertEquals(2L, orgPage.total());
        assertEquals(Set.of(epOrgAAlice, epOrgABob),
                orgPage.records().stream().map(IntEndpointEntity::getId).collect(java.util.stream.Collectors.toSet()));

        // SELF 用户 alice（激活 orgA）：只看到本人在租户 A + orgA 创建的 1 条
        UserContext selfAlice = new UserContext(
                "u-alice", "alice", TENANT_A,
                Set.of("USER"), Set.of("integration:endpoint:list"), false,
                orgA.toString(), "ORG_A", DataScopeType.SELF, Set.of(orgA.toString())
        );
        PageResult<IntEndpointEntity> selfPage = integrationService.pageEndpoints(selfAlice, query);
        assertEquals(1L, selfPage.total());
        assertEquals(epOrgAAlice, selfPage.records().get(0).getId());
    }

    private UUID insertSystem(String tenantId, UUID orgId, String code) {
        UUID id = UuidV7Util.nextId();
        IntSystemEntity s = new IntSystemEntity();
        s.setId(id);
        s.setTenantId(tenantId);
        s.setOrgId(orgId);
        s.setSystemCode(code + "_" + id.toString().substring(0, 6));
        s.setSystemName("IT-" + code);
        s.setBaseUrl("https://api.example.com");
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

    private UUID insertEndpoint(String tenantId, UUID orgId, UUID systemId, String code, String createdBy) {
        UUID id = UuidV7Util.nextId();
        IntEndpointEntity e = new IntEndpointEntity();
        e.setId(id);
        e.setTenantId(tenantId);
        e.setOrgId(orgId);
        e.setSystemId(systemId);
        e.setEndpointCode(code + "_" + id.toString().substring(0, 6));
        e.setEndpointName("IT-" + code);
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

    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM integration_center.int_invoke_log WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM integration_center.int_endpoint WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM integration_center.int_system WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
    }
}
