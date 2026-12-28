package com.cudx.cloud.retrieval.pg;

import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 知识检索服务真实 PostgreSQL 18 集成测试：
 * 1. 验证 {@link KnowledgeBaseEntity} 的 JSONB 配置字段真实读写；
 * 2. 验证 {@link KnowledgeBaseMapper#selectKnowledgeBasesWithStats(String)} 严格按租户隔离，
 *    且 JSONB 列显式转文本不泄漏 {@code PGobject}。
 */
@ExtendWith(RetrievalPostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = RetrievalPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class RetrievalPostgresIntegrationTest {

    private static final String TENANT_A = "tc_ret_pg_a";
    private static final String TENANT_B = "tc_ret_pg_b";

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private KnowledgeBaseMapper knowledgeBaseMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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
                        .withDatabaseName("cudx_ret_pg_it")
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
                CREATE SCHEMA IF NOT EXISTS retrieval;

                CREATE TABLE IF NOT EXISTS retrieval.knowledge_base (
                    id                 UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id          VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id             UUID,
                    user_id            VARCHAR(64)  NOT NULL DEFAULT 'default_user',
                    name               VARCHAR(128) NOT NULL,
                    description        TEXT         NOT NULL DEFAULT '',
                    embedding_model_id UUID,
                    rerank_model_id    UUID,
                    embedding_dim      INT,
                    visibility_scope   VARCHAR(32)  NOT NULL DEFAULT 'ORG',
                    chunk_strategy     VARCHAR(32)  NOT NULL DEFAULT 'RECURSIVE',
                    chunk_delimiter    VARCHAR(64)  NOT NULL DEFAULT '',
                    chunk_size         INT          NOT NULL DEFAULT 800,
                    chunk_overlap      INT          NOT NULL DEFAULT 120,
                    ingestion_config   JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    retrieval_config   JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS retrieval.document_file (
                    id             UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id      VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id         UUID,
                    user_id        VARCHAR(64)  NOT NULL DEFAULT 'default_user',
                    kb_id          UUID,
                    session_id     UUID,
                    file_name      VARCHAR(256) NOT NULL,
                    file_type      VARCHAR(64)  NOT NULL DEFAULT 'txt',
                    file_size      BIGINT       NOT NULL DEFAULT 0,
                    file_object_id UUID,
                    storage_path   VARCHAR(512) NOT NULL DEFAULT '',
                    content_hash   VARCHAR(128) NOT NULL DEFAULT '',
                    parse_status   VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
                    chunk_count    INT          NOT NULL DEFAULT 0,
                    error_message  TEXT,
                    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS retrieval.document_chunk (
                    id              UUID        PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id       VARCHAR(64) NOT NULL DEFAULT 'default',
                    org_id          UUID,
                    kb_id           UUID,
                    doc_id          UUID        NOT NULL,
                    session_id      UUID,
                    parent_chunk_id UUID,
                    chunk_type      VARCHAR(16) NOT NULL DEFAULT 'STANDARD',
                    chunk_index     INT         NOT NULL,
                    content         TEXT        NOT NULL,
                    index_content   TEXT,
                    metadata        JSONB       NOT NULL DEFAULT '{}'::jsonb,
                    embedding_dim   INT,
                    token_count     INT         NOT NULL DEFAULT 0,
                    content_tsv     TSVECTOR,
                    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
                );
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化知识检索测试表结构失败", ex);
        }
    }

    @BeforeEach
    void setUp() {
        cleanTestData();
    }

    @AfterEach
    void tearDown() {
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：selectKnowledgeBasesWithStats 严格按租户隔离，JSONB 配置返回纯文本无 PGobject 泄漏")
    void selectKnowledgeBasesWithStats_isolatesTenantsAndAvoidsPgObjectLeak() {
        UUID kbA = insertKb(TENANT_A, "租户A知识库", "{\"parseMode\":\"STANDARD\"}", "{\"topK\":8}");
        insertKb(TENANT_B, "租户B知识库", "{\"parseMode\":\"VISION\"}", "{\"topK\":5}");

        List<Map<String, Object>> statsA = knowledgeBaseMapper.selectKnowledgeBasesWithStats(TENANT_A);
        assertEquals(1, statsA.size());
        Map<String, Object> rowA = statsA.get(0);
        assertEquals(kbA, rowA.get("id"));
        assertEquals("租户A知识库", rowA.get("name"));

        Object ingestion = rowA.get("ingestion_config");
        Object retrieval = rowA.get("retrieval_config");
        assertInstanceOf(String.class, ingestion, "JSONB 列必须显式 ::text 转为 String，严禁透出 PGobject");
        assertInstanceOf(String.class, retrieval, "JSONB 列必须显式 ::text 转为 String，严禁透出 PGobject");
        assertTrue(((String) ingestion).contains("STANDARD"));
        assertTrue(((String) retrieval).contains("8"));
        assertEquals(0L, ((Number) rowA.get("doc_count")).longValue());
        assertEquals(0L, ((Number) rowA.get("total_chunks")).longValue());
    }

    private UUID insertKb(String tenantId, String name, String ingestionConfig, String retrievalConfig) {
        UUID id = UuidV7Util.nextId();
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(id);
        kb.setTenantId(tenantId);
        kb.setOrgId(UuidV7Util.nextId());
        kb.setUserId("u-owner");
        kb.setName(name);
        kb.setDescription("IT desc");
        kb.setVisibilityScope("ORG");
        kb.setChunkStrategy("RECURSIVE");
        kb.setChunkSize(512);
        kb.setChunkOverlap(64);
        kb.setIngestionConfig(ingestionConfig);
        kb.setRetrievalConfig(retrievalConfig);
        kb.setCreatedAt(OffsetDateTime.now());
        kb.setUpdatedAt(OffsetDateTime.now());
        knowledgeBaseMapper.insert(kb);
        return id;
    }

    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM retrieval.document_chunk WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM retrieval.document_file WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM retrieval.knowledge_base WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
    }
}
