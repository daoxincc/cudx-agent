package com.cudx.cloud.auth.pg;

import com.cudx.cloud.auth.security.MyBatisAuthorizationConsentService;
import com.cudx.cloud.auth.security.MyBatisRegisteredClientRepository;
import com.cudx.cloud.auth.service.AuthSessionPolicyService;
import com.cudx.cloud.auth.service.AuthSessionPolicyService.SessionPolicySnapshot;
import com.cudx.cloud.auth.service.AuthSessionPolicyService.UpdateSessionPolicyCommand;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.Import;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 认证中心真实 PostgreSQL 18 集成测试：
 * 验证 {@link MyBatisRegisteredClientRepository} 的停用客户端过滤与 upsert 持久化，
 * 以及 {@link MyBatisAuthorizationConsentService} 的复合主键精确删除（绝不误删其他用户或其他客户端授权）。
 */
@ExtendWith(AuthPostgresEnvAvailableCondition.class)
@Import({MyBatisRegisteredClientRepository.class, MyBatisAuthorizationConsentService.class, AuthSessionPolicyService.class})
@SpringBootTest(
        classes = AuthPgTestApplication.class,
        properties = {
                "cudx.oauth2.default-web-client-id=tc_oauth2_client_it_policy",
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class AuthCenterPostgresIntegrationTest {

    private static final String TEST_CLIENT_PREFIX = "tc_oauth2_client_it_";
    private static final String TEST_PRINCIPAL_PREFIX = "tc_oauth2_user_it_";

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    private static final String POLICY_CLIENT = TEST_CLIENT_PREFIX + "policy";

    @Autowired
    private AuthSessionPolicyService policyService;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MyBatisRegisteredClientRepository clientRepository;

    @Autowired
    private MyBatisAuthorizationConsentService consentService;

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
                        .withDatabaseName("cudx_auth_pg_it")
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
                CREATE SCHEMA IF NOT EXISTS auth_center;

                CREATE TABLE IF NOT EXISTS auth_center.oauth2_registered_client (
                    id                            UUID          PRIMARY KEY DEFAULT uuidv7(),
                    client_id                     VARCHAR(100)  NOT NULL,
                    client_id_issued_at           TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
                    client_secret                 VARCHAR(200),
                    client_secret_expires_at      TIMESTAMPTZ,
                    client_name                   VARCHAR(200)  NOT NULL,
                    client_authentication_methods VARCHAR(1000) NOT NULL,
                    authorization_grant_types     VARCHAR(1000) NOT NULL,
                    redirect_uris                 VARCHAR(2000),
                    post_logout_redirect_uris     VARCHAR(2000),
                    scopes                        VARCHAR(1000) NOT NULL,
                    access_token_ttl_seconds      INTEGER       NOT NULL DEFAULT 7200,
                    refresh_token_ttl_seconds     INTEGER       NOT NULL DEFAULT 43200,
                    login_captcha_mode            VARCHAR(16)   NOT NULL DEFAULT 'ALWAYS',
                    login_captcha_fail_threshold  INTEGER       NOT NULL DEFAULT 3,
                    require_proof_key             BOOLEAN       NOT NULL DEFAULT FALSE,
                    require_authorization_consent BOOLEAN       NOT NULL DEFAULT FALSE,
                    enabled                       BOOLEAN       NOT NULL DEFAULT TRUE,
                    created_at                    TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
                    updated_at                    TIMESTAMPTZ   NOT NULL DEFAULT NOW()
                );

                ALTER TABLE auth_center.oauth2_registered_client
                    ADD COLUMN IF NOT EXISTS login_captcha_mode VARCHAR(16) NOT NULL DEFAULT 'ALWAYS',
                    ADD COLUMN IF NOT EXISTS login_captcha_fail_threshold INTEGER NOT NULL DEFAULT 3;

                CREATE UNIQUE INDEX IF NOT EXISTS uk_oauth2_registered_client_id
                    ON auth_center.oauth2_registered_client (client_id);

                CREATE TABLE IF NOT EXISTS auth_center.oauth2_authorization_consent (
                    id                   UUID          PRIMARY KEY DEFAULT uuidv7(),
                    registered_client_id VARCHAR(100)  NOT NULL,
                    principal_name       VARCHAR(200)  NOT NULL,
                    authorities          VARCHAR(1000) NOT NULL,
                    created_at           TIMESTAMPTZ   NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_oauth2_consent_client_principal
                    ON auth_center.oauth2_authorization_consent (registered_client_id, principal_name);
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化认证中心测试表结构失败", ex);
        }
    }

    @BeforeEach
    void setUp() {
        cleanTestData();
        assertTrue(AopUtils.isAopProxy(policyService));
        assertTrue(AopUtils.isAopProxy(clientRepository));
        assertTrue(AopUtils.isAopProxy(consentService));
    }

    @AfterEach
    void tearDown() {
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：注册客户端支持 upsert 持久化，且 enabled=false 停用后 findByClientId/findById 均不可查出")
    void registeredClient_upsertAndDisabledClientFiltering() {
        UUID id = UuidV7Util.nextId();
        String clientId = TEST_CLIENT_PREFIX + id.toString().substring(0, 8);
        RegisteredClient client = RegisteredClient.withId(id.toString())
                .clientId(clientId)
                .clientIdIssuedAt(Instant.now())
                .clientSecret("{noop}secret-v1")
                .clientName("IT Client v1")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("read")
                .build();

        clientRepository.save(client);
        RegisteredClient loaded = clientRepository.findByClientId(clientId);
        assertNotNull(loaded);
        assertEquals("IT Client v1", loaded.getClientName());

        // upsert 更新
        RegisteredClient updated = RegisteredClient.from(loaded)
                .clientName("IT Client v2")
                .scope("write")
                .build();
        clientRepository.save(updated);
        RegisteredClient reloaded = clientRepository.findById(id.toString());
        assertNotNull(reloaded);
        assertEquals("IT Client v2", reloaded.getClientName());
        assertTrue(reloaded.getScopes().contains("write"));

        // 停用客户端后必须被严格过滤
        jdbcTemplate.update("UPDATE auth_center.oauth2_registered_client SET enabled = FALSE WHERE id = ?", id);
        assertNull(clientRepository.findByClientId(clientId), "停用客户端绝不能通过 findByClientId 返回");
        assertNull(clientRepository.findById(id.toString()), "停用客户端绝不能通过 findById 返回");
    }

    @Test
    @DisplayName("真实 DB：授权同意记录按 (registeredClientId, principalName) 复合主键精确删除，绝不误删他人或其他客户端记录")
    void authorizationConsent_removeIsStrictlyScopedToClientAndPrincipalPair() {
        String client1 = TEST_CLIENT_PREFIX + "c1";
        String client2 = TEST_CLIENT_PREFIX + "c2";
        String alice = TEST_PRINCIPAL_PREFIX + "alice";
        String bob = TEST_PRINCIPAL_PREFIX + "bob";

        OAuth2AuthorizationConsent c1Alice = OAuth2AuthorizationConsent.withId(client1, alice)
                .authority(new SimpleGrantedAuthority("SCOPE_openid"))
                .build();
        OAuth2AuthorizationConsent c1Bob = OAuth2AuthorizationConsent.withId(client1, bob)
                .authority(new SimpleGrantedAuthority("SCOPE_profile"))
                .build();
        OAuth2AuthorizationConsent c2Alice = OAuth2AuthorizationConsent.withId(client2, alice)
                .authority(new SimpleGrantedAuthority("SCOPE_email"))
                .build();

        consentService.save(c1Alice);
        consentService.save(c1Bob);
        consentService.save(c2Alice);

        // 仅删除 (client1, alice)
        consentService.remove(c1Alice);

        assertNull(consentService.findById(client1, alice), "目标 (client1, alice) 必须已删除");
        assertNotNull(consentService.findById(client1, bob), "同客户端其他用户 (client1, bob) 绝不能被误删");
        assertNotNull(consentService.findById(client2, alice), "同用户其他客户端 (client2, alice) 绝不能被误删");
    }

    private void cleanTestData() {
        jdbcTemplate.update(
                "DELETE FROM auth_center.oauth2_authorization_consent WHERE registered_client_id LIKE ? OR principal_name LIKE ?",
                TEST_CLIENT_PREFIX + "%", TEST_PRINCIPAL_PREFIX + "%"
        );
        jdbcTemplate.update(
                "DELETE FROM auth_center.oauth2_registered_client WHERE client_id LIKE ?",
                TEST_CLIENT_PREFIX + "%"
        );
    }

    /** 建立带有非默认权限及空回调地址的策略测试客户端。 */
    private void preparePolicyClient() {
        clientRepository.save(RegisteredClient.withId(UuidV7Util.nextId().toString())
                .clientId(POLICY_CLIENT)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("read")
                .build());
        jdbcTemplate.update("""
                UPDATE auth_center.oauth2_registered_client
                SET redirect_uris = NULL, scopes = 'read, write' WHERE client_id = ?
                """, POLICY_CLIENT);
    }

    /** 修改会话策略不得改写回调地址或授权范围。 */
    @Test
    void policyOnlyChangesLifetimes() {
        preparePolicyClient();
        policyService.updatePolicy(new UpdateSessionPolicyCommand(600L, 7200L));
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM auth_center.oauth2_registered_client
                WHERE client_id = ? AND redirect_uris IS NULL AND scopes = 'read, write'
                """, Integer.class, POLICY_CLIENT));
    }

    /**
     * 校验边界、回退值和两种令牌有效期之间的约束，并从数据库回读。
     *
     * @param access 访问秒数
     * @param refresh 刷新秒数
     * @param expectedAccess 预期访问秒数
     * @param expectedRefresh 预期刷新秒数
     */
    @ParameterizedTest
    @CsvSource({
            "1, 1, 300, 3600",
            "300, 3600, 300, 3600",
            "86400, 2592000, 86400, 2592000",
            "9223372036854775807, 2592001, 86400, 2592000",
            "9000, 4000, 9000, 9000",
            "0, -1, 7200, 43200",
            "86400, , 86400, 86400",
            ", 10000, 7200, 10000"
    })
    void policyRoundTrip(Long access, Long refresh, long expectedAccess, long expectedRefresh) {
        preparePolicyClient();
        var expected = new SessionPolicySnapshot(POLICY_CLIENT, expectedAccess, expectedRefresh);
        assertEquals(expected, policyService.updatePolicy(new UpdateSessionPolicyCommand(access, refresh)));
        assertEquals(expected, policyService.getPolicy());
    }

    /** 缺失及停用客户端均不得读取、写入或被策略更新重新启用。 */
    @Test
    void policyRequiresEnabledClient() {
        assertEquals(404, assertThrows(BusinessException.class, policyService::getPolicy).getHttpStatus());
        assertThrows(BusinessException.class, () -> policyService.updatePolicy(null));
        preparePolicyClient();
        jdbcTemplate.update("UPDATE auth_center.oauth2_registered_client SET enabled = FALSE WHERE client_id = ?",
                POLICY_CLIENT);
        assertThrows(BusinessException.class, policyService::getPolicy);
        assertThrows(BusinessException.class, () -> policyService.updatePolicy(null));
        assertNull(clientRepository.findByClientId(POLICY_CLIENT));
    }

    /** 外层事务失败后，令牌有效期一并回滚，保留原生效策略。 */
    @Test
    void policyRollsBackOnFailure() {
        preparePolicyClient();
        var initial = policyService.updatePolicy(new UpdateSessionPolicyCommand(600L, 7200L));
        assertThrows(IllegalStateException.class, () -> transactions.executeWithoutResult(status -> {
            assertEquals(new SessionPolicySnapshot(POLICY_CLIENT, 7200, 43200), policyService.updatePolicy(null));
            throw new IllegalStateException("模拟策略更新后事务失败");
        }));
        assertEquals(initial, policyService.getPolicy());
    }
}
