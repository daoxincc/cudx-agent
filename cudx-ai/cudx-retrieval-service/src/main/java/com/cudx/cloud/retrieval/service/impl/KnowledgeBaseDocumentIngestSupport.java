package com.cudx.cloud.retrieval.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.file.client.FileBizRelationClient;
import com.cudx.cloud.api.file.dto.FileBizBindRequest;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.dto.UploadDocumentRequest;
import com.cudx.cloud.retrieval.entity.DocumentFileEntity;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.DocumentParseStatus;
import com.cudx.cloud.retrieval.enums.RetrievalErrorCode;
import com.cudx.cloud.retrieval.mapper.DocumentFileMapper;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import com.cudx.cloud.retrieval.pipeline.IngestionPipeline;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

/**
 * 知识库文档摄取、异步解析入库与视图转换协作者。
 * <p>
 * 负责文档上传/文件对象字节落库、事务提交后异步解析建索、解析状态收敛、
 * 文档清单及检索调试项视图转换以及文件摘要与异常脱敏等辅助能力。
 */
@Slf4j
final class KnowledgeBaseDocumentIngestSupport {

    private final KnowledgeBaseMapper kbMapper;
    private final DocumentFileMapper docMapper;
    private final IngestionPipeline ingestionPipeline;
    private final FileBizRelationClient fileBizRelationClient;
    private final ExecutorService virtualExecutor;
    private final Supplier<TransactionTemplate> transactionTemplateSupplier;
    private final KnowledgeBaseAccessSupport accessSupport;

    /**
     * 构造知识库文档摄取与视图转换协作者。
     *
     * @param kbMapper                    知识库 Mapper
     * @param docMapper                   文档文件 Mapper
     * @param ingestionPipeline           文档摄取管线
     * @param fileBizRelationClient       文件业务关联客户端
     * @param virtualExecutor             绑定用户上下文传播的虚拟线程执行器
     * @param transactionTemplateSupplier 编程式事务模板动态提供者
     * @param accessSupport               知识库访问权限与配置协作者
     */
    KnowledgeBaseDocumentIngestSupport(KnowledgeBaseMapper kbMapper,
                                       DocumentFileMapper docMapper,
                                       IngestionPipeline ingestionPipeline,
                                       FileBizRelationClient fileBizRelationClient,
                                       ExecutorService virtualExecutor,
                                       Supplier<TransactionTemplate> transactionTemplateSupplier,
                                       KnowledgeBaseAccessSupport accessSupport) {
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.ingestionPipeline = ingestionPipeline;
        this.fileBizRelationClient = fileBizRelationClient;
        this.virtualExecutor = virtualExecutor;
        this.transactionTemplateSupplier = transactionTemplateSupplier;
        this.accessSupport = accessSupport;
    }

    /** 异步/同步摄取任务上下文封装对象。 */
    private record ParseIndexContext(
            UserContext userContext,
            UUID docId,
            UUID kbId,
            UUID sessionId,
            UUID ownerOrgId,
            UUID embeddingModelId,
            Integer kbEmbeddingDim,
            String fileName,
            String fileType,
            byte[] bytes,
            ChunkStrategy strategy,
            String delimiter,
            int chunkSize,
            int chunkOverlap,
            KbIngestionConfig ingestionConfig
    ) {

        /**
         * 比较两个摄取任务上下文是否相等（按值比对文件字节数组）。
         *
         * @param obj 待比较对象
         * @return 相等返回 {@code true}，否则返回 {@code false}
         */
        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ParseIndexContext other)) {
                return false;
            }
            return chunkSize == other.chunkSize
                    && chunkOverlap == other.chunkOverlap
                    && Objects.equals(userContext, other.userContext)
                    && Objects.equals(docId, other.docId)
                    && Objects.equals(kbId, other.kbId)
                    && Objects.equals(sessionId, other.sessionId)
                    && Objects.equals(ownerOrgId, other.ownerOrgId)
                    && Objects.equals(embeddingModelId, other.embeddingModelId)
                    && Objects.equals(kbEmbeddingDim, other.kbEmbeddingDim)
                    && Objects.equals(fileName, other.fileName)
                    && Objects.equals(fileType, other.fileType)
                    && Arrays.equals(bytes, other.bytes)
                    && strategy == other.strategy
                    && Objects.equals(delimiter, other.delimiter)
                    && Objects.equals(ingestionConfig, other.ingestionConfig);
        }

        /**
         * 计算摄取任务上下文哈希值（包含字节数组内容哈希）。
         *
         * @return 哈希值
         */
        @Override
        public int hashCode() {
            int result = Objects.hash(userContext, docId, kbId, sessionId, ownerOrgId, embeddingModelId,
                    kbEmbeddingDim, fileName, fileType, strategy, delimiter, chunkSize, chunkOverlap, ingestionConfig);
            return 31 * result + Arrays.hashCode(bytes);
        }

        /**
         * 生成不包含原始字节内容的简要日志描述。
         *
         * @return 上下文摘要字符串
         */
        @Override
        public String toString() {
            return "ParseIndexContext[docId=" + docId
                    + ", kbId=" + kbId
                    + ", fileName=" + fileName
                    + ", fileType=" + fileType
                    + ", bytesLength=" + (bytes != null ? bytes.length : 0)
                    + ", strategy=" + strategy
                    + ", chunkSize=" + chunkSize
                    + ", chunkOverlap=" + chunkOverlap + "]";
        }
    }

    /**
     * 落库文档记录、绑定文件对象关联并执行异步或同步解析建索。
     *
     * @param fileName 原始文件名
     * @param bytes    文件原始字节数组
     * @param req      知识库归属、fileObjectId 与切块参数
     * @return 入库结果摘要
     */
    Map<String, Object> persistAndIndexBytes(String fileName, byte[] bytes, UploadDocumentRequest req) {
        UserContext ctx = accessSupport.requireUser();
        UploadDocumentRequest opt = req != null ? req : new UploadDocumentRequest();
        UUID kbId = opt.getKbId();
        UUID sessionId = opt.getSessionId();
        String fileType = extractExtension(fileName);
        UUID docId = UuidV7Util.nextId();

        ChunkStrategy strategy = "md".equals(fileType) || "markdown".equals(fileType)
                ? ChunkStrategy.MARKDOWN
                : ChunkStrategy.RECURSIVE;
        String delimiter = "";
        int chunkSize = RagConstants.DEFAULT_CHUNK_SIZE;
        int chunkOverlap = RagConstants.DEFAULT_CHUNK_OVERLAP;
        UUID ownerOrgId = ctx.activeOrgUuid();
        UUID embeddingModelId = null;
        Integer kbEmbeddingDim = null;
        KbIngestionConfig ingestionConfig = KbIngestionConfig.defaults();

        if (kbId != null) {
            if (!ctx.admin() && !ctx.hasAnyPermission("kb:manage", "kb:create")) {
                // 缺少知识库文档上传权限（需要 kb:manage 或 kb:create）
                throw BusinessException.of(RetrievalErrorCode.KB_UPLOAD_PERMISSION_REQUIRED);
            }
            KnowledgeBaseEntity kb = accessSupport.requireManageableKb(kbId, ctx);
            ownerOrgId = kb.getOrgId();
            embeddingModelId = kb.getEmbeddingModelId();
            kbEmbeddingDim = kb.getEmbeddingDim();
            if (kb.getChunkStrategy() != null && !kb.getChunkStrategy().isBlank()) {
                strategy = ChunkStrategy.parseOrDefault(kb.getChunkStrategy());
            }
            if (kb.getChunkDelimiter() != null) {
                delimiter = kb.getChunkDelimiter();
            }
            if (kb.getChunkSize() != null) {
                chunkSize = kb.getChunkSize();
            }
            if (kb.getChunkOverlap() != null) {
                chunkOverlap = kb.getChunkOverlap();
            }
            ingestionConfig = accessSupport.parseIngestionConfig(kb.getIngestionConfig());
        }
        if (opt.getChunkStrategy() != null && !opt.getChunkStrategy().isBlank()) {
            strategy = ChunkStrategy.parseOrDefault(opt.getChunkStrategy());
        }
        if (opt.getChunkDelimiter() != null) {
            delimiter = opt.getChunkDelimiter();
        }
        if (opt.getChunkSize() != null && opt.getChunkSize() >= RagConstants.MIN_CHUNK_SIZE) {
            chunkSize = opt.getChunkSize();
        }
        if (opt.getChunkOverlap() != null && opt.getChunkOverlap() >= 0) {
            chunkOverlap = opt.getChunkOverlap();
        }

        boolean runAsync = Boolean.TRUE.equals(opt.getAsyncParse()) || (opt.getAsyncParse() == null && kbId != null);
        DocumentFileEntity docEntity = new DocumentFileEntity();
        docEntity.setId(docId);
        docEntity.setTenantId(ctx.tenantId());
        docEntity.setOrgId(ownerOrgId);
        docEntity.setUserId(ctx.userId());
        docEntity.setKbId(kbId);
        docEntity.setSessionId(sessionId);
        docEntity.setFileName(fileName);
        docEntity.setFileType(fileType);
        docEntity.setFileSize((long) bytes.length);
        docEntity.setFileObjectId(opt.getFileObjectId());
        docEntity.setStoragePath(opt.getFileObjectId() != null ? "file-object:" + opt.getFileObjectId() : "");
        docEntity.setContentHash(sha256Hex(bytes));
        docEntity.setParseStatus(runAsync ? DocumentParseStatus.PENDING.name() : DocumentParseStatus.PARSING.name());
        docEntity.setChunkCount(0);

        TransactionTemplate transactionTemplate = transactionTemplateSupplier.get();
        if (transactionTemplate != null && kbId != null) {
            // 在短事务内持知识库共享锁校验父知识库存在并插入文档，防止与 deleteKnowledgeBase 并发产生孤立文档
            transactionTemplate.executeWithoutResult(status -> {
                docMapper.lockKbShared(kbId);
                accessSupport.requireManageableKb(kbId, ctx);
                docMapper.insert(docEntity);
            });
        } else {
            if (kbId != null) {
                docMapper.lockKbShared(kbId);
                accessSupport.requireManageableKb(kbId, ctx);
            }
            docMapper.insert(docEntity);
        }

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
                ctx, docId, kbId, sessionId, ownerOrgId, embeddingModelId, kbEmbeddingDim,
                fileName, fileType, bytes, strategy, delimiter, chunkSize, chunkOverlap, ingestionConfig
        );

        if (runAsync) {
            Runnable asyncParseTask = () -> virtualExecutor.submit(() -> {
                UserContextHolder.set(ctx);
                try {
                    parseAndIndexDocument(parseCtx);
                } catch (Exception ex) {
                    log.warn("异步文档解析任务失败: docId={}, fileName={}, reason={}", docId, fileName, ex.getMessage());
                } finally {
                    UserContextHolder.clear();
                }
            });
            // 事务提交后再启动后台摄取任务，避免后台线程读到尚未提交的文档行
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    /** 当前事务提交后异步触发文档解析任务。 */
                    @Override
                    public void afterCommit() {
                        asyncParseTask.run();
                    }
                });
            } else {
                asyncParseTask.run();
            }
            return Map.of(
                    "id", docId,
                    "fileName", fileName,
                    "chunkStrategy", strategy.name(),
                    "chunkCount", 0,
                    "embeddedCount", 0,
                    "elapsedMs", 0L,
                    "parseStatus", DocumentParseStatus.PENDING.name()
            );
        }
        return parseAndIndexDocument(parseCtx);
    }

    /**
     * 执行结构化摄取管线并流转文档解析状态 {@code PARSING -> READY / FAILED}。
     *
     * @param p 文档解析与建索上下文
     * @return 摄取完成后的结果摘要映射
     */
    private Map<String, Object> parseAndIndexDocument(ParseIndexContext p) {
        int parsingUpdated = docMapper.update(new LambdaUpdateWrapper<DocumentFileEntity>()
                .eq(DocumentFileEntity::getId, p.docId())
                .set(DocumentFileEntity::getParseStatus, DocumentParseStatus.PARSING.name())
                .set(DocumentFileEntity::getUpdatedAt, OffsetDateTime.now()));
        if (parsingUpdated == 0) {
            log.info("文档已被删除，跳过解析任务: docId={}", p.docId());
            return Map.of("id", p.docId(), "parseStatus", DocumentParseStatus.DELETED.name(), "chunkCount", 0, "embeddedCount", 0);
        }
        try {
            IngestionPipeline.IngestCommand ingestCmd = new IngestionPipeline.IngestCommand(
                    p.userContext().tenantId(), p.ownerOrgId(), p.kbId(), p.docId(), p.sessionId(),
                    p.embeddingModelId(), p.fileName(), p.fileType(), p.bytes(),
                    p.strategy(), p.delimiter(), p.chunkSize(), p.chunkOverlap(), p.ingestionConfig()
            );
            IngestionPipeline.IngestResult result;
            TransactionTemplate transactionTemplate = transactionTemplateSupplier.get();
            if (transactionTemplate != null) {
                // 耗时解析与向量化在锁外执行；落库切片与置 READY 在持文档排他锁的短事务内原子完成
                IngestionPipeline.PreparedIngestion prepared = ingestionPipeline.prepare(ingestCmd);
                result = transactionTemplate.execute(status -> {
                    docMapper.lockDocExclusive(p.docId());
                    if (docMapper.selectById(p.docId()) == null) {
                        log.info("解析期间文档已被删除，中止切片落库: docId={}", p.docId());
                        return null;
                    }
                    IngestionPipeline.IngestResult persisted = ingestionPipeline.persist(prepared);
                    markDocumentReady(p, persisted);
                    return persisted;
                });
                if (result == null) {
                    return Map.of("id", p.docId(), "parseStatus", DocumentParseStatus.DELETED.name(), "chunkCount", 0, "embeddedCount", 0);
                }
            } else {
                result = ingestionPipeline.execute(ingestCmd);
                markDocumentReady(p, result);
            }

            backfillEmbeddingDimension(p, result);

            String embeddingWarning = resolveEmbeddingWarning(result);
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("id", p.docId());
            summary.put("fileName", p.fileName());
            summary.put("parserCode", result.parserCode());
            summary.put("chunkStrategy", p.strategy().name());
            summary.put("chunkCount", result.chunkCount());
            summary.put("embeddedCount", result.embeddedCount());
            summary.put("embeddingDim", result.embeddingDim());
            summary.put("elapsedMs", result.elapsedMs());
            summary.put("parseStatus", DocumentParseStatus.READY.name());
            if (embeddingWarning != null) {
                summary.put("warning", embeddingWarning);
            }
            return summary;
        } catch (Exception ex) {
            log.warn("文档解析与建索失败: docId={}, fileName={}, reason={}", p.docId(), p.fileName(), ex.getMessage(), ex);
            String safeErr = sanitizeParseErrorMessage(ex);
            docMapper.update(new LambdaUpdateWrapper<DocumentFileEntity>()
                    .eq(DocumentFileEntity::getId, p.docId())
                    .set(DocumentFileEntity::getParseStatus, DocumentParseStatus.FAILED.name())
                    .set(DocumentFileEntity::getErrorMessage, safeErr)
                    .set(DocumentFileEntity::getUpdatedAt, OffsetDateTime.now()));
            throw new IllegalStateException(safeErr, ex);
        }
    }

    /**
     * 文档就绪后尝试回填统计元数据，回填失败不能将已提交的文档改成解析失败。
     *
     * @param context 文档摄取上下文
     * @param result 已落库的摄取结果
     */
    private void backfillEmbeddingDimension(ParseIndexContext context, IngestionPipeline.IngestResult result) {
        Integer dimension = result.embeddingDim();
        if (context.kbId() == null || result.embeddedCount() <= 0 || dimension == null
                || dimension <= 0 || dimension.equals(context.kbEmbeddingDim())) {
            return;
        }
        try {
            var snapshot = new KnowledgeBaseMapper.EmbeddingSnapshot(context.embeddingModelId(), context.kbEmbeddingDim());
            kbMapper.backfillEmbeddingDimension(context.userContext().tenantId(), context.kbId(), snapshot, dimension);
        } catch (RuntimeException ex) {
            log.warn("文档已就绪，回填知识库向量维度失败，知识库为 {}，文档为 {}", context.kbId(), context.docId(), ex);
        }
    }

    /**
     * 将文档状态更新为 READY，并回填切片总数与向量化告警信息。
     *
     * @param p      文档解析与建索上下文
     * @param result 摄取执行统计结果
     */
    private void markDocumentReady(ParseIndexContext p, IngestionPipeline.IngestResult result) {
        String embeddingWarning = resolveEmbeddingWarning(result);
        docMapper.update(new LambdaUpdateWrapper<DocumentFileEntity>()
                .eq(DocumentFileEntity::getId, p.docId())
                .set(DocumentFileEntity::getParseStatus, DocumentParseStatus.READY.name())
                .set(DocumentFileEntity::getChunkCount, result.chunkCount())
                .set(DocumentFileEntity::getErrorMessage, embeddingWarning)
                .set(DocumentFileEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 根据摄取结果生成向量化降级告警文案（切片存在但无一生成向量时提示检查向量模型配置）。
     *
     * @param result 摄取执行统计结果
     * @return 告警文案，无异常时返回 {@code null}
     */
    private String resolveEmbeddingWarning(IngestionPipeline.IngestResult result) {
        return (result.chunkCount() > 0 && result.embeddedCount() == 0)
                ? "已完成关键词索引，但语义向量暂未生成，请检查默认向量模型配置"
                : null;
    }

    /**
     * 将文档实体转换为与前端清单契约一致的字段映射。
     *
     * @param doc 文档实体
     * @return 文档行展示字段映射
     */
    Map<String, Object> toDocumentRowMap(DocumentFileEntity doc) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", doc.getId());
        row.put("kb_id", doc.getKbId());
        row.put("session_id", doc.getSessionId());
        row.put("file_name", doc.getFileName());
        row.put("file_type", doc.getFileType());
        row.put("file_size", doc.getFileSize());
        row.put("file_object_id", doc.getFileObjectId());
        row.put("parse_status", doc.getParseStatus());
        row.put("chunk_count", doc.getChunkCount());
        row.put("error_message", doc.getErrorMessage());
        row.put("created_at", doc.getCreatedAt());
        return row;
    }

    /**
     * 将检索命中的 {@link ScoredChunk} 转换为面向前端与引用系统的展示结构。
     *
     * @param c 命中的候选切片对象
     * @return 检索结果展示项映射
     */
    Map<String, Object> toDebugItemMap(ScoredChunk c) {
        String effective = c.effectiveContent();
        String baseTitle = c.isParentChild() && c.getParentIndex() != null
                ? c.getFileName() + " · 父块 #" + (c.getParentIndex() + 1)
                : c.getFileName() + " #" + (c.getChunkIndex() + 1);
        if (c.getPageNo() != null && c.getPageNo() > 0) {
            baseTitle = baseTitle + " · P" + c.getPageNo();
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", c.getChunkId());
        item.put("docId", c.getDocId());
        item.put("sourceType", CitationSourceType.DOC.name());
        item.put("title", baseTitle);
        item.put("urlOrFileName", c.getFileName());
        item.put("chunkIndex", c.getChunkIndex());
        item.put("chunkMode", c.getChunkMode());
        item.put("chunkType", c.getChunkType().name());
        item.put("headingPath", c.getHeadingPath());
        item.put("pageNo", c.getPageNo());
        item.put("adjacentExpanded", c.isAdjacentExpanded());
        item.put("parentIndex", c.getParentIndex());
        item.put("matchedChildContent", c.isParentChild() ? c.getContent() : null);
        item.put("charCount", effective.length());
        item.put("snippet", effective.length() > RagConstants.SNIPPET_MAX_CHARS
                ? effective.substring(0, RagConstants.SNIPPET_MAX_CHARS) + "..." : effective);
        item.put("fullContent", effective);
        item.put("score", round4(c.getFinalScore()));
        item.put("rrfScore", round4(c.getNormalizedRrf()));
        item.put("vectorScore", round4(c.getVectorScore()));
        item.put("keywordScore", round4(c.getKeywordScore()));
        item.put("rerankScore", c.getRerankScore() != null ? round4(c.getRerankScore()) : null);
        return item;
    }

    /**
     * 规范化切块策略编码。
     *
     * @param strategy 原始切块策略名称
     * @return 规范化后的切块策略枚举名
     */
    String normalizeStrategy(String strategy) {
        return ChunkStrategy.parseOrDefault(strategy).name();
    }

    /**
     * 将浮点得分四舍五入保留 4 位小数。
     *
     * @param v 原始浮点得分
     * @return 保留 4 位小数后的得分
     */
    private double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    /**
     * 提取小写文件扩展名。
     *
     * @param fileName 原始文件名
     * @return 小写文件扩展名（无扩展名时默认返回 {@code "txt"}）
     */
    private String extractExtension(String fileName) {
        int idx = fileName.lastIndexOf('.');
        if (idx < 0 || idx == fileName.length() - 1) {
            return "txt";
        }
        return fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * 将文档摄取底层异常脱敏为安全的业务可读提示，避免暴露 SQL 语句、表结构或内部组件信息。
     *
     * @param ex 摄取过程中抛出的原始异常
     * @return 脱敏后的业务可读错误提示
     */
    private String sanitizeParseErrorMessage(Exception ex) {
        if (ex instanceof BusinessException be && be.getMessage() != null && !be.getMessage().isBlank()) {
            return be.getMessage();
        }
        String raw = ex.getMessage() != null ? ex.getMessage().toLowerCase(Locale.ROOT) : "";
        if (raw.contains("password") || raw.contains("encrypted")) {
            return "文档已加密或受密码保护，请解密后重新上传";
        }
        if (raw.contains("invalid") && (raw.contains("pdf") || raw.contains("zip") || raw.contains("ole2") || raw.contains("format"))) {
            return "文档格式损坏或不受支持，请确认文件完整后重新上传";
        }
        if (raw.contains("utf8") || raw.contains("encoding") || raw.contains("0x00")) {
            return "文档包含异常编码字符导致入库失败，请重新导出后上传";
        }
        return "文档解析或索引写入失败，请检查文件格式后重试";
    }

    /**
     * 计算文件内容 SHA-256 十六进制摘要。
     *
     * @param bytes 文件原始字节数组
     * @return 小写十六进制 SHA-256 摘要，计算失败时返回空串
     */
    private String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception ex) {
            log.warn("计算文档 SHA-256 摘要失败: reason={}", ex.getMessage());
            return "";
        }
    }
}
