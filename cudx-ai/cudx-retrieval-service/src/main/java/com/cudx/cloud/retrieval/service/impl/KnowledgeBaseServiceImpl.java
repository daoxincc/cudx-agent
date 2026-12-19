package com.cudx.cloud.retrieval.service.impl;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import cn.hutool.core.bean.copier.CopyOptions;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.file.client.FileBizRelationClient;
import com.cudx.cloud.api.file.dto.FileBizBindRequest;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.common.enums.VisibilityScope;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.retrieval.client.EmbeddingClient;
import com.cudx.cloud.retrieval.client.RerankClient;
import com.cudx.cloud.retrieval.dto.UploadDocumentRequest;
import com.cudx.cloud.retrieval.entity.DocumentFileEntity;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.DocumentParseStatus;
import com.cudx.cloud.retrieval.mapper.DocumentChunkMapper;
import com.cudx.cloud.retrieval.mapper.DocumentFileMapper;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.service.DocumentParsingService;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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

    private final KnowledgeBaseMapper kbMapper;
    private final DocumentFileMapper docMapper;
    private final DocumentChunkMapper chunkMapper;
    private final DocumentParsingService parsingService;
    private final EmbeddingClient embeddingClient;
    private final RerankClient rerankClient;
    private final FileBizRelationClient fileBizRelationClient;
    private final ObjectMapper objectMapper;

    /**
     * 构造知识库管理与 Hybrid RAG 混合检索服务。
     *
     * @param kbMapper              知识库 Mapper
     * @param docMapper             文档原件 Mapper
     * @param chunkMapper           文档切片 Mapper
     * @param parsingService        文档解析与切块服务
     * @param embeddingClient       文本向量化客户端
     * @param rerankClient          检索精排客户端
     * @param fileBizRelationClient 文件业务关联客户端
     * @param objectMapper          JSON 序列化工具
     */
    public KnowledgeBaseServiceImpl(KnowledgeBaseMapper kbMapper,
                                    DocumentFileMapper docMapper,
                                    DocumentChunkMapper chunkMapper,
                                    DocumentParsingService parsingService,
                                    EmbeddingClient embeddingClient,
                                    RerankClient rerankClient,
                                    FileBizRelationClient fileBizRelationClient,
                                    ObjectMapper objectMapper) {
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.chunkMapper = chunkMapper;
        this.parsingService = parsingService;
        this.embeddingClient = embeddingClient;
        this.rerankClient = rerankClient;
        this.fileBizRelationClient = fileBizRelationClient;
        this.objectMapper = objectMapper;
    }

    /** 查询当前租户与激活组织数据权限范围内的全部知识库及其文档/切片统计 */
    @Override
    public List<Map<String, Object>> listKnowledgeBases() {
        UserContext ctx = requireUser();
        List<Map<String, Object>> all = kbMapper.selectKnowledgeBasesWithStats(ctx.tenantId());
        if (ctx.canAccessAllOrgs()) {
            return all;
        }
        Set<UUID> allowedOrgs = ctx.allowedOrgUuids();
        UUID activeOrg = ctx.activeOrgUuid();
        DataScopeType scope = ctx.effectiveDataScope();
        return all.stream().filter(row -> {
            Object rawOrg = row.get("org_id");
            UUID rowOrg = rawOrg instanceof UUID u ? u : (rawOrg != null ? UUID.fromString(rawOrg.toString()) : null);
            String rowUser = row.get("user_id") != null ? row.get("user_id").toString() : null;
            if (scope == DataScopeType.SELF) {
                boolean sameUser = ctx.userId().equals(rowUser);
                boolean sameOrg = rowOrg == null || rowOrg.equals(activeOrg);
                return sameUser && sameOrg;
            }
            return rowOrg == null || allowedOrgs.contains(rowOrg);
        }).toList();
    }

    /** 新建知识库（支持指定向量/精排模型、分块策略与参数，并自动归属当前租户与激活组织） */
    @Override
    @DataChangeAudit("新建知识库")
    public UUID createKnowledgeBase(CreateKbCommand cmd) {
        UserContext ctx = requireUser();
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        KnowledgeBaseEntity entity = new KnowledgeBaseEntity();
        CudxBeanUtil.copyProperties(cmd, entity, CopyOptions.create().setIgnoreNullValue(true));
        entity.setId(id);
        entity.setTenantId(ctx.tenantId());
        entity.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        entity.setUserId(ctx.userId());
        entity.setDescription(cmd.description() != null ? cmd.description() : "");
        entity.setEmbeddingModelId(cmd.embeddingModelId());
        entity.setRerankModelId(cmd.rerankModelId());
        entity.setVisibilityScope(VisibilityScope.ORG.name());
        entity.setChunkStrategy(normalizeStrategy(cmd.chunkStrategy()));
        entity.setChunkDelimiter(cmd.chunkDelimiter() != null ? cmd.chunkDelimiter() : "");
        entity.setChunkSize(cmd.chunkSize() != null && cmd.chunkSize() >= 150 ? cmd.chunkSize() : 800);
        entity.setChunkOverlap(cmd.chunkOverlap() != null && cmd.chunkOverlap() >= 0 ? cmd.chunkOverlap() : 120);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        kbMapper.insert(entity);
        return id;
    }

    /** 更新知识库切块策略与模型参数 */
    @Override
    @DataChangeAudit(value = "更新知识库配置", snapshot = true)
    public void updateKnowledgeBaseConfig(UUID kbId, UpdateKbConfigCommand cmd) {
        UserContext ctx = requireUser();
        requireAccessibleKb(kbId, ctx);
        LambdaUpdateWrapper<KnowledgeBaseEntity> uw = new LambdaUpdateWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getId, kbId)
                .eq(KnowledgeBaseEntity::getTenantId, ctx.tenantId())
                .set(KnowledgeBaseEntity::getUpdatedAt, OffsetDateTime.now());
        if (cmd.embeddingModelId() != null) uw.set(KnowledgeBaseEntity::getEmbeddingModelId, cmd.embeddingModelId());
        if (cmd.rerankModelId() != null) uw.set(KnowledgeBaseEntity::getRerankModelId, cmd.rerankModelId());
        if (cmd.chunkStrategy() != null) uw.set(KnowledgeBaseEntity::getChunkStrategy, normalizeStrategy(cmd.chunkStrategy()));
        if (cmd.chunkDelimiter() != null) uw.set(KnowledgeBaseEntity::getChunkDelimiter, cmd.chunkDelimiter());
        if (cmd.chunkSize() != null && cmd.chunkSize() >= 150) uw.set(KnowledgeBaseEntity::getChunkSize, cmd.chunkSize());
        if (cmd.chunkOverlap() != null && cmd.chunkOverlap() >= 0) uw.set(KnowledgeBaseEntity::getChunkOverlap, cmd.chunkOverlap());
        kbMapper.update(null, uw);
    }

    /** 删除知识库，并在应用层事务内级联清理关联切片与文档 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除知识库", snapshot = true)
    public void deleteKnowledgeBase(UUID kbId) {
        UserContext ctx = requireUser();
        requireAccessibleKb(kbId, ctx);
        chunkMapper.deleteByKbId(kbId);
        docMapper.delete(new LambdaQueryWrapper<DocumentFileEntity>()
                .eq(DocumentFileEntity::getKbId, kbId)
                .eq(DocumentFileEntity::getTenantId, ctx.tenantId()));
        kbMapper.delete(new LambdaQueryWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getId, kbId)
                .eq(KnowledgeBaseEntity::getTenantId, ctx.tenantId()));
    }

    /** 查询指定知识库下的文档列表（强校验租户与组织数据权限） */
    @Override
    public List<Map<String, Object>> listDocuments(UUID kbId) {
        UserContext ctx = requireUser();
        requireAccessibleKb(kbId, ctx);
        return docMapper.selectDocumentsByKbId(kbId);
    }

    /** 查询指定文档的完整切片列表（强校验文档归属的知识库或会话权限） */
    @Override
    public List<Map<String, Object>> listChunks(UUID docId) {
        UserContext ctx = requireUser();
        requireAccessibleDoc(docId, ctx);
        return chunkMapper.selectChunksByDocId(docId);
    }

    /** 删除指定文档，并在应用层事务内级联清理其全部切片（强校验文档权限） */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除知识库文档", snapshot = true)
    public void deleteDocument(UUID docId) {
        UserContext ctx = requireUser();
        requireAccessibleDoc(docId, ctx);
        chunkMapper.deleteByDocId(docId);
        docMapper.delete(new LambdaQueryWrapper<DocumentFileEntity>()
                .eq(DocumentFileEntity::getId, docId)
                .eq(DocumentFileEntity::getTenantId, ctx.tenantId()));
    }

    /**
     * 文档解析与建索任务上下文（用于同步/异步管线解耦）。
     */
    private record ParseIndexContext(
            UserContext userContext,
            UUID docId,
            UUID kbId,
            UUID sessionId,
            UUID ownerOrgId,
            UUID embeddingModelId,
            String fileName,
            byte[] bytes,
            String strategy,
            String delimiter,
            int chunkSize,
            int chunkOverlap
    ) {}

    /**
     * 上传并解析、按策略切片、动态批量向量化一篇文档（知识库上传默认异步建索，会话附件默认同步建索）。
     */
    @Override
    public Map<String, Object> uploadAndIndexDocument(MultipartFile file, UploadDocumentRequest req) {
        UserContext ctx = requireUser();
        UploadDocumentRequest opt = req != null ? req : new UploadDocumentRequest();
        UUID kbId = opt.getKbId();
        UUID sessionId = opt.getSessionId();
        String fileName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "untitled.txt";
        String fileType = extractExtension(fileName);
        UUID docId = UuidV7Util.nextId();

        String strategy = "md".equals(fileType) || "markdown".equals(fileType)
                ? ChunkStrategy.MARKDOWN.name()
                : ChunkStrategy.RECURSIVE.name();
        String delimiter = "";
        int chunkSize = 800;
        int chunkOverlap = 120;
        UUID ownerOrgId = ctx.activeOrgUuid();
        UUID embeddingModelId = null;

        if (kbId != null) {
            if (!ctx.admin() && !ctx.hasAnyPermission("kb:manage", "kb:create")) {
                throw BusinessException.forbidden("缺少知识库文档上传权限（需要 kb:manage 或 kb:create）");
            }
            KnowledgeBaseEntity kb = requireAccessibleKb(kbId, ctx);
            ownerOrgId = kb.getOrgId();
            embeddingModelId = kb.getEmbeddingModelId();
            if (kb.getChunkStrategy() != null && !kb.getChunkStrategy().isBlank()) strategy = kb.getChunkStrategy();
            if (kb.getChunkDelimiter() != null) delimiter = kb.getChunkDelimiter();
            if (kb.getChunkSize() != null) chunkSize = kb.getChunkSize();
            if (kb.getChunkOverlap() != null) chunkOverlap = kb.getChunkOverlap();
        }
        if (opt.getChunkStrategy() != null && !opt.getChunkStrategy().isBlank()) strategy = normalizeStrategy(opt.getChunkStrategy());
        if (opt.getChunkDelimiter() != null) delimiter = opt.getChunkDelimiter();
        if (opt.getChunkSize() != null && opt.getChunkSize() >= 150) chunkSize = opt.getChunkSize();
        if (opt.getChunkOverlap() != null && opt.getChunkOverlap() >= 0) chunkOverlap = opt.getChunkOverlap();

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception ex) {
            throw BusinessException.badRequest("读取上传文件失败: " + ex.getMessage());
        }

        boolean runAsync = Boolean.TRUE.equals(opt.getAsyncParse()) || (opt.getAsyncParse() == null && kbId != null);
        OffsetDateTime now = OffsetDateTime.now();
        DocumentFileEntity docEntity = new DocumentFileEntity();
        docEntity.setId(docId);
        docEntity.setTenantId(ctx.tenantId());
        docEntity.setOrgId(ownerOrgId);
        docEntity.setUserId(ctx.userId());
        docEntity.setKbId(kbId);
        docEntity.setSessionId(sessionId);
        docEntity.setFileName(fileName);
        docEntity.setFileType(fileType);
        docEntity.setFileSize(file.getSize());
        docEntity.setFileObjectId(opt.getFileObjectId());
        docEntity.setStoragePath(opt.getFileObjectId() != null ? "file-object:" + opt.getFileObjectId() : "");
        docEntity.setContentHash(sha256Hex(bytes));
        docEntity.setParseStatus(runAsync ? DocumentParseStatus.PENDING.name() : DocumentParseStatus.PARSING.name());
        docEntity.setChunkCount(0);
        docEntity.setCreatedAt(now);
        docEntity.setUpdatedAt(now);
        docMapper.insert(docEntity);

        if (opt.getFileObjectId() != null) {
            try {
                fileBizRelationClient.bindFiles(new FileBizBindRequest(
                        ctx.tenantId(), "KB_DOCUMENT", docId.toString(), "SOURCE_FILE",
                        List.of(opt.getFileObjectId()), ctx.userId()));
            } catch (Exception ex) {
                log.warn("绑定知识库文档文件对象关联失败（不影响解析）: docId={}, fileObjectId={}, reason={}",
                        docId, opt.getFileObjectId(), ex.getMessage());
            }
        }

        ParseIndexContext parseCtx = new ParseIndexContext(
                ctx, docId, kbId, sessionId, ownerOrgId, embeddingModelId,
                fileName, bytes, strategy, delimiter, chunkSize, chunkOverlap);

        if (runAsync) {
            virtualExecutor.submit(() -> {
                UserContextHolder.set(ctx);
                try {
                    parseAndIndexDocument(parseCtx);
                } catch (Exception ex) {
                    log.warn("异步文档解析任务失败: docId={}, fileName={}, reason={}", docId, fileName, ex.getMessage());
                } finally {
                    UserContextHolder.clear();
                }
            });
            return Map.of(
                    "id", docId,
                    "fileName", fileName,
                    "chunkStrategy", strategy,
                    "chunkCount", 0,
                    "embeddedCount", 0,
                    "elapsedMs", 0L,
                    "parseStatus", DocumentParseStatus.PENDING.name()
            );
        }
        return parseAndIndexDocument(parseCtx);
    }

    /**
     * 执行文档提取、分块、动态向量化与落库，并实时流转 {@code PARSING -> READY / FAILED} 状态。
     */
    private Map<String, Object> parseAndIndexDocument(ParseIndexContext p) {
        docMapper.update(null, new LambdaUpdateWrapper<DocumentFileEntity>()
                .eq(DocumentFileEntity::getId, p.docId())
                .set(DocumentFileEntity::getParseStatus, DocumentParseStatus.PARSING.name())
                .set(DocumentFileEntity::getUpdatedAt, OffsetDateTime.now()));
        try {
            long startMs = System.currentTimeMillis();
            String fullText = parsingService.extractText(p.fileName(), p.bytes());
            String tenantId = p.userContext().tenantId();

            int totalChunkCount;
            int embeddedCount = 0;

            if (ChunkStrategy.PARENT_CHILD.name().equals(p.strategy())) {
                List<DocumentParsingService.ParentChildChunk> pcChunks =
                        parsingService.chunkParentChild(fullText, p.chunkSize(), p.chunkOverlap());
                List<String> childTexts = pcChunks.stream().map(DocumentParsingService.ParentChildChunk::childContent).toList();
                List<String> vectors = embeddingClient.embedBatchToPgVectorLiterals(childTexts, p.embeddingModelId(), tenantId);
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
                    chunkMapper.insertParentChildChunk(new DocumentChunkMapper.ChunkInsertParam(
                            UuidV7Util.nextId(), tenantId, p.ownerOrgId(), p.kbId(), p.docId(), p.sessionId(),
                            i, pc.childContent(), metaJson, vecLiteral));
                }
            } else {
                List<String> chunks = parsingService.chunkText(
                        new DocumentParsingService.ChunkRequest(fullText, p.strategy(), p.chunkSize(), p.chunkOverlap(), p.delimiter()));
                List<String> vectors = embeddingClient.embedBatchToPgVectorLiterals(chunks, p.embeddingModelId(), tenantId);
                totalChunkCount = chunks.size();

                for (int i = 0; i < chunks.size(); i++) {
                    String chunkContent = chunks.get(i);
                    String vecLiteral = i < vectors.size() ? vectors.get(i) : null;
                    if (vecLiteral != null) {
                        embeddedCount++;
                    }
                    chunkMapper.insertStandardChunk(new DocumentChunkMapper.ChunkInsertParam(
                            UuidV7Util.nextId(), tenantId, p.ownerOrgId(), p.kbId(), p.docId(), p.sessionId(),
                            i, chunkContent, null, vecLiteral));
                }
            }

            docMapper.update(null, new LambdaUpdateWrapper<DocumentFileEntity>()
                    .eq(DocumentFileEntity::getId, p.docId())
                    .set(DocumentFileEntity::getParseStatus, DocumentParseStatus.READY.name())
                    .set(DocumentFileEntity::getChunkCount, totalChunkCount)
                    .set(DocumentFileEntity::getErrorMessage, null)
                    .set(DocumentFileEntity::getUpdatedAt, OffsetDateTime.now()));

            long elapsedMs = System.currentTimeMillis() - startMs;
            log.info("Indexed document '{}' using strategy={} (size={}, overlap={}): {} chunks ({} embedded) in {}ms",
                    p.fileName(), p.strategy(), p.chunkSize(), p.chunkOverlap(), totalChunkCount, embeddedCount, elapsedMs);

            return Map.of(
                    "id", p.docId(),
                    "fileName", p.fileName(),
                    "chunkStrategy", p.strategy(),
                    "chunkCount", totalChunkCount,
                    "embeddedCount", embeddedCount,
                    "elapsedMs", elapsedMs,
                    "parseStatus", DocumentParseStatus.READY.name()
            );
        } catch (Exception ex) {
            String err = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            docMapper.update(null, new LambdaUpdateWrapper<DocumentFileEntity>()
                    .eq(DocumentFileEntity::getId, p.docId())
                    .set(DocumentFileEntity::getParseStatus, DocumentParseStatus.FAILED.name())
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
                        CitationSourceType.DOC,
                        String.valueOf(m.get("title")),
                        String.valueOf(m.get("urlOrFileName")),
                        String.valueOf(m.get("snippet")),
                        ((Number) m.get("score")).doubleValue()
                ))
                .toList();
    }

    /**
     * 执行带完整分项得分与阶段耗时的 Hybrid RAG 混合检索（强制租户与组织数据权限过滤，支持可选 Rerank 精排）。
     */
    @Override
    public Map<String, Object> hybridSearchDetailed(HybridSearchQuery req) {
        UserContext ctx = requireUser();
        String query = req.query();
        UUID sessionId = req.sessionId();
        int topK = req.topK();
        boolean enableRerank = req.enableRerank();
        String rerankUrl = req.rerankUrl();
        long totalStart = System.currentTimeMillis();
        if (query == null || query.isBlank()) {
            return Map.of("items", List.of(), "metrics", Map.of("totalMs", 0L));
        }

        // 0. 解析当前用户在租户与组织数据权限下真正有权检索的知识库与文档范围，严禁跨库/跨租户召回
        AuthorizedSearchScope scope = resolveAuthorizedSearchScope(ctx, req);
        if (scope.isEmpty()) {
            return Map.of("items", List.of(), "metrics", Map.of("totalMs", System.currentTimeMillis() - totalStart));
        }
        List<UUID> effectiveKbIds = scope.kbIds();
        List<UUID> effectiveDocIds = scope.docIds();

        int limit = Math.max(1, Math.min(topK, 20));
        int candidateLimit = Math.max(limit * 3, 12);

        // 1. 并行执行：向量路（先算 Embedding 再查 pgvector）与关键词路（tsvector + trigram）
        final long[] embedMs = {0L};
        final long[] vectorMs = {0L};
        final long[] keywordMs = {0L};

        // 若本次检索限定了单个知识库，优先使用该知识库绑定的向量模型
        UUID queryEmbeddingModelId = null;
        if (effectiveKbIds.size() == 1) {
            KnowledgeBaseEntity singleKb = kbMapper.selectById(effectiveKbIds.getFirst());
            if (singleKb != null) {
                queryEmbeddingModelId = singleKb.getEmbeddingModelId();
            }
        }
        final UUID resolvedEmbeddingModelId = queryEmbeddingModelId;

        CompletableFuture<List<Map<String, Object>>> vecFuture = CompletableFuture.supplyAsync(() -> {
            UserContextHolder.set(ctx);
            try {
                long t0 = System.currentTimeMillis();
                String queryVec = embeddingClient.embedToPgVectorLiteral(query, resolvedEmbeddingModelId, ctx.tenantId());
                embedMs[0] = System.currentTimeMillis() - t0;
                if (queryVec == null) {
                    return List.of();
                }
                long t1 = System.currentTimeMillis();
                List<Map<String, Object>> rows = chunkMapper.searchByVector(new DocumentChunkMapper.VectorSearchParam(
                        ctx.tenantId(), ctx.userId(), queryVec, effectiveKbIds, effectiveDocIds, sessionId, candidateLimit));
                vectorMs[0] = System.currentTimeMillis() - t1;
                return rows;
            } finally {
                UserContextHolder.clear();
            }
        }, virtualExecutor);

        CompletableFuture<List<Map<String, Object>>> kwFuture = CompletableFuture.supplyAsync(() -> {
            long t0 = System.currentTimeMillis();
            List<Map<String, Object>> rows = chunkMapper.searchByKeyword(new DocumentChunkMapper.KeywordSearchParam(
                    ctx.tenantId(), ctx.userId(), query, "%" + query + "%", effectiveKbIds, effectiveDocIds, sessionId, candidateLimit));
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
                    item.put("sourceType", CitationSourceType.DOC.name());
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
     * 获取当前已认证用户上下文，缺失登录态或租户标识时按 Fail-Closed 策略拒绝访问。
     *
     * @return 当前用户上下文
     */
    private UserContext requireUser() {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated() || ctx.tenantId() == null || ctx.tenantId().isBlank()) {
            throw BusinessException.unauthorized("未登录或缺少租户上下文");
        }
        return ctx;
    }

    /**
     * 校验目标知识库存在、属于当前租户且满足当前用户的数据权限范围。
     *
     * @param kbId 知识库 ID
     * @param ctx  当前用户上下文
     * @return 校验通过的知识库实体
     */
    private KnowledgeBaseEntity requireAccessibleKb(UUID kbId, UserContext ctx) {
        KnowledgeBaseEntity kb = kbMapper.selectById(kbId);
        if (kb == null || !Objects.equals(ctx.tenantId(), kb.getTenantId())) {
            throw BusinessException.notFound("知识库不存在或无权访问");
        }
        DataScopeValidator.assertCanAccess(kb.getOrgId(), kb.getUserId());
        return kb;
    }

    /**
     * 校验目标文档存在、属于当前租户且当前用户有权访问其所属知识库或临时会话。
     *
     * @param docId 文档 ID
     * @param ctx   当前用户上下文
     * @return 校验通过的文档实体
     */
    private DocumentFileEntity requireAccessibleDoc(UUID docId, UserContext ctx) {
        DocumentFileEntity doc = docMapper.selectById(docId);
        if (doc == null || !Objects.equals(ctx.tenantId(), doc.getTenantId())) {
            throw BusinessException.notFound("文档不存在或无权访问");
        }
        if (doc.getKbId() != null) {
            requireAccessibleKb(doc.getKbId(), ctx);
        } else if (!ctx.admin() && !Objects.equals(ctx.userId(), doc.getUserId())) {
            throw BusinessException.forbidden("无权访问其他用户的会话临时附件");
        }
        return doc;
    }

    /**
     * 计算当前用户在本次检索中真正有权访问的知识库 ID 与文档 ID 集合（取请求范围与权限范围交集）。
     *
     * @param ctx 当前用户上下文
     * @param req 混合检索请求
     * @return 已授权检索范围
     */
    private AuthorizedSearchScope resolveAuthorizedSearchScope(UserContext ctx, HybridSearchQuery req) {
        Set<UUID> authorizedKbSet = new HashSet<>();
        for (Map<String, Object> row : listKnowledgeBases()) {
            Object rawId = row.get("id");
            if (rawId instanceof UUID u) {
                authorizedKbSet.add(u);
            } else if (rawId != null) {
                authorizedKbSet.add(UUID.fromString(rawId.toString()));
            }
        }

        List<UUID> reqKbIds = req.kbIds();
        List<UUID> reqDocIds = req.docIds();
        boolean hasReqKb = reqKbIds != null && !reqKbIds.isEmpty();
        boolean hasReqDoc = reqDocIds != null && !reqDocIds.isEmpty();

        List<UUID> effectiveKbIds;
        if (hasReqKb) {
            effectiveKbIds = reqKbIds.stream().filter(authorizedKbSet::contains).distinct().toList();
        } else if (!hasReqDoc && req.sessionId() == null) {
            effectiveKbIds = new ArrayList<>(authorizedKbSet);
        } else {
            effectiveKbIds = List.of();
        }

        List<UUID> effectiveDocIds = List.of();
        if (hasReqDoc) {
            List<DocumentFileEntity> docs = docMapper.selectList(new LambdaQueryWrapper<DocumentFileEntity>()
                    .eq(DocumentFileEntity::getTenantId, ctx.tenantId())
                    .in(DocumentFileEntity::getId, reqDocIds));
            effectiveDocIds = docs.stream()
                    .filter(doc -> (doc.getKbId() != null && authorizedKbSet.contains(doc.getKbId()))
                            || (doc.getKbId() == null && (ctx.admin() || Objects.equals(ctx.userId(), doc.getUserId()))))
                    .map(DocumentFileEntity::getId)
                    .distinct()
                    .toList();
        }
        return new AuthorizedSearchScope(effectiveKbIds, effectiveDocIds, req.sessionId());
    }

    /**
     * 已授权的检索过滤范围对象。
     *
     * @param kbIds     已授权知识库 ID 列表
     * @param docIds    已授权文档 ID 列表
     * @param sessionId 当前会话 ID（可为空）
     */
    private record AuthorizedSearchScope(List<UUID> kbIds, List<UUID> docIds, UUID sessionId) {
        boolean isEmpty() {
            return (kbIds == null || kbIds.isEmpty())
                    && (docIds == null || docIds.isEmpty())
                    && sessionId == null;
        }
    }

    /**
     * 规范化切块策略名称，未识别或为空时回退为 {@code RECURSIVE}。
     *
     * @param strategy 原始切块策略字符串
     * @return 标准化的大写策略编码
     */
    private String normalizeStrategy(String strategy) {
        return ChunkStrategy.parseOrDefault(strategy).name();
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
        } catch (Exception ex) {
            log.warn("Failed to compute SHA-256 digest: {}", ex.getMessage(), ex);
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
