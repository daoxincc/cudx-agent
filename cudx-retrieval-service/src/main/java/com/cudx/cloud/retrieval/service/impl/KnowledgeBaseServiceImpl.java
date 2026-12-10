package com.cudx.cloud.retrieval.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.dto.CitationItem;
import com.cudx.cloud.retrieval.client.EmbeddingClient;
import com.cudx.cloud.retrieval.client.RerankClient;
import com.cudx.cloud.retrieval.dto.UploadDocumentRequest;
import com.cudx.cloud.retrieval.entity.DocumentFileEntity;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.mapper.DocumentFileMapper;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.service.DocumentParsingService;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 知识库管理与 Hybrid RAG 混合检索服务。
 * <p>
 * 核心能力：
 * <ul>
 *     <li>支持 4 种可切换分块方案（{@code RECURSIVE} / {@code MARKDOWN} / {@code PARAGRAPH} / {@code FIXED}）；</li>
 *     <li>入库采用批量向量化（Batch Embed）加速；</li>
 *     <li>检索采用虚拟线程并行执行 <b>pgvector 语义召回 + tsvector/pg_trgm 关键词召回</b>，
 *         并对 RRF 融合得分执行 {@code 0~1} 归一化，可选接入本地/云端 <b>Reranker 精排</b>。</li>
 * </ul>
 */
@Slf4j
@Service
public class KnowledgeBaseServiceImpl implements KnowledgeBaseService {

    private static final double RRF_K = 60.0;
    private final ExecutorService virtualExecutor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("cudx-rag-worker-", 0).factory()
    );

    /**
     * 容器销毁时关闭虚拟线程执行器，释放并行检索资源。
     */
    @PreDestroy
    public void shutdownExecutor() {
        virtualExecutor.shutdown();
    }

    private final JdbcTemplate jdbcTemplate;
    private final KnowledgeBaseMapper kbMapper;
    private final DocumentFileMapper docMapper;
    private final DocumentParsingService parsingService;
    private final EmbeddingClient embeddingClient;
    private final RerankClient rerankClient;
    private final ObjectMapper objectMapper;

    /**
     * 构造知识库管理与 Hybrid RAG 混合检索服务。
     *
     * @param jdbcTemplate    JDBC 模板
     * @param kbMapper        知识库 Mapper
     * @param docMapper       文档原件 Mapper
     * @param parsingService  文档解析与切块服务
     * @param embeddingClient 文本向量化客户端
     * @param rerankClient    检索精排客户端
     * @param objectMapper    JSON 序列化工具
     */
    public KnowledgeBaseServiceImpl(JdbcTemplate jdbcTemplate,
                                KnowledgeBaseMapper kbMapper,
                                DocumentFileMapper docMapper,
                                DocumentParsingService parsingService,
                                EmbeddingClient embeddingClient,
                                RerankClient rerankClient,
                                ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.parsingService = parsingService;
        this.embeddingClient = embeddingClient;
        this.rerankClient = rerankClient;
        this.objectMapper = objectMapper;
    }

    /** 查询所有知识库及其切块策略、文档/切片统计 */
    public List<Map<String, Object>> listKnowledgeBases() {
        return jdbcTemplate.queryForList("""
                SELECT kb.id, kb.name, kb.description, kb.chunk_strategy, kb.chunk_delimiter,
                       kb.chunk_size, kb.chunk_overlap, kb.created_at, kb.updated_at,
                       (SELECT COUNT(*) FROM retrieval.document_file d WHERE d.kb_id = kb.id) AS doc_count,
                       (SELECT COALESCE(SUM(d.chunk_count), 0) FROM retrieval.document_file d WHERE d.kb_id = kb.id) AS total_chunks
                FROM retrieval.knowledge_base kb
                ORDER BY kb.created_at DESC
                """);
    }

    /** 新建知识库（支持指定分块策略、块大小、重叠长度与自定义分隔符） */
    @Override
    public UUID createKnowledgeBase(CreateKbCommand cmd) {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        KnowledgeBaseEntity entity = new KnowledgeBaseEntity();
        BeanUtil.copyProperties(cmd, entity, CopyOptions.create().setIgnoreNullValue(true));
        entity.setId(id);
        entity.setTenantId("default");
        entity.setUserId("default_user");
        entity.setDescription(cmd.description() != null ? cmd.description() : "");
        entity.setChunkStrategy(normalizeStrategy(cmd.chunkStrategy()));
        entity.setChunkDelimiter(cmd.chunkDelimiter() != null ? cmd.chunkDelimiter() : "");
        entity.setChunkSize(cmd.chunkSize() != null && cmd.chunkSize() >= 150 ? cmd.chunkSize() : 800);
        entity.setChunkOverlap(cmd.chunkOverlap() != null && cmd.chunkOverlap() >= 0 ? cmd.chunkOverlap() : 120);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        kbMapper.insert(entity);
        return id;
    }

    /** 更新知识库切块策略与参数 */
    @Override
    public void updateKnowledgeBaseConfig(UUID kbId, UpdateKbConfigCommand cmd) {
        LambdaUpdateWrapper<KnowledgeBaseEntity> uw = new LambdaUpdateWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getId, kbId)
                .set(KnowledgeBaseEntity::getUpdatedAt, OffsetDateTime.now());
        if (cmd.chunkStrategy() != null) uw.set(KnowledgeBaseEntity::getChunkStrategy, normalizeStrategy(cmd.chunkStrategy()));
        if (cmd.chunkDelimiter() != null) uw.set(KnowledgeBaseEntity::getChunkDelimiter, cmd.chunkDelimiter());
        if (cmd.chunkSize() != null && cmd.chunkSize() >= 150) uw.set(KnowledgeBaseEntity::getChunkSize, cmd.chunkSize());
        if (cmd.chunkOverlap() != null && cmd.chunkOverlap() >= 0) uw.set(KnowledgeBaseEntity::getChunkOverlap, cmd.chunkOverlap());
        kbMapper.update(null, uw);
    }

    /** 删除知识库，并在应用层事务内级联清理关联切片与文档 */
    @Transactional(rollbackFor = Exception.class)
    public void deleteKnowledgeBase(UUID kbId) {
        jdbcTemplate.update("DELETE FROM retrieval.document_chunk WHERE kb_id = ?", kbId);
        docMapper.delete(new LambdaQueryWrapper<DocumentFileEntity>().eq(DocumentFileEntity::getKbId, kbId));
        kbMapper.deleteById(kbId);
    }

    /** 查询指定知识库下的文档列表 */
    public List<Map<String, Object>> listDocuments(UUID kbId) {
        return jdbcTemplate.queryForList("""
                SELECT id, kb_id, session_id, file_name, file_type, file_size, parse_status, chunk_count, error_message, created_at
                FROM retrieval.document_file
                WHERE kb_id = ?
                ORDER BY created_at DESC
                """, kbId);
    }

    /** 查询指定文档的完整切片列表（含字符数、向量化状态及父子分块元信息） */
    public List<Map<String, Object>> listChunks(UUID docId) {
        return jdbcTemplate.queryForList("""
                SELECT id, chunk_index, content, char_length(content) AS char_count,
                       (embedding IS NOT NULL) AS has_embedding,
                       COALESCE(metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                       (metadata->>'parentIndex')::int AS parent_index,
                       metadata->>'parentContent' AS parent_content,
                       created_at
                FROM retrieval.document_chunk
                WHERE doc_id = ?
                ORDER BY chunk_index ASC
                LIMIT 500
                """, docId);
    }

    /** 删除指定文档，并在应用层事务内级联清理其全部切片 */
    @Transactional(rollbackFor = Exception.class)
    public void deleteDocument(UUID docId) {
        jdbcTemplate.update("DELETE FROM retrieval.document_chunk WHERE doc_id = ?", docId);
        docMapper.deleteById(docId);
    }

    /**
     * 上传并同步解析、按策略切片、批量向量化一篇文档。
     */
    @Override
    public Map<String, Object> uploadAndIndexDocument(MultipartFile file, UploadDocumentRequest req) {
        UploadDocumentRequest opt = req != null ? req : new UploadDocumentRequest();
        UUID kbId = opt.getKbId();
        UUID sessionId = opt.getSessionId();
        String overrideStrategy = opt.getChunkStrategy();
        Integer overrideChunkSize = opt.getChunkSize();
        Integer overrideChunkOverlap = opt.getChunkOverlap();
        String overrideDelimiter = opt.getChunkDelimiter();
        String fileName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "untitled.txt";
        String fileType = extractExtension(fileName);
        UUID docId = UUID.randomUUID();

        String strategy = "md".equals(fileType) || "markdown".equals(fileType) ? "MARKDOWN" : "RECURSIVE";
        String delimiter = "";
        int chunkSize = 800;
        int chunkOverlap = 120;

        if (kbId != null) {
            KnowledgeBaseEntity kb = kbMapper.selectById(kbId);
            if (kb != null) {
                if (kb.getChunkStrategy() != null && !kb.getChunkStrategy().isBlank()) strategy = kb.getChunkStrategy();
                if (kb.getChunkDelimiter() != null) delimiter = kb.getChunkDelimiter();
                if (kb.getChunkSize() != null) chunkSize = kb.getChunkSize();
                if (kb.getChunkOverlap() != null) chunkOverlap = kb.getChunkOverlap();
            }
        }
        // 支持单次上传覆盖分块配置
        if (overrideStrategy != null && !overrideStrategy.isBlank()) strategy = normalizeStrategy(overrideStrategy);
        if (overrideDelimiter != null) delimiter = overrideDelimiter;
        if (overrideChunkSize != null && overrideChunkSize >= 150) chunkSize = overrideChunkSize;
        if (overrideChunkOverlap != null && overrideChunkOverlap >= 0) chunkOverlap = overrideChunkOverlap;

        OffsetDateTime now = OffsetDateTime.now();
        DocumentFileEntity docEntity = new DocumentFileEntity();
        docEntity.setId(docId);
        docEntity.setKbId(kbId);
        docEntity.setSessionId(sessionId);
        docEntity.setFileName(fileName);
        docEntity.setFileType(fileType);
        docEntity.setFileSize(file.getSize());
        docEntity.setStoragePath("");
        docEntity.setContentHash("");
        docEntity.setParseStatus("PARSING");
        docEntity.setChunkCount(0);
        docEntity.setCreatedAt(now);
        docEntity.setUpdatedAt(now);
        docMapper.insert(docEntity);

        try {
            long startMs = System.currentTimeMillis();
            byte[] bytes = file.getBytes();
            String hash = sha256Hex(bytes);
            String fullText = parsingService.extractText(fileName, bytes);

            int totalChunkCount;
            int embeddedCount = 0;

            if ("PARENT_CHILD".equals(strategy)) {
                // 父子分块：仅对小粒度子块做向量化与全文建索，同时在 metadata 中保存所属父块全文
                List<DocumentParsingService.ParentChildChunk> pcChunks =
                        parsingService.chunkParentChild(fullText, chunkSize, chunkOverlap);
                List<String> childTexts = pcChunks.stream().map(DocumentParsingService.ParentChildChunk::childContent).toList();
                List<String> vectors = embeddingClient.embedBatchToPgVectorLiterals(childTexts);
                totalChunkCount = pcChunks.size();

                for (int i = 0; i < pcChunks.size(); i++) {
                    DocumentParsingService.ParentChildChunk pc = pcChunks.get(i);
                    String vecLiteral = i < vectors.size() ? vectors.get(i) : null;
                    if (vecLiteral != null) {
                        embeddedCount++;
                    }
                    String metaJson = objectMapper.writeValueAsString(Map.of(
                            "chunkMode", "PARENT_CHILD",
                            "parentIndex", pc.parentIndex(),
                            "parentContent", pc.parentContent()
                    ));
                    jdbcTemplate.update("""
                            INSERT INTO retrieval.document_chunk
                                (id, kb_id, doc_id, session_id, chunk_index, content, metadata, embedding, content_tsv)
                            VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS vector), to_tsvector('simple', ?))
                            """, UUID.randomUUID(), kbId, docId, sessionId, i, pc.childContent(), metaJson, vecLiteral, pc.childContent());
                }
            } else {
                List<String> chunks = parsingService.chunkText(
                        new DocumentParsingService.ChunkRequest(fullText, strategy, chunkSize, chunkOverlap, delimiter));
                List<String> vectors = embeddingClient.embedBatchToPgVectorLiterals(chunks);
                totalChunkCount = chunks.size();

                for (int i = 0; i < chunks.size(); i++) {
                    String chunkContent = chunks.get(i);
                    String vecLiteral = i < vectors.size() ? vectors.get(i) : null;
                    if (vecLiteral != null) {
                        embeddedCount++;
                    }
                    jdbcTemplate.update("""
                            INSERT INTO retrieval.document_chunk
                                (id, kb_id, doc_id, session_id, chunk_index, content, embedding, content_tsv)
                            VALUES (?, ?, ?, ?, ?, ?, CAST(? AS vector), to_tsvector('simple', ?))
                            """, UUID.randomUUID(), kbId, docId, sessionId, i, chunkContent, vecLiteral, chunkContent);
                }
            }

            docMapper.update(null, new LambdaUpdateWrapper<DocumentFileEntity>()
                    .eq(DocumentFileEntity::getId, docId)
                    .set(DocumentFileEntity::getContentHash, hash)
                    .set(DocumentFileEntity::getParseStatus, "READY")
                    .set(DocumentFileEntity::getChunkCount, totalChunkCount)
                    .set(DocumentFileEntity::getUpdatedAt, OffsetDateTime.now()));

            long elapsedMs = System.currentTimeMillis() - startMs;
            log.info("Indexed document '{}' using strategy={} (size={}, overlap={}): {} chunks ({} embedded) in {}ms",
                    fileName, strategy, chunkSize, chunkOverlap, totalChunkCount, embeddedCount, elapsedMs);

            return Map.of(
                    "id", docId,
                    "fileName", fileName,
                    "chunkStrategy", strategy,
                    "chunkCount", totalChunkCount,
                    "embeddedCount", embeddedCount,
                    "elapsedMs", elapsedMs,
                    "parseStatus", "READY"
            );
        } catch (Exception ex) {
            String err = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            docMapper.update(null, new LambdaUpdateWrapper<DocumentFileEntity>()
                    .eq(DocumentFileEntity::getId, docId)
                    .set(DocumentFileEntity::getParseStatus, "FAILED")
                    .set(DocumentFileEntity::getErrorMessage, err)
                    .set(DocumentFileEntity::getUpdatedAt, OffsetDateTime.now()));
            throw new IllegalStateException("文档解析失败: " + err, ex);
        }
    }

    /**
     * 面向 Agent 工具调用的精简混合检索方法（返回标准 {@link CitationItem} 列表）。
     */
    @Override
    @SuppressWarnings("unchecked")
    public List<CitationItem> hybridSearch(HybridSearchQuery req) {
        Map<String, Object> detailed = hybridSearchDetailed(req);
        List<Map<String, Object>> items = (List<Map<String, Object>>) detailed.getOrDefault("items", List.of());
        return items.stream()
                .map(m -> new CitationItem(
                        String.valueOf(m.get("id")),
                        "DOC",
                        String.valueOf(m.get("title")),
                        String.valueOf(m.get("urlOrFileName")),
                        String.valueOf(m.get("snippet")),
                        ((Number) m.get("score")).doubleValue()
                ))
                .toList();
    }

    /**
     * 执行带完整分项得分与阶段耗时的 Hybrid RAG 混合检索（支持可选 Rerank 精排）。
     */
    @Override
    public Map<String, Object> hybridSearchDetailed(HybridSearchQuery req) {
        String query = req.query();
        List<UUID> kbIds = req.kbIds();
        List<UUID> docIds = req.docIds();
        UUID sessionId = req.sessionId();
        int topK = req.topK();
        boolean enableRerank = req.enableRerank();
        String rerankUrl = req.rerankUrl();
        long totalStart = System.currentTimeMillis();
        if (query == null || query.isBlank()) {
            return Map.of("items", List.of(), "metrics", Map.of("totalMs", 0L));
        }
        int limit = Math.max(1, Math.min(topK, 20));
        int candidateLimit = Math.max(limit * 3, 12);

        StringBuilder scopeWhere = new StringBuilder(" WHERE 1=1 ");
        List<Object> scopeParams = new ArrayList<>();
        List<String> orClauses = new ArrayList<>();
        if (kbIds != null && !kbIds.isEmpty()) {
            String placeholders = String.join(",", Collections.nCopies(kbIds.size(), "?"));
            orClauses.add("c.kb_id IN (" + placeholders + ")");
            scopeParams.addAll(kbIds);
        }
        if (docIds != null && !docIds.isEmpty()) {
            String placeholders = String.join(",", Collections.nCopies(docIds.size(), "?"));
            orClauses.add("c.doc_id IN (" + placeholders + ")");
            scopeParams.addAll(docIds);
        }
        if (sessionId != null) {
            orClauses.add("c.session_id = ?");
            scopeParams.add(sessionId);
        }
        if (!orClauses.isEmpty()) {
            scopeWhere.append(" AND (").append(String.join(" OR ", orClauses)).append(") ");
        }
        String finalScopeWhere = scopeWhere.toString();

        // 1. 并行执行：向量路（先算 Embedding 再查 pgvector）与关键词路（tsvector + trigram）
        final long[] embedMs = {0L};
        final long[] vectorMs = {0L};
        final long[] keywordMs = {0L};

        CompletableFuture<List<Map<String, Object>>> vecFuture = CompletableFuture.supplyAsync(() -> {
            long t0 = System.currentTimeMillis();
            String queryVec = embeddingClient.embedToPgVectorLiteral(query);
            embedMs[0] = System.currentTimeMillis() - t0;
            if (queryVec == null) {
                return List.of();
            }
            long t1 = System.currentTimeMillis();
            List<Object> vecParams = new ArrayList<>();
            vecParams.add(queryVec);
            vecParams.addAll(scopeParams);
            vecParams.add(queryVec);
            vecParams.add(candidateLimit);
            String vecSql = """
                    SELECT c.id::text AS chunk_id, d.id::text AS doc_id, d.file_name, c.chunk_index, c.content,
                           COALESCE(c.metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                           (c.metadata->>'parentIndex')::int AS parent_index,
                           c.metadata->>'parentContent' AS parent_content,
                           (1 - (c.embedding <=> CAST(? AS vector))) AS vec_score
                    FROM retrieval.document_chunk c
                    JOIN retrieval.document_file d ON c.doc_id = d.id
                    """ + finalScopeWhere + """
                    AND c.embedding IS NOT NULL
                    ORDER BY c.embedding <=> CAST(? AS vector) ASC
                    LIMIT ?
                    """;
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(vecSql, vecParams.toArray());
            vectorMs[0] = System.currentTimeMillis() - t1;
            return rows;
        }, virtualExecutor);

        CompletableFuture<List<Map<String, Object>>> kwFuture = CompletableFuture.supplyAsync(() -> {
            long t0 = System.currentTimeMillis();
            List<Object> kwParams = new ArrayList<>();
            kwParams.add(query);
            kwParams.add(query);
            kwParams.addAll(scopeParams);
            kwParams.add(query);
            kwParams.add("%" + query + "%");
            kwParams.add(candidateLimit);
            // 优先使用 GIN 索引友好的 tsvector + ILIKE，避免对长切片全表计算 trigram similarity 拖慢查询
            String kwSql = """
                    SELECT c.id::text AS chunk_id, d.id::text AS doc_id, d.file_name, c.chunk_index, c.content,
                           COALESCE(c.metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                           (c.metadata->>'parentIndex')::int AS parent_index,
                           c.metadata->>'parentContent' AS parent_content,
                           (ts_rank_cd(c.content_tsv, plainto_tsquery('simple', ?)) + word_similarity(?, c.content)) AS kw_score
                    FROM retrieval.document_chunk c
                    JOIN retrieval.document_file d ON c.doc_id = d.id
                    """ + finalScopeWhere + """
                    AND (c.content_tsv @@ plainto_tsquery('simple', ?) OR c.content ILIKE ?)
                    ORDER BY kw_score DESC
                    LIMIT ?
                    """;
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(kwSql, kwParams.toArray());
            keywordMs[0] = System.currentTimeMillis() - t0;
            return rows;
        }, virtualExecutor);

        List<Map<String, Object>> vecRows = vecFuture.join();
        List<Map<String, Object>> kwRows = kwFuture.join();

        Map<String, CandidateChunk> merged = new LinkedHashMap<>();
        for (int rank = 0; rank < vecRows.size(); rank++) {
            Map<String, Object> r = vecRows.get(rank);
            String id = String.valueOf(r.get("chunk_id"));
            CandidateChunk cand = merged.computeIfAbsent(id, k -> buildCandidate(id, r));
            cand.vectorScore = r.get("vec_score") instanceof Number n ? Math.max(0.0, n.doubleValue()) : 0.0;
            cand.rawRrfScore += 1.0 / (RRF_K + rank + 1);
        }
        for (int rank = 0; rank < kwRows.size(); rank++) {
            Map<String, Object> r = kwRows.get(rank);
            String id = String.valueOf(r.get("chunk_id"));
            CandidateChunk cand = merged.computeIfAbsent(id, k -> buildCandidate(id, r));
            cand.keywordScore = r.get("kw_score") instanceof Number n ? Math.max(0.0, n.doubleValue()) : 0.0;
            cand.rawRrfScore += 1.0 / (RRF_K + rank + 1);
        }

        // 2. 归一化 RRF 得分（0~1），并对父子分块按 (docId, parentIndex) 去重（保留得分最高的子块及其完整父块）
        double maxTheoreticalRrf = (!vecRows.isEmpty() && !kwRows.isEmpty())
                ? (2.0 / (RRF_K + 1.0))
                : (1.0 / (RRF_K + 1.0));
        List<CandidateChunk> rawCandidates = new ArrayList<>(merged.values());
        for (CandidateChunk c : rawCandidates) {
            c.normalizedRrf = Math.min(1.0, c.rawRrfScore / maxTheoreticalRrf);
            c.finalScore = c.normalizedRrf;
        }
        rawCandidates.sort(Comparator.comparingDouble((CandidateChunk c) -> c.finalScore).reversed());

        // 父块去重：避免同一父块下多个子块同时命中时重复返回大段相同上下文
        Map<String, CandidateChunk> dedupByParent = new LinkedHashMap<>();
        for (CandidateChunk c : rawCandidates) {
            String dedupKey = ("PARENT_CHILD".equals(c.chunkMode) && c.parentIndex != null)
                    ? c.docId + "#P" + c.parentIndex
                    : c.id;
            dedupByParent.putIfAbsent(dedupKey, c);
        }
        List<CandidateChunk> candidates = new ArrayList<>(dedupByParent.values());

        // 3. 可选 Rerank 精排（对 Top 候选二次语义重排；服务不可达时优雅降级并告知原因）
        long rerankMs = 0L;
        boolean rerankApplied = false;
        String rerankMessage = "";
        if (enableRerank && !candidates.isEmpty()) {
            long t0 = System.currentTimeMillis();
            List<CandidateChunk> rerankPool = candidates.subList(0, Math.min(candidates.size(), candidateLimit));
            try {
                List<String> docs = rerankPool.stream().map(CandidateChunk::effectiveContent).toList();
                Map<Integer, Double> scores = rerankClient.rerank(query, docs, rerankUrl);
                if (!scores.isEmpty()) {
                    for (int i = 0; i < rerankPool.size(); i++) {
                        Double rs = scores.get(i);
                        if (rs != null) {
                            rerankPool.get(i).rerankScore = rs;
                            rerankPool.get(i).finalScore = rs;
                        }
                    }
                    rerankPool.sort(Comparator.comparingDouble((CandidateChunk c) -> c.finalScore).reversed());
                    candidates = rerankPool;
                    rerankApplied = true;
                    rerankMessage = "Rerank 精排已生效";
                } else {
                    rerankMessage = "Rerank 未返回有效分值，已回退 RRF 排序";
                }
            } catch (Exception ex) {
                log.warn("Rerank failed, falling back to Hybrid RRF: {}", ex.getMessage());
                rerankMessage = "Rerank 服务不可达（已自动降级为 RRF 混合排序）: " + ex.getMessage();
            }
            rerankMs = System.currentTimeMillis() - t0;
        }

        List<Map<String, Object>> resultItems = candidates.stream()
                .limit(limit)
                .map(c -> {
                    String effective = c.effectiveContent();
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", c.id);
                    item.put("docId", c.docId);
                    item.put("sourceType", "DOC");
                    item.put("title", "PARENT_CHILD".equals(c.chunkMode) && c.parentIndex != null
                            ? c.fileName + " · 父块 #" + (c.parentIndex + 1)
                            : c.fileName + " #" + (c.chunkIndex + 1));
                    item.put("urlOrFileName", c.fileName);
                    item.put("chunkIndex", c.chunkIndex);
                    item.put("chunkMode", c.chunkMode);
                    item.put("parentIndex", c.parentIndex);
                    item.put("matchedChildContent", "PARENT_CHILD".equals(c.chunkMode) ? c.content : null);
                    item.put("charCount", effective.length());
                    item.put("snippet", effective.length() > 360 ? effective.substring(0, 360) + "..." : effective);
                    item.put("fullContent", effective);
                    item.put("score", round4(c.finalScore));
                    item.put("rrfScore", round4(c.normalizedRrf));
                    item.put("vectorScore", round4(c.vectorScore));
                    item.put("keywordScore", round4(c.keywordScore));
                    item.put("rerankScore", c.rerankScore != null ? round4(c.rerankScore) : null);
                    return item;
                })
                .toList();

        long totalMs = System.currentTimeMillis() - totalStart;
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("totalMs", totalMs);
        metrics.put("embedMs", embedMs[0]);
        metrics.put("vectorMs", vectorMs[0]);
        metrics.put("keywordMs", keywordMs[0]);
        metrics.put("rerankMs", rerankMs);
        metrics.put("rerankApplied", rerankApplied);
        metrics.put("rerankMessage", rerankMessage);

        return Map.of("items", resultItems, "metrics", metrics);
    }

    /**
     * 规范化切块策略名称，未识别或为空时回退为 {@code RECURSIVE}。
     *
     * @param strategy 原始切块策略字符串
     * @return 标准化的大写策略编码
     */
    private String normalizeStrategy(String strategy) {
        if (strategy == null || strategy.isBlank()) return "RECURSIVE";
        return switch (strategy.trim().toUpperCase(Locale.ROOT)) {
            case "PARENT_CHILD", "MARKDOWN", "PARAGRAPH", "FIXED" -> strategy.trim().toUpperCase(Locale.ROOT);
            default -> "RECURSIVE";
        };
    }

    /**
     * 将数据库查询行映射为检索候选切片对象。
     *
     * @param id 切片 ID
     * @param r  数据库查询结果行
     * @return 候选切片对象
     */
    private CandidateChunk buildCandidate(String id, Map<String, Object> r) {
        Integer parentIndex = r.get("parent_index") instanceof Number n ? n.intValue() : null;
        String parentContent = r.get("parent_content") != null ? String.valueOf(r.get("parent_content")) : null;
        String chunkMode = r.get("chunk_mode") != null ? String.valueOf(r.get("chunk_mode")) : "STANDARD";
        return new CandidateChunk(
                id,
                String.valueOf(r.get("doc_id")),
                String.valueOf(r.get("file_name")),
                ((Number) r.get("chunk_index")).intValue(),
                String.valueOf(r.get("content")),
                chunkMode,
                parentIndex,
                parentContent
        );
    }

    /**
     * 将浮点得分四舍五入保留 4 位小数。
     *
     * @param v 原始得分
     * @return 保留 4 位小数后的数值
     */
    private double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    /**
     * 提取文件名的小写扩展名，无扩展名时默认返回 {@code txt}。
     *
     * @param fileName 原始文件名
     * @return 小写文件扩展名
     */
    private String extractExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return (dot >= 0 && dot < fileName.length() - 1) ? fileName.substring(dot + 1).toLowerCase() : "txt";
    }

    /**
     * 计算字节数组的 SHA-256 十六进制摘要字符串。
     *
     * @param bytes 原始字节数组
     * @return 小写十六进制摘要；计算异常时返回空字符串
     */
    private String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 混合检索融合与精排阶段的内部候选切片模型。
     */
    private static final class CandidateChunk {
        final String id;
        final String docId;
        final String fileName;
        final int chunkIndex;
        final String content;
        final String chunkMode;
        final Integer parentIndex;
        final String parentContent;
        double vectorScore = 0.0;
        double keywordScore = 0.0;
        double rawRrfScore = 0.0;
        double normalizedRrf = 0.0;
        Double rerankScore = null;
        double finalScore = 0.0;

        /**
         * 构造候选切片对象。
         *
         * @param id            切片 ID
         * @param docId         所属文档 ID
         * @param fileName      文档原始文件名
         * @param chunkIndex    切片序号
         * @param content       切片正文内容
         * @param chunkMode     切片模式（STANDARD / PARENT_CHILD）
         * @param parentIndex   父切片序号（仅父子分块模式有值）
         * @param parentContent 父切片正文内容（仅父子分块模式有值）
         */
        CandidateChunk(String id, String docId, String fileName, int chunkIndex, String content,
                       String chunkMode, Integer parentIndex, String parentContent) {
            this.id = id;
            this.docId = docId;
            this.fileName = fileName;
            this.chunkIndex = chunkIndex;
            this.content = content;
            this.chunkMode = chunkMode;
            this.parentIndex = parentIndex;
            this.parentContent = parentContent;
        }

        /** 父子分块模式下返回完整父块上下文，其余模式返回切片正文 */
        String effectiveContent() {
            return ("PARENT_CHILD".equals(chunkMode) && parentContent != null && !parentContent.isBlank())
                    ? parentContent
                    : content;
        }
    }
}
