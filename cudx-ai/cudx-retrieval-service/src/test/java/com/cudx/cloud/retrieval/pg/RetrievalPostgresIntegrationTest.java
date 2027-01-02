package com.cudx.cloud.retrieval.pg;

import com.cudx.cloud.api.file.client.FileBizRelationClient;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.retrieval.client.EmbeddingClient;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.retriever.PgVectorRetriever;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.mapper.DocumentChunkMapper;
import com.cudx.cloud.retrieval.mapper.DocumentFileMapper;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.pipeline.IngestionPipeline;
import com.cudx.cloud.retrieval.pipeline.RetrievalPipeline;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import com.cudx.cloud.retrieval.service.impl.KnowledgeBaseServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.awaitility.Awaitility.await;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 知识检索服务真实 PostgreSQL 18 集成测试：
 * 1. 验证 {@link KnowledgeBaseEntity} 的 JSONB 配置字段真实读写；
 * 2. 验证 {@link KnowledgeBaseMapper#selectKnowledgeBasesWithStats(String)} 严格按租户隔离，
 *    且 JSONB 列显式转文本不泄漏 {@code PGobject}。
 */
@ExtendWith(RetrievalPostgresEnvAvailableCondition.class)
@Import(KnowledgeBaseServiceImpl.class)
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
    private KnowledgeBaseService knowledgeBaseService;

    @MockitoBean
    private IngestionPipeline ingestionPipeline;

    @MockitoBean
    private RetrievalPipeline retrievalPipeline;

    @MockitoBean
    private FileBizRelationClient fileBizRelationClient;

    @Autowired
    private DocumentChunkMapper chunkMapper;

    @Autowired
    private DocumentFileMapper documentMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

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
        assertTrue(AopUtils.isAopProxy(knowledgeBaseService));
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

    /** 即使其他租户的文档误关联本库，统计仍只包含本租户文档。 */
    @Test
    void statsExcludeMismatchedDocuments() {
        UUID kbId = insertKb(TENANT_A, "统计隔离", "{}", "{}");
        jdbcTemplate.update("""
                INSERT INTO retrieval.document_file (tenant_id, kb_id, file_name, chunk_count)
                VALUES (?, ?, 'own.txt', 3), (?, ?, 'other.txt', 8)
                """, TENANT_A, kbId, TENANT_B, kbId);
        assertEquals(List.of("own.txt"), documentMapper.selectDocumentsByKbId(TENANT_A, kbId)
                .stream().map(row -> row.get("file_name")).toList());
        Map<String, Object> stats = knowledgeBaseMapper.selectKnowledgeBasesWithStats(TENANT_A).getFirst();
        assertEquals(1L, ((Number) stats.get("doc_count")).longValue());
        assertEquals(3L, ((Number) stats.get("total_chunks")).longValue());
    }

    /** 同一关联编号下只读取和删除本租户切片，父块也必须来自同一租户和文档。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void chunkReadsAndDeletesStayWithinTenant() {
        // 精简测试表仅用于判空，事务回滚时还原列结构，无需安装向量扩展。
        jdbcTemplate.execute("ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS embedding REAL[]");
        UUID kbId = UuidV7Util.nextId();
        UUID docId = UuidV7Util.nextId();
        UUID otherParent = UuidV7Util.nextId();
        jdbcTemplate.update("""
                INSERT INTO retrieval.document_chunk
                    (id, tenant_id, kb_id, doc_id, chunk_index, content, parent_chunk_id)
                VALUES (?, ?, ?, ?, 0, 'other', NULL), (?, ?, ?, ?, 1, 'own', ?)
                """, otherParent, TENANT_B, kbId, docId, UuidV7Util.nextId(), TENANT_A, kbId, docId, otherParent);
        List<Map<String, Object>> rows = chunkMapper.selectChunksByDocId(TENANT_A, docId);
        assertEquals(1, rows.size());
        assertEquals("own", rows.getFirst().get("content"));
        assertNull(rows.getFirst().get("parent_content"));

        chunkMapper.deleteByDocId(TENANT_A, docId);
        assertTrue(chunkMapper.selectChunksByDocId(TENANT_A, docId).isEmpty());
        jdbcTemplate.update("""
                INSERT INTO retrieval.document_chunk (tenant_id, kb_id, doc_id, chunk_index, content)
                VALUES (?, ?, ?, 2, 'new')
                """, TENANT_A, kbId, docId);
        chunkMapper.deleteByKbId(TENANT_A, kbId);
        assertTrue(chunkMapper.selectChunksByDocId(TENANT_A, docId).isEmpty());
        assertEquals("other", chunkMapper.selectChunksByDocId(TENANT_B, docId).getFirst().get("content"));
    }

    /**
     * 使用真实距离计算验证异维切片和同维旧模型切片都不会干扰召回。
     *
     * @param switchBinding 是否切换至新的显式模型
     */
    @ParameterizedTest
    @CsvSource({"false", "true"})
    void vectorSearchExcludesIncompatibleChunks(boolean switchBinding) {
        assumeTrue(Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'vector')", Boolean.class)));
        jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
        jdbcTemplate.execute("ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS embedding_model_id UUID");
        jdbcTemplate.execute("ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS embedding vector");
        UUID kbId = insertKb(TENANT_A, "mixed", "{}", "{}");
        UUID model = switchBinding ? UuidV7Util.nextId() : null;
        UUID docId = UuidV7Util.nextId();
        UUID hit = UuidV7Util.nextId();
        jdbcTemplate.update("""
                INSERT INTO retrieval.document_file (id, tenant_id, kb_id, file_name)
                VALUES (?, ?, ?, 'mixed.txt')
                """, docId, TENANT_A, kbId);
        jdbcTemplate.update("""
                INSERT INTO retrieval.document_chunk
                    (id, tenant_id, kb_id, doc_id, chunk_index, content, embedding_dim, embedding)
                VALUES (?, ?, ?, ?, 0, 'old', ?, CAST(? AS vector))
                """, UuidV7Util.nextId(), TENANT_A, kbId, docId, switchBinding ? 3 : 2,
                switchBinding ? "[1,0,0]" : "[1,0]");
        if (switchBinding) {
            switchModel(kbId, model);
        }
        chunkMapper.insertChunk(new DocumentChunkMapper.ChunkInsertParam(
                hit, TENANT_A, null, kbId, docId, null, null, ChunkType.STANDARD.name(), 1,
                "current", "current", "current", "{}", "[1,0,0]", 3, model, 1));
        var client = mock(EmbeddingClient.class);
        when(client.embedQueryWithDimension("query", model, TENANT_A))
                .thenReturn(new EmbeddingClient.QueryEmbeddingResult("[1,0,0]", 3));
        var user = new UserContext("u-owner", "owner", TENANT_A, Set.of(), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of());
        var ctx = new RetrievalContext(user, "query", List.of(kbId), List.of(), null, Map.of(),
                Map.of(kbId, knowledgeBaseMapper.selectById(kbId)), KbRetrievalConfig.defaults(),
                5, 10, false, null, null);
        var retriever = new PgVectorRetriever(client, chunkMapper);
        try {
            var chunks = retriever.retrieve(ctx).chunks();
            assertEquals(1, chunks.size());
            assertEquals(hit.toString(), chunks.getFirst().getChunkId());
            assertEquals(1.0, chunks.getFirst().getVectorScore(), 1e-6);
        } finally {
            retriever.shutdown();
        }
    }

    /** 模拟两个任务读取同一快照后依次完成，以及任务执行期间切换模型。 */
    @Test
    void dimensionBackfillRejectsStaleSnapshots() {
        UUID kbId = insertKb(TENANT_A, "维度回填", "{}", "{}");
        var initial = new KnowledgeBaseMapper.EmbeddingSnapshot(null, null);
        assertEquals(0, knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_B, kbId, initial, 32));
        assertEquals(1, knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_A, kbId, initial, 768));
        assertEquals(0, knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_A, kbId, initial, 512));
        UUID model = UuidV7Util.nextId();
        jdbcTemplate.update("UPDATE retrieval.knowledge_base SET embedding_model_id = ? WHERE id = ?", model, kbId);
        var previous = new KnowledgeBaseMapper.EmbeddingSnapshot(null, 768);
        assertEquals(0, knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_A, kbId, previous, 256));
        assertEquals(768, knowledgeBaseMapper.selectById(kbId).getEmbeddingDim());
        var current = new KnowledgeBaseMapper.EmbeddingSnapshot(model, 768);
        assertEquals(1, knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_A, kbId, current, 1024));
        assertEquals(1024, knowledgeBaseMapper.selectById(kbId).getEmbeddingDim());
    }

    /**
     * 在两个独立连接上制造真实行锁等待，验证解锁后按最新已提交配置判定回填资格。
     *
     * @param changeModel 首个事务是否切换模型
     * @param rollback 首个事务是否回滚
     * @throws Exception 等待并发写入失败时抛出
     */
    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void concurrentBackfillRechecksConfigurationAfterLock(boolean changeModel, boolean rollback) throws Exception {
        UUID kbId = insertKb(TENANT_A, "并发回填", "{}", "{}");
        UUID newModel = UuidV7Util.nextId();
        var snapshot = new KnowledgeBaseMapper.EmbeddingSnapshot(null, null);
        var waiterPid = new CompletableFuture<Integer>();
        try (var executor = UserContextHolder.wrapExecutor(Executors.newVirtualThreadPerTaskExecutor())) {
            var pending = transactionTemplate.execute(first -> {
                if (changeModel) {
                    switchModel(kbId, newModel);
                } else {
                    assertEquals(1, knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_A, kbId, snapshot, 768));
                }

                var update = executor.submit(() -> transactionTemplate.execute(second -> {
                    jdbcTemplate.execute("SET LOCAL lock_timeout = '15s'");
                    waiterPid.complete(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    return knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_A, kbId, snapshot, 512);
                }));
                // 直接确认第二个连接被当前事务阻塞，避免以线程启动顺序推断锁竞争。
                await().pollInSameThread().atMost(Duration.ofSeconds(8)).until(() ->
                        waiterPid.isDone() && Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                                "SELECT pg_backend_pid() = ANY(pg_blocking_pids(?))", Boolean.class, waiterPid.join())));
                if (rollback) {
                    first.setRollbackOnly();
                }
                return update;
            });
            assertEquals(rollback ? 1 : 0, pending.get(10, TimeUnit.SECONDS));
        }
        KnowledgeBaseEntity stored = knowledgeBaseMapper.selectById(kbId);
        assertEquals(changeModel && !rollback ? newModel : null, stored.getEmbeddingModelId());
        if (changeModel && !rollback) {
            assertNull(stored.getEmbeddingDim());
        } else {
            assertEquals(rollback ? 512 : 768, stored.getEmbeddingDim());
        }
    }

    /** 切换模型须清空旧维度，重复保存相同模型时保留已经探测的维度。 */
    @Test
    void modelChangeInvalidatesOnlyPreviousDimension() {
        UUID kbId = insertKb(TENANT_A, "切换模型", "{}", "{}");
        UUID modelId = UuidV7Util.nextId();
        var initial = new KnowledgeBaseMapper.EmbeddingSnapshot(null, null);
        assertEquals(1, knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_A, kbId, initial, 768));
        switchModel(kbId, modelId);
        KnowledgeBaseEntity changed = knowledgeBaseMapper.selectById(kbId);
        assertEquals(modelId, changed.getEmbeddingModelId());
        assertNull(changed.getEmbeddingDim());
        assertEquals(0, knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_A, kbId, initial, 768));
        var current = new KnowledgeBaseMapper.EmbeddingSnapshot(modelId, null);
        assertEquals(1, knowledgeBaseMapper.backfillEmbeddingDimension(TENANT_A, kbId, current, 512));
        switchModel(kbId, modelId);
        assertEquals(512, knowledgeBaseMapper.selectById(kbId).getEmbeddingDim());
    }

    /**
     * 由知识库所属组织的创建人通过配置服务更新向量模型。
     *
     * @param kbId 知识库标识
     * @param modelId 目标模型标识
     */
    private void switchModel(UUID kbId, UUID modelId) {
        String orgId = knowledgeBaseMapper.selectById(kbId).getOrgId().toString();
        var owner = new UserContext("u-owner", "owner", TENANT_A, Set.of(), Set.of(), false,
                orgId, null, DataScopeType.SELF, Set.of(orgId));
        var command = new KnowledgeBaseService.UpdateKbConfigCommand(
                modelId, null, null, null, null, null, null, null);
        UserContextHolder.runWith(owner, () -> {
            knowledgeBaseService.updateKnowledgeBaseConfig(kbId, command);
            return null;
        });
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
