package com.cudx.cloud.retrieval.service.impl;

import cn.hutool.core.bean.copier.CopyOptions;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.enums.AssetType;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.file.client.FileBizRelationClient;
import com.cudx.cloud.api.file.client.FileObjectInternalClient;
import com.cudx.cloud.api.file.dto.FileBizBindRequest;
import com.cudx.cloud.api.file.dto.FileBizUnbindRequest;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.enums.VisibilityScope;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.dto.DocumentPageQuery;
import com.cudx.cloud.retrieval.dto.UploadDocumentRequest;
import com.cudx.cloud.retrieval.entity.DocumentFileEntity;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.DocumentParseStatus;
import com.cudx.cloud.retrieval.enums.RetrievalErrorCode;
import com.cudx.cloud.retrieval.mapper.DocumentChunkMapper;
import com.cudx.cloud.retrieval.mapper.DocumentFileMapper;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import com.cudx.cloud.retrieval.pipeline.IngestionPipeline;
import com.cudx.cloud.retrieval.pipeline.RetrievalPipeline;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 知识库管理与 Hybrid RAG 混合检索应用服务。
 * <p>
 * 负责多租户与组织数据权限校验、知识库配置持久化及文档生命周期管理；
 * 具体的结构化解析、切片增强、多语言分词与多路检索精排已全面解耦至 {@link IngestionPipeline} 与 {@link RetrievalPipeline}。
 */
@Slf4j
@Service
public class KnowledgeBaseServiceImpl implements KnowledgeBaseService {

    private final ExecutorService rawVirtualExecutor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("cudx-rag-worker-", 0).factory()
    );
    private final ExecutorService virtualExecutor = UserContextHolder.wrapExecutor(rawVirtualExecutor);

    private final KnowledgeBaseMapper kbMapper;
    private final DocumentFileMapper docMapper;
    private final DocumentChunkMapper chunkMapper;
    private final IngestionPipeline ingestionPipeline;
    private final RetrievalPipeline retrievalPipeline;
    private final FileBizRelationClient fileBizRelationClient;
    private final ObjectProvider<FileObjectInternalClient> fileObjectInternalClientProvider;
    private final ObjectProvider<AgentAppInternalClient> agentAppInternalClientProvider;
    private final ObjectMapper objectMapper;
    private TransactionTemplate transactionTemplate;

    /** 注入编程式事务模板（可选，兼容轻量单元测试）。 */
    @Autowired(required = false)
    public void setTransactionTemplate(TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 构造知识库管理与混合检索应用服务（含统一文件对象内部读取客户端）。
     */
    @Autowired
    public KnowledgeBaseServiceImpl(KnowledgeBaseMapper kbMapper,
                                    DocumentFileMapper docMapper,
                                    DocumentChunkMapper chunkMapper,
                                    IngestionPipeline ingestionPipeline,
                                    RetrievalPipeline retrievalPipeline,
                                    FileBizRelationClient fileBizRelationClient,
                                    ObjectProvider<FileObjectInternalClient> fileObjectInternalClientProvider,
                                    ObjectProvider<AgentAppInternalClient> agentAppInternalClientProvider,
                                    ObjectMapper objectMapper) {
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.chunkMapper = chunkMapper;
        this.ingestionPipeline = ingestionPipeline;
        this.retrievalPipeline = retrievalPipeline;
        this.fileBizRelationClient = fileBizRelationClient;
        this.fileObjectInternalClientProvider = fileObjectInternalClientProvider;
        this.agentAppInternalClientProvider = agentAppInternalClientProvider;
        this.objectMapper = objectMapper;
    }

    /**
     * 兼容构造器（供不涉及内部文件拉取的单元测试使用）。
     */
    public KnowledgeBaseServiceImpl(KnowledgeBaseMapper kbMapper,
                                    DocumentFileMapper docMapper,
                                    DocumentChunkMapper chunkMapper,
                                    IngestionPipeline ingestionPipeline,
                                    RetrievalPipeline retrievalPipeline,
                                    FileBizRelationClient fileBizRelationClient,
                                    ObjectProvider<AgentAppInternalClient> agentAppInternalClientProvider,
                                    ObjectMapper objectMapper) {
        this(kbMapper, docMapper, chunkMapper, ingestionPipeline, retrievalPipeline,
                fileBizRelationClient, null, agentAppInternalClientProvider, objectMapper);
    }

    /** 容器销毁时关闭异步摄取虚拟线程执行器。 */
    @PreDestroy
    public void shutdownExecutor() {
        rawVirtualExecutor.shutdown();
    }

    @Override
    public List<Map<String, Object>> listKnowledgeBases() {
        UserContext ctx = requireUser();
        List<Map<String, Object>> all = kbMapper.selectKnowledgeBasesWithStats(ctx.tenantId());
        Map<String, List<String>> kbGrantMap = fetchKbGrantMap(ctx.tenantId());
        List<Map<String, Object>> filtered = all.stream().filter(row -> {
            String kbIdStr = row.get("id") != null ? row.get("id").toString() : null;
            Object rawOrg = row.get("org_id");
            UUID rowOrg = rawOrg instanceof UUID u ? u : (rawOrg != null ? UUID.fromString(rawOrg.toString()) : null);
            String rowUser = row.get("user_id") != null ? row.get("user_id").toString() : null;
            String visibility = row.get("visibility_scope") != null
                    ? row.get("visibility_scope").toString()
                    : VisibilityScope.ORG.name();
            return canAccessKb(ctx, new KbAccessTarget(kbIdStr, rowOrg, rowUser, visibility), kbGrantMap);
        }).toList();
        return filtered.stream().map(this::enrichKbRowConfigs).toList();
    }

    @Override
    @DataChangeAudit("新建知识库")
    public UUID createKnowledgeBase(CreateKbCommand cmd) {
        UserContext ctx = requireUser();
        UUID id = UuidV7Util.nextId();
        OffsetDateTime now = OffsetDateTime.now();
        KnowledgeBaseEntity entity = new KnowledgeBaseEntity();
        CudxBeanUtil.copyProperties(cmd, entity, CopyOptions.create()
                .setIgnoreNullValue(true)
                .setIgnoreProperties("ingestionConfig", "retrievalConfig"));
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
        entity.setChunkSize(cmd.chunkSize() != null && cmd.chunkSize() >= RagConstants.MIN_CHUNK_SIZE
                ? cmd.chunkSize() : RagConstants.DEFAULT_CHUNK_SIZE);
        entity.setChunkOverlap(cmd.chunkOverlap() != null && cmd.chunkOverlap() >= 0
                ? cmd.chunkOverlap() : RagConstants.DEFAULT_CHUNK_OVERLAP);
        entity.setIngestionConfig(serializeJson(cmd.ingestionConfig() != null ? cmd.ingestionConfig() : KbIngestionConfig.defaults()));
        entity.setRetrievalConfig(serializeJson(cmd.retrievalConfig() != null ? cmd.retrievalConfig() : KbRetrievalConfig.defaults()));
        kbMapper.insert(entity);
        return id;
    }

    @Override
    @DataChangeAudit(value = "更新知识库配置", snapshot = true)
    public void updateKnowledgeBaseConfig(UUID kbId, UpdateKbConfigCommand cmd) {
        UserContext ctx = requireUser();
        requireManageableKb(kbId, ctx);
        LambdaUpdateWrapper<KnowledgeBaseEntity> uw = new LambdaUpdateWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getId, kbId)
                .eq(KnowledgeBaseEntity::getTenantId, ctx.tenantId())
                .set(KnowledgeBaseEntity::getUpdatedAt, OffsetDateTime.now());
        if (cmd.embeddingModelId() != null) {
            uw.set(KnowledgeBaseEntity::getEmbeddingModelId, cmd.embeddingModelId());
        }
        if (cmd.rerankModelId() != null) {
            uw.set(KnowledgeBaseEntity::getRerankModelId, cmd.rerankModelId());
        }
        if (cmd.chunkStrategy() != null) {
            uw.set(KnowledgeBaseEntity::getChunkStrategy, normalizeStrategy(cmd.chunkStrategy()));
        }
        if (cmd.chunkDelimiter() != null) {
            uw.set(KnowledgeBaseEntity::getChunkDelimiter, cmd.chunkDelimiter());
        }
        if (cmd.chunkSize() != null && cmd.chunkSize() >= RagConstants.MIN_CHUNK_SIZE) {
            uw.set(KnowledgeBaseEntity::getChunkSize, cmd.chunkSize());
        }
        if (cmd.chunkOverlap() != null && cmd.chunkOverlap() >= 0) {
            uw.set(KnowledgeBaseEntity::getChunkOverlap, cmd.chunkOverlap());
        }
        if (cmd.ingestionConfig() != null) {
            uw.setSql("ingestion_config = CAST({0} AS jsonb)", serializeJson(cmd.ingestionConfig()));
        }
        if (cmd.retrievalConfig() != null) {
            uw.setSql("retrieval_config = CAST({0} AS jsonb)", serializeJson(cmd.retrievalConfig()));
        }
        kbMapper.update(uw);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除知识库", snapshot = true)
    public void deleteKnowledgeBase(UUID kbId) {
        UserContext ctx = requireUser();
        // 先获取知识库排他锁（阻止并发上传新文档），再按有序 docId 获取文档排他锁（阻止并发写入孤立切片）
        docMapper.lockKbExclusive(kbId);
        requireManageableKb(kbId, ctx);
        List<DocumentFileEntity> docs = docMapper.selectList(new LambdaQueryWrapper<DocumentFileEntity>()
                .select(DocumentFileEntity::getId)
                .eq(DocumentFileEntity::getKbId, kbId)
                .eq(DocumentFileEntity::getTenantId, ctx.tenantId())
                .orderByAsc(DocumentFileEntity::getId));
        for (DocumentFileEntity doc : docs) {
            docMapper.lockDocExclusive(doc.getId());
        }
        chunkMapper.deleteByKbId(kbId);
        docMapper.delete(new LambdaQueryWrapper<DocumentFileEntity>()
                .eq(DocumentFileEntity::getKbId, kbId)
                .eq(DocumentFileEntity::getTenantId, ctx.tenantId()));
        kbMapper.delete(new LambdaQueryWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getId, kbId)
                .eq(KnowledgeBaseEntity::getTenantId, ctx.tenantId()));
    }

    @Override
    public List<Map<String, Object>> listDocuments(UUID kbId) {
        UserContext ctx = requireUser();
        requireAccessibleKb(kbId, ctx);
        return docMapper.selectDocumentsByKbId(kbId);
    }

    @Override
    public PageResult<Map<String, Object>> pageDocuments(UUID kbId, DocumentPageQuery query) {
        UserContext ctx = requireUser();
        requireAccessibleKb(kbId, ctx);
        DocumentPageQuery safeQuery = query != null ? query : new DocumentPageQuery();
        int pageNum = safeQuery.getPageNum() != null && safeQuery.getPageNum() > 0 ? safeQuery.getPageNum() : 1;
        int pageSize = safeQuery.getPageSize() != null && safeQuery.getPageSize() > 0
                ? Math.min(safeQuery.getPageSize(), 100)
                : 10;

        LambdaQueryWrapper<DocumentFileEntity> wrapper = new LambdaQueryWrapper<DocumentFileEntity>()
                .select(
                        DocumentFileEntity::getId,
                        DocumentFileEntity::getKbId,
                        DocumentFileEntity::getSessionId,
                        DocumentFileEntity::getFileName,
                        DocumentFileEntity::getFileType,
                        DocumentFileEntity::getFileSize,
                        DocumentFileEntity::getFileObjectId,
                        DocumentFileEntity::getParseStatus,
                        DocumentFileEntity::getChunkCount,
                        DocumentFileEntity::getErrorMessage,
                        DocumentFileEntity::getCreatedAt
                )
                .eq(DocumentFileEntity::getTenantId, ctx.tenantId())
                .eq(DocumentFileEntity::getKbId, kbId)
                .orderByDesc(DocumentFileEntity::getCreatedAt);

        if (safeQuery.getKeyword() != null && !safeQuery.getKeyword().isBlank()) {
            String pattern = "%" + safeQuery.getKeyword().trim() + "%";
            wrapper.apply("file_name ILIKE {0}", pattern);
        }
        if (safeQuery.getParseStatus() != null && !safeQuery.getParseStatus().isBlank()) {
            wrapper.eq(DocumentFileEntity::getParseStatus, safeQuery.getParseStatus().trim().toUpperCase(Locale.ROOT));
        }
        if (safeQuery.getFileType() != null && !safeQuery.getFileType().isBlank()) {
            wrapper.eq(DocumentFileEntity::getFileType, safeQuery.getFileType().trim().toLowerCase(Locale.ROOT));
        }

        Page<DocumentFileEntity> page = docMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        List<Map<String, Object>> records = page.getRecords().stream()
                .map(this::toDocumentRowMap)
                .toList();
        return PageResult.of(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    /**
     * 将文档实体转换为与前端清单契约一致的字段映射。
     *
     * @param doc 文档实体
     * @return 文档行展示字段映射
     */
    private Map<String, Object> toDocumentRowMap(DocumentFileEntity doc) {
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

    @Override
    public List<Map<String, Object>> listChunks(UUID docId) {
        UserContext ctx = requireUser();
        requireAccessibleDoc(docId, ctx);
        return chunkMapper.selectChunksByDocId(docId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除知识库文档", snapshot = true)
    public void deleteDocument(UUID docId) {
        UserContext ctx = requireUser();
        // 获取文档排他锁，与后台摄取写切片短事务严格串行，避免删除后残留无归属切片
        docMapper.lockDocExclusive(docId);
        DocumentFileEntity existing = requireManageableDoc(docId, ctx);
        chunkMapper.deleteByDocId(docId);
        docMapper.delete(new LambdaQueryWrapper<DocumentFileEntity>()
                .eq(DocumentFileEntity::getId, docId)
                .eq(DocumentFileEntity::getTenantId, ctx.tenantId()));
        if (existing.getFileObjectId() != null) {
            try {
                fileBizRelationClient.unbindFiles(new FileBizUnbindRequest(
                        ctx.tenantId(), "KB_DOCUMENT", docId.toString(), "SOURCE_FILE", null));
            } catch (Exception ex) {
                log.warn("解绑知识库文档文件对象关联失败（不影响文档删除）: docId={}, fileObjectId={}, reason={}",
                        docId, existing.getFileObjectId(), ex.getMessage());
            }
        }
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

        @Override
        public int hashCode() {
            int result = Objects.hash(userContext, docId, kbId, sessionId, ownerOrgId, embeddingModelId,
                    kbEmbeddingDim, fileName, fileType, strategy, delimiter, chunkSize, chunkOverlap, ingestionConfig);
            return 31 * result + Arrays.hashCode(bytes);
        }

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

    @Override
    public Map<String, Object> uploadAndIndexDocument(MultipartFile file, UploadDocumentRequest req) {
        if (file == null || file.isEmpty()) {
            // 上传文件不能为空
            throw BusinessException.of(RetrievalErrorCode.UPLOAD_FILE_REQUIRED);
        }
        String fileName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "untitled.txt";
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception ex) {
            // 读取上传文件失败: {0}
            throw BusinessException.of(RetrievalErrorCode.UPLOAD_FILE_READ_FAILED, ex.getMessage());
        }
        return persistAndIndexBytes(fileName, bytes, req);
    }

    @Override
    public Map<String, Object> ingestFromFileObject(UploadDocumentRequest req) {
        if (req == null || req.getFileObjectId() == null) {
            // fileObjectId 不能为空
            throw BusinessException.of(RetrievalErrorCode.FILE_OBJECT_ID_REQUIRED);
        }
        FileObjectInternalClient client = fileObjectInternalClientProvider != null
                ? fileObjectInternalClientProvider.getIfAvailable()
                : null;
        if (client == null) {
            // 文件读取服务暂不可用，请稍后重试
            throw BusinessException.of(RetrievalErrorCode.FILE_SERVICE_UNAVAILABLE);
        }
        UUID fileObjectId = req.getFileObjectId();
        R<FileObjectVO> metaResp = client.getFile(fileObjectId);
        FileObjectVO meta = metaResp != null ? metaResp.data() : null;
        if (meta == null) {
            // 关联的原文件不存在或无访问权限
            throw BusinessException.of(RetrievalErrorCode.FILE_OBJECT_NOT_FOUND);
        }
        byte[] bytes = client.downloadBytes(fileObjectId);
        if (bytes == null || bytes.length == 0) {
            // 关联的原文件内容为空，无法解析
            throw BusinessException.of(RetrievalErrorCode.FILE_OBJECT_EMPTY);
        }
        String fileName = meta.originalName() != null && !meta.originalName().isBlank()
                ? meta.originalName()
                : "untitled.txt";
        return persistAndIndexBytes(fileName, bytes, req);
    }

    /**
     * 落库文档记录、绑定文件对象关联并执行异步或同步解析建索。
     *
     * @param fileName 原始文件名
     * @param bytes    文件原始字节数组
     * @param req      知识库归属、fileObjectId 与切块参数
     * @return 入库结果摘要
     */
    private Map<String, Object> persistAndIndexBytes(String fileName, byte[] bytes, UploadDocumentRequest req) {
        UserContext ctx = requireUser();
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
            KnowledgeBaseEntity kb = requireManageableKb(kbId, ctx);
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
            ingestionConfig = parseIngestionConfig(kb.getIngestionConfig());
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
        docEntity.setFileSize((long) bytes.length);
        docEntity.setFileObjectId(opt.getFileObjectId());
        docEntity.setStoragePath(opt.getFileObjectId() != null ? "file-object:" + opt.getFileObjectId() : "");
        docEntity.setContentHash(sha256Hex(bytes));
        docEntity.setParseStatus(runAsync ? DocumentParseStatus.PENDING.name() : DocumentParseStatus.PARSING.name());
        docEntity.setChunkCount(0);
        if (transactionTemplate != null && kbId != null) {
            // 在短事务内持知识库共享锁校验父知识库存在并插入文档，防止与 deleteKnowledgeBase 并发产生孤立文档
            transactionTemplate.executeWithoutResult(status -> {
                docMapper.lockKbShared(kbId);
                requireManageableKb(kbId, ctx);
                docMapper.insert(docEntity);
            });
        } else {
            if (kbId != null) {
                docMapper.lockKbShared(kbId);
                requireManageableKb(kbId, ctx);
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

            // 首次自动探测到向量维度时回填知识库元数据（局部更新防并发覆盖）
            if (p.kbId() != null && result.embeddingDim() != null && !result.embeddingDim().equals(p.kbEmbeddingDim())) {
                kbMapper.update(new LambdaUpdateWrapper<KnowledgeBaseEntity>()
                        .eq(KnowledgeBaseEntity::getId, p.kbId())
                        .eq(KnowledgeBaseEntity::getTenantId, p.userContext().tenantId())
                        .set(KnowledgeBaseEntity::getEmbeddingDim, result.embeddingDim())
                        .set(KnowledgeBaseEntity::getUpdatedAt, OffsetDateTime.now()));
            }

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

    @Override
    public Map<String, Object> hybridSearchDetailed(HybridSearchQuery req) {
        UserContext ctx = requireUser();
        String query = req.query();
        if (query == null || query.isBlank()) {
            return Map.of("items", List.of(), "metrics", Map.of("totalMs", 0L));
        }

        AuthorizedSearchScope scope = resolveAuthorizedSearchScope(ctx, req);
        if (scope.isEmpty()) {
            return Map.of("items", List.of(), "metrics", Map.of("totalMs", 0L));
        }

        // 加载已授权知识库实体以支持异构向量分组、动态精排模型路由及默认检索参数读取
        Map<UUID, KnowledgeBaseEntity> authorizedKbMap = loadAuthorizedKbMap(scope.kbIds(), ctx.tenantId());
        KnowledgeBaseEntity primaryKb = scope.kbIds().size() == 1 ? authorizedKbMap.get(scope.kbIds().getFirst()) : null;
        KbRetrievalConfig baseCfg = primaryKb != null
                ? parseRetrievalConfig(primaryKb.getRetrievalConfig())
                : KbRetrievalConfig.defaults();

        int rawTopK = req.topK() > 0 ? req.topK() : baseCfg.resolvedDefaultTopK();
        int limit = Math.max(1, Math.min(rawTopK, RagConstants.MAX_TOP_K));
        boolean enableRerank = req.enableRerank() != null ? req.enableRerank() : baseCfg.rerankEnabled();
        KbRetrievalConfig effectiveCfg = new KbRetrievalConfig(
                req.vectorWeight() != null ? req.vectorWeight() : baseCfg.resolvedVectorWeight(),
                req.keywordWeight() != null ? req.keywordWeight() : baseCfg.resolvedKeywordWeight(),
                req.minScoreThreshold() != null ? req.minScoreThreshold() : baseCfg.resolvedMinScoreThreshold(),
                req.adjacentWindow() != null ? req.adjacentWindow() : baseCfg.resolvedAdjacentWindow(),
                enableRerank,
                limit,
                baseCfg.rerankTopN(),
                baseCfg.maxChunksPerDoc()
        );
        int candidateLimit = Math.max(
                effectiveCfg.resolvedRerankTopN(limit),
                Math.max(limit * RagConstants.CANDIDATE_POOL_MULTIPLIER, RagConstants.MIN_CANDIDATE_LIMIT)
        );
        UUID rerankModelId = resolveRerankModelId(scope.kbIds(), authorizedKbMap);

        RetrievalContext retrievalCtx = new RetrievalContext(
                ctx, query, scope.kbIds(), scope.docIds(), scope.sessionId(),
                authorizedKbMap, effectiveCfg, limit, candidateLimit,
                enableRerank, req.rerankUrl(), rerankModelId
        );

        RetrievalPipeline.RetrievalResult pipelineResult = retrievalPipeline.execute(retrievalCtx);
        List<Map<String, Object>> resultItems = pipelineResult.hits().stream()
                .map(this::toDebugItemMap)
                .toList();

        return Map.of("items", resultItems, "metrics", pipelineResult.metrics());
    }

    /**
     * 将检索命中的 {@link ScoredChunk} 转换为面向前端与引用系统的展示结构。
     *
     * @param c 命中的候选切片对象
     * @return 检索结果展示项映射
     */
    private Map<String, Object> toDebugItemMap(ScoredChunk c) {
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
     * 批量加载已授权的知识库实体映射，避免 N+1 查询。
     *
     * @param kbIds    已授权知识库 ID 列表
     * @param tenantId 租户标识
     * @return 知识库 ID 到实体的映射
     */
    private Map<UUID, KnowledgeBaseEntity> loadAuthorizedKbMap(List<UUID> kbIds, String tenantId) {
        if (kbIds == null || kbIds.isEmpty()) {
            return Map.of();
        }
        List<KnowledgeBaseEntity> list = kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getTenantId, tenantId)
                .in(KnowledgeBaseEntity::getId, kbIds));
        Map<UUID, KnowledgeBaseEntity> map = new HashMap<>(list.size());
        for (KnowledgeBaseEntity kb : list) {
            map.put(kb.getId(), kb);
        }
        return map;
    }

    /**
     * 从参与检索的知识库集合中解析精排模型 ID（单库直接取绑定值，多库取首个非空配置）。
     *
     * @param kbIds 参与检索的知识库 ID 列表
     * @param kbMap 已授权知识库实体映射
     * @return 生效的精排模型 ID，未配置时返回 {@code null}
     */
    private UUID resolveRerankModelId(List<UUID> kbIds, Map<UUID, KnowledgeBaseEntity> kbMap) {
        if (kbIds == null || kbMap == null) {
            return null;
        }
        for (UUID kbId : kbIds) {
            KnowledgeBaseEntity kb = kbMap.get(kbId);
            if (kb != null && kb.getRerankModelId() != null) {
                return kb.getRerankModelId();
            }
        }
        return null;
    }

    /**
     * 将知识库列表行中的 JSON 字符串配置列解析为结构化对象以便前端直接消费。
     *
     * @param rawRow 数据库查询返回的知识库原始行映射
     * @return 配置列已反序列化后的知识库行映射
     */
    private Map<String, Object> enrichKbRowConfigs(Map<String, Object> rawRow) {
        Map<String, Object> row = new LinkedHashMap<>(rawRow);
        row.put("ingestion_config", parseIngestionConfig(asString(rawRow.get("ingestion_config"))));
        row.put("retrieval_config", parseRetrievalConfig(asString(rawRow.get("retrieval_config"))));
        return row;
    }

    /**
     * 反序列化知识库摄取配置 JSON，异常或空串时回退安全默认值。
     *
     * @param rawJson 原始摄取配置 JSON 字符串
     * @return 解析后的知识库摄取配置对象
     */
    private KbIngestionConfig parseIngestionConfig(String rawJson) {
        if (rawJson == null || rawJson.isBlank() || "{}".equals(rawJson.trim())) {
            return KbIngestionConfig.defaults();
        }
        try {
            KbIngestionConfig parsed = objectMapper.readValue(rawJson, KbIngestionConfig.class);
            return parsed != null ? parsed : KbIngestionConfig.defaults();
        } catch (Exception ex) {
            log.warn("解析知识库摄取配置失败，回退默认配置: reason={}", ex.getMessage());
            return KbIngestionConfig.defaults();
        }
    }

    /**
     * 反序列化知识库检索配置 JSON，异常或空串时回退安全默认值。
     *
     * @param rawJson 原始检索配置 JSON 字符串
     * @return 解析后的知识库检索配置对象
     */
    private KbRetrievalConfig parseRetrievalConfig(String rawJson) {
        if (rawJson == null || rawJson.isBlank() || "{}".equals(rawJson.trim())) {
            return KbRetrievalConfig.defaults();
        }
        try {
            KbRetrievalConfig parsed = objectMapper.readValue(rawJson, KbRetrievalConfig.class);
            return parsed != null ? parsed : KbRetrievalConfig.defaults();
        } catch (Exception ex) {
            log.warn("解析知识库检索配置失败，回退默认配置: reason={}", ex.getMessage());
            return KbRetrievalConfig.defaults();
        }
    }

    /**
     * 安全序列化配置对象为 JSON 字符串。
     *
     * @param obj 待序列化配置对象
     * @return JSON 字符串，序列化失败时降级返回 {@code "{}"}
     */
    private String serializeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            log.warn("序列化配置对象失败，降级为空 JSON 对象: reason={}", ex.getMessage());
            return "{}";
        }
    }

    /**
     * 获取当前已认证用户上下文，缺失登录态或租户标识时按 Fail-Closed 策略拒绝访问。
     *
     * @return 当前已认证用户上下文
     */
    private UserContext requireUser() {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated() || ctx.tenantId() == null || ctx.tenantId().isBlank()) {
            // 未登录或缺少租户上下文
            throw BusinessException.of(RetrievalErrorCode.USER_CONTEXT_MISSING);
        }
        return ctx;
    }

    /**
     * 校验目标知识库存在、属于当前租户且满足可见性、角色资产白名单与组织数据权限范围（读权限）。
     *
     * @param kbId 目标知识库 ID
     * @param ctx  当前用户上下文
     * @return 校验通过的知识库实体
     */
    private KnowledgeBaseEntity requireAccessibleKb(UUID kbId, UserContext ctx) {
        KnowledgeBaseEntity kb = kbMapper.selectById(kbId);
        if (kb == null || !Objects.equals(ctx.tenantId(), kb.getTenantId())) {
            // 知识库不存在或无权访问
            throw BusinessException.of(RetrievalErrorCode.KB_NOT_FOUND);
        }
        Map<String, List<String>> kbGrantMap = fetchKbGrantMap(ctx.tenantId());
        KbAccessTarget target = new KbAccessTarget(
                kb.getId().toString(), kb.getOrgId(), kb.getUserId(), kb.getVisibilityScope());
        if (!canAccessKb(ctx, target, kbGrantMap)) {
            // 无权访问该知识库
            throw BusinessException.of(RetrievalErrorCode.KB_ACCESS_DENIED);
        }
        return kb;
    }

    /**
     * 校验当前用户对目标知识库具备写/管理权限（先校验可读，再强制落实五级数据权限写边界，防止误删他人共享知识库）。
     *
     * @param kbId 目标知识库 ID
     * @param ctx  当前用户上下文
     * @return 具备管理权限的知识库实体
     */
    private KnowledgeBaseEntity requireManageableKb(UUID kbId, UserContext ctx) {
        KnowledgeBaseEntity kb = requireAccessibleKb(kbId, ctx);
        DataScopeValidator.assertCanAccess(ctx, kb.getOrgId(), kb.getUserId());
        return kb;
    }

    /** 知识库访问权限校验目标快照。 */
    private record KbAccessTarget(String kbId, UUID orgId, String creatorId, String visibilityScope) {}

    /**
     * 综合校验知识库可见性范围（PRIVATE / ORG / TENANT）、角色资产白名单（KB）与五级组织数据权限。
     *
     * @param ctx        当前用户上下文
     * @param target     目标知识库属性快照
     * @param kbGrantMap 租户下 KB 资产角色白名单映射（为 {@code null} 表示查询失败，按 Fail-Closed 处理）
     * @return 有权访问返回 {@code true}
     */
    private boolean canAccessKb(UserContext ctx,
                                KbAccessTarget target,
                                Map<String, List<String>> kbGrantMap) {
        if (ctx.admin() || ctx.matchesCreator(target.creatorId())) {
            return true;
        }
        // 1. 角色资产白名单校验（若已为该知识库配置角色白名单则优先强制匹配；拉取失败时 Fail-Closed）
        if (kbGrantMap == null) {
            return false;
        }
        List<String> grantedRoles = target.kbId() != null ? kbGrantMap.get(target.kbId()) : null;
        if (grantedRoles != null && !grantedRoles.isEmpty()) {
            Set<String> userRoles = ctx.roles() != null ? ctx.roles() : Set.of();
            if (grantedRoles.stream().noneMatch(userRoles::contains)) {
                return false;
            }
        }
        // 2. 可见性范围校验：PRIVATE 仅创建人/管理员可见；TENANT 同租户放行；ORG 走五级组织数据权限
        if (VisibilityScope.PRIVATE.matches(target.visibilityScope())) {
            return false;
        }
        if (VisibilityScope.TENANT.matches(target.visibilityScope())) {
            return true;
        }
        return DataScopeValidator.canAccess(ctx, target.orgId(), target.creatorId());
    }

    /**
     * 拉取租户 KB 类型角色资产白名单（未配置客户端时返回空 Map；调用异常时返回 null 触发 Fail-Closed）。
     *
     * @param tenantId 租户标识
     * @return 知识库 ID 到允许角色编码列表的映射，拉取失败时返回 {@code null}
     */
    private Map<String, List<String>> fetchKbGrantMap(String tenantId) {
        AgentAppInternalClient client = agentAppInternalClientProvider != null
                ? agentAppInternalClientProvider.getIfAvailable()
                : null;
        if (client == null) {
            return Map.of();
        }
        try {
            R<Map<String, List<String>>> resp = client.listAssetGrantMap(AssetType.KB.name(), tenantId);
            return resp != null && resp.data() != null ? resp.data() : Map.of();
        } catch (Exception ex) {
            log.warn("查询知识库角色资产白名单失败，按 Fail-Closed 策略拒绝非管理员访问: tenantId={}, reason={}",
                    tenantId, ex.getMessage());
            return null;
        }
    }

    /**
     * 校验目标文档存在、属于当前租户且当前用户有权访问其所属知识库或临时会话（读权限）。
     *
     * @param docId 目标文档 ID
     * @param ctx   当前用户上下文
     * @return 校验通过的文档实体
     */
    private DocumentFileEntity requireAccessibleDoc(UUID docId, UserContext ctx) {
        DocumentFileEntity doc = docMapper.selectById(docId);
        if (doc == null || !Objects.equals(ctx.tenantId(), doc.getTenantId())) {
            // 文档不存在或无权访问
            throw BusinessException.of(RetrievalErrorCode.DOC_NOT_FOUND);
        }
        if (doc.getKbId() != null) {
            requireAccessibleKb(doc.getKbId(), ctx);
        } else if (!ctx.admin() && !ctx.matchesCreator(doc.getUserId())) {
            // 无权访问其他用户的会话临时附件
            throw BusinessException.of(RetrievalErrorCode.SESSION_ATTACHMENT_ACCESS_DENIED);
        }
        return doc;
    }

    /**
     * 校验目标文档存在、属于当前租户且当前用户有权删除/修改其所属知识库文档或本人临时附件（写权限）。
     *
     * @param docId 目标文档 ID
     * @param ctx   当前用户上下文
     * @return 具备管理权限的文档实体
     */
    private DocumentFileEntity requireManageableDoc(UUID docId, UserContext ctx) {
        DocumentFileEntity doc = docMapper.selectById(docId);
        if (doc == null || !Objects.equals(ctx.tenantId(), doc.getTenantId())) {
            // 文档不存在或无权访问
            throw BusinessException.of(RetrievalErrorCode.DOC_NOT_FOUND);
        }
        if (doc.getKbId() != null) {
            requireManageableKb(doc.getKbId(), ctx);
        } else if (!ctx.admin() && !ctx.matchesCreator(doc.getUserId())) {
            // 无权删除其他用户的会话临时附件
            throw BusinessException.of(RetrievalErrorCode.SESSION_ATTACHMENT_DELETE_DENIED);
        }
        return doc;
    }

    /**
     * 计算当前用户在本次检索中真正有权访问的知识库 ID 与文档 ID 集合。
     *
     * @param ctx 当前用户上下文
     * @param req 混合检索查询参数
     * @return 过滤后的已授权检索范围对象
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

    /** 已授权检索过滤范围对象。 */
    private record AuthorizedSearchScope(List<UUID> kbIds, List<UUID> docIds, UUID sessionId) {
        boolean isEmpty() {
            return (kbIds == null || kbIds.isEmpty())
                    && (docIds == null || docIds.isEmpty())
                    && sessionId == null;
        }
    }

    /**
     * 规范化切块策略编码。
     *
     * @param strategy 原始切块策略名称
     * @return 规范化后的切块策略枚举名
     */
    private String normalizeStrategy(String strategy) {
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
     * 安全转换可空对象为字符串。
     *
     * @param val 待转换对象
     * @return 字符串值，入参为 {@code null} 时返回 {@code null}
     */
    private String asString(Object val) {
        return val != null ? String.valueOf(val) : null;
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
