package com.cudx.agent.retrieval.rag;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.agent.common.dto.CitationItem;
import com.cudx.agent.retrieval.rag.entity.DocumentFileEntity;
import com.cudx.agent.retrieval.rag.entity.KnowledgeBaseEntity;
import com.cudx.agent.retrieval.rag.mapper.DocumentFileMapper;
import com.cudx.agent.retrieval.rag.mapper.KnowledgeBaseMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * 知识库管理与 Hybrid RAG 混合检索服务。
 * <p>
 * 提供知识库 CRUD、文档上传解析切片入库（支持全局知识库与会话临时附件），
 * 以及基于 PostgreSQL {@code pgvector} 余弦相似度 + {@code tsvector} / {@code pg_trgm} 关键词检索的
 * <b>RRF（Reciprocal Rank Fusion）</b>混合排序召回。
 */
@Service
public class KnowledgeBaseService {

    private static final double RRF_K = 60.0;

    private final JdbcTemplate jdbcTemplate;
    private final KnowledgeBaseMapper kbMapper;
    private final DocumentFileMapper docMapper;
    private final DocumentParsingService parsingService;
    private final EmbeddingClient embeddingClient;

    public KnowledgeBaseService(JdbcTemplate jdbcTemplate,
                                KnowledgeBaseMapper kbMapper,
                                DocumentFileMapper docMapper,
                                DocumentParsingService parsingService,
                                EmbeddingClient embeddingClient) {
        this.jdbcTemplate = jdbcTemplate;
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.parsingService = parsingService;
        this.embeddingClient = embeddingClient;
    }

    /** 查询所有知识库及其文档/切片统计 */
    public List<Map<String, Object>> listKnowledgeBases() {
        return jdbcTemplate.queryForList("""
                SELECT kb.id, kb.name, kb.description, kb.chunk_size, kb.chunk_overlap, kb.created_at, kb.updated_at,
                       (SELECT COUNT(*) FROM retrieval.document_file d WHERE d.kb_id = kb.id) AS doc_count,
                       (SELECT COALESCE(SUM(d.chunk_count), 0) FROM retrieval.document_file d WHERE d.kb_id = kb.id) AS total_chunks
                FROM retrieval.knowledge_base kb
                ORDER BY kb.created_at DESC
                """);
    }

    /** 新建知识库 */
    public UUID createKnowledgeBase(String name, String description, Integer chunkSize, Integer chunkOverlap) {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        KnowledgeBaseEntity entity = new KnowledgeBaseEntity();
        entity.setId(id);
        entity.setTenantId("default");
        entity.setUserId("default_user");
        entity.setName(name);
        entity.setDescription(description != null ? description : "");
        entity.setChunkSize(chunkSize != null && chunkSize >= 200 ? chunkSize : 800);
        entity.setChunkOverlap(chunkOverlap != null && chunkOverlap >= 0 ? chunkOverlap : 120);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        kbMapper.insert(entity);
        return id;
    }

    /** 删除知识库（关联文档与切片级联删除） */
    public void deleteKnowledgeBase(UUID kbId) {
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

    /** 查询指定文档的切片预览列表 */
    public List<Map<String, Object>> listChunks(UUID docId) {
        return jdbcTemplate.queryForList("""
                SELECT id, chunk_index, content, (embedding IS NOT NULL) AS has_embedding, created_at
                FROM retrieval.document_chunk
                WHERE doc_id = ?
                ORDER BY chunk_index ASC
                LIMIT 100
                """, docId);
    }

    /** 删除指定文档及其全部切片 */
    public void deleteDocument(UUID docId) {
        docMapper.deleteById(docId);
    }

    /**
     * 上传并同步解析、切片、向量化一篇文档（支持归属全局知识库或单次会话临时附件）。
     *
     * @param file      上传文件
     * @param kbId      目标知识库 ID（临时附件可为空）
     * @param sessionId 关联会话 ID（全局知识库文档可为空）
     * @return 文档解析结果摘要（含 docId、fileName、chunkCount、parseStatus）
     */
    public Map<String, Object> uploadAndIndexDocument(MultipartFile file, UUID kbId, UUID sessionId) {
        String fileName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "untitled.txt";
        String fileType = extractExtension(fileName);
        UUID docId = UUID.randomUUID();
        int chunkSize = 800;
        int chunkOverlap = 120;

        if (kbId != null) {
            KnowledgeBaseEntity kb = kbMapper.selectById(kbId);
            if (kb != null) {
                if (kb.getChunkSize() != null) chunkSize = kb.getChunkSize();
                if (kb.getChunkOverlap() != null) chunkOverlap = kb.getChunkOverlap();
            }
        }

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
            byte[] bytes = file.getBytes();
            String hash = sha256Hex(bytes);
            String fullText = parsingService.extractText(fileName, bytes);
            List<String> chunks = parsingService.chunkText(fullText, chunkSize, chunkOverlap);

            int embeddedCount = 0;
            for (int i = 0; i < chunks.size(); i++) {
                String chunkContent = chunks.get(i);
                String vecLiteral = embeddingClient.embedToPgVectorLiteral(chunkContent);
                if (vecLiteral != null) {
                    embeddedCount++;
                }
                jdbcTemplate.update("""
                        INSERT INTO retrieval.document_chunk (id, kb_id, doc_id, session_id, chunk_index, content, embedding, content_tsv)
                        VALUES (?, ?, ?, ?, ?, ?, CAST(? AS vector), to_tsvector('simple', ?))
                        """, UUID.randomUUID(), kbId, docId, sessionId, i, chunkContent, vecLiteral, chunkContent);
            }

            docMapper.update(null, new LambdaUpdateWrapper<DocumentFileEntity>()
                    .eq(DocumentFileEntity::getId, docId)
                    .set(DocumentFileEntity::getContentHash, hash)
                    .set(DocumentFileEntity::getParseStatus, "READY")
                    .set(DocumentFileEntity::getChunkCount, chunks.size())
                    .set(DocumentFileEntity::getUpdatedAt, OffsetDateTime.now()));

            return Map.of(
                    "id", docId,
                    "fileName", fileName,
                    "chunkCount", chunks.size(),
                    "embeddedCount", embeddedCount,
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
     * 执行 Hybrid RAG 混合检索（pgvector 语义召回 + tsvector/pg_trgm 关键词召回 + RRF 融合排序）。
     *
     * @param query     检索问句
     * @param kbIds     限定知识库 ID 列表（为空且无 docIds/sessionId 时检索全部全局知识库）
     * @param docIds    限定文档 ID 列表（如会话临时附件）
     * @param sessionId 限定会话 ID（可选）
     * @param topK      返回最大条数（默认 5）
     * @return 融合排序后的引用列表
     */
    public List<CitationItem> hybridSearch(String query, List<UUID> kbIds, List<UUID> docIds, UUID sessionId, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        int limit = Math.max(1, Math.min(topK, 20));
        int candidateLimit = limit * 3;

        // 构建动态范围过滤条件（支持按知识库、文档列表或会话附件联合召回）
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

        Map<String, CandidateChunk> merged = new LinkedHashMap<>();

        // 1. 向量语义召回（pgvector 余弦距离）
        String queryVec = embeddingClient.embedToPgVectorLiteral(query);
        if (queryVec != null) {
            List<Object> vecParams = new ArrayList<>();
            vecParams.add(queryVec);
            vecParams.addAll(scopeParams);
            vecParams.add(queryVec);
            vecParams.add(candidateLimit);

            String vecSql = """
                    SELECT c.id::text AS chunk_id, d.file_name, c.chunk_index, c.content,
                           (1 - (c.embedding <=> CAST(? AS vector))) AS vec_score
                    FROM retrieval.document_chunk c
                    JOIN retrieval.document_file d ON c.doc_id = d.id
                    """ + scopeWhere + """
                    AND c.embedding IS NOT NULL
                    ORDER BY c.embedding <=> CAST(? AS vector) ASC
                    LIMIT ?
                    """;
            List<Map<String, Object>> vecRows = jdbcTemplate.queryForList(vecSql, vecParams.toArray());
            for (int rank = 0; rank < vecRows.size(); rank++) {
                Map<String, Object> r = vecRows.get(rank);
                String id = String.valueOf(r.get("chunk_id"));
                CandidateChunk cand = merged.computeIfAbsent(id, k -> new CandidateChunk(
                        id,
                        String.valueOf(r.get("file_name")),
                        ((Number) r.get("chunk_index")).intValue(),
                        String.valueOf(r.get("content"))
                ));
                cand.rrfScore += 1.0 / (RRF_K + rank + 1);
            }
        }

        // 2. 关键词 + 三元组（pg_trgm）全文召回，兼容中英文精准词匹配
        List<Object> kwParams = new ArrayList<>();
        kwParams.add(query);
        kwParams.add(query);
        kwParams.addAll(scopeParams);
        kwParams.add(query);
        kwParams.add("%" + query + "%");
        kwParams.add(query);
        kwParams.add(candidateLimit);

        String kwSql = """
                SELECT c.id::text AS chunk_id, d.file_name, c.chunk_index, c.content,
                       (ts_rank_cd(c.content_tsv, plainto_tsquery('simple', ?)) + similarity(c.content, ?)) AS kw_score
                FROM retrieval.document_chunk c
                JOIN retrieval.document_file d ON c.doc_id = d.id
                """ + scopeWhere + """
                AND (c.content_tsv @@ plainto_tsquery('simple', ?) OR c.content ILIKE ? OR similarity(c.content, ?) > 0.05)
                ORDER BY kw_score DESC
                LIMIT ?
                """;
        List<Map<String, Object>> kwRows = jdbcTemplate.queryForList(kwSql, kwParams.toArray());
        for (int rank = 0; rank < kwRows.size(); rank++) {
            Map<String, Object> r = kwRows.get(rank);
            String id = String.valueOf(r.get("chunk_id"));
            CandidateChunk cand = merged.computeIfAbsent(id, k -> new CandidateChunk(
                    id,
                    String.valueOf(r.get("file_name")),
                    ((Number) r.get("chunk_index")).intValue(),
                    String.valueOf(r.get("content"))
            ));
            cand.rrfScore += 1.0 / (RRF_K + rank + 1);
        }

        // 3. 按 RRF 综合分降序截断并封装 CitationItem
        return merged.values().stream()
                .sorted(Comparator.comparingDouble((CandidateChunk c) -> c.rrfScore).reversed())
                .limit(limit)
                .map(c -> new CitationItem(
                        c.id,
                        "DOC",
                        c.fileName + " #" + (c.chunkIndex + 1),
                        c.fileName,
                        c.content.length() > 500 ? c.content.substring(0, 500) + "..." : c.content,
                        Math.round(c.rrfScore * 10000.0) / 10000.0
                ))
                .toList();
    }

    private String extractExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return (dot >= 0 && dot < fileName.length() - 1) ? fileName.substring(dot + 1).toLowerCase() : "txt";
    }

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

    private static final class CandidateChunk {
        final String id;
        final String fileName;
        final int chunkIndex;
        final String content;
        double rrfScore = 0.0;

        CandidateChunk(String id, String fileName, int chunkIndex, String content) {
            this.id = id;
            this.fileName = fileName;
            this.chunkIndex = chunkIndex;
            this.content = content;
        }
    }
}
