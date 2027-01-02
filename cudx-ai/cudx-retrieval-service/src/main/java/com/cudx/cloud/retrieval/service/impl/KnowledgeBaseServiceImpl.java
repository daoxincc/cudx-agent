package com.cudx.cloud.retrieval.service.impl;

import cn.hutool.core.bean.copier.CopyOptions;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.file.client.FileBizRelationClient;
import com.cudx.cloud.api.file.client.FileObjectInternalClient;
import com.cudx.cloud.api.file.dto.FileBizUnbindRequest;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.enums.VisibilityScope;
import com.cudx.cloud.common.exception.BusinessException;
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
import com.cudx.cloud.retrieval.enums.RetrievalErrorCode;
import com.cudx.cloud.retrieval.mapper.DocumentChunkMapper;
import com.cudx.cloud.retrieval.mapper.DocumentFileMapper;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RetrievalContext;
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

import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 知识库管理与 Hybrid RAG 混合检索应用服务。
 * <p>
 * 负责知识库 CRUD、文档查询/删除/摄取门面与混合检索编排；
 * 权限范围校验与配置序列化委托至 {@link KnowledgeBaseAccessSupport}，
 * 文档摄取落库、异步解析入库及视图转换委托至 {@link KnowledgeBaseDocumentIngestSupport}，
 * 具体的结构化解析、切片增强、多语言分词与多路检索精排已解耦至 {@link IngestionPipeline} 与 {@link RetrievalPipeline}。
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
    private final RetrievalPipeline retrievalPipeline;
    private final FileBizRelationClient fileBizRelationClient;
    private final ObjectProvider<FileObjectInternalClient> fileObjectInternalClientProvider;
    private final KnowledgeBaseAccessSupport accessSupport;
    private final KnowledgeBaseDocumentIngestSupport ingestSupport;
    private TransactionTemplate transactionTemplate;

    /**
     * 注入编程式事务模板（可选，兼容轻量单元测试）。
     *
     * @param transactionTemplate Spring 编程式事务模板
     */
    @Autowired(required = false)
    public void setTransactionTemplate(TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 构造知识库管理与混合检索应用服务（含统一文件对象内部读取客户端）。
     *
     * @param kbMapper                         知识库 Mapper
     * @param docMapper                        文档文件 Mapper
     * @param chunkMapper                      文档切片 Mapper
     * @param ingestionPipeline                文档摄取管线
     * @param retrievalPipeline                混合检索管线
     * @param fileBizRelationClient            文件业务关联客户端
     * @param fileObjectInternalClientProvider 统一文件对象内部读取客户端提供者
     * @param agentAppInternalClientProvider   应用资产权限内部客户端提供者
     * @param objectMapper                     JSON 序列化工具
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
        this.retrievalPipeline = retrievalPipeline;
        this.fileBizRelationClient = fileBizRelationClient;
        this.fileObjectInternalClientProvider = fileObjectInternalClientProvider;
        this.accessSupport = new KnowledgeBaseAccessSupport(
                kbMapper, docMapper, agentAppInternalClientProvider, objectMapper);
        this.ingestSupport = new KnowledgeBaseDocumentIngestSupport(
                kbMapper, docMapper, ingestionPipeline, fileBizRelationClient,
                virtualExecutor, () -> this.transactionTemplate, accessSupport);
    }

    /**
     * 兼容构造器（供不涉及内部文件拉取的单元测试使用）。
     *
     * @param kbMapper                       知识库 Mapper
     * @param docMapper                      文档文件 Mapper
     * @param chunkMapper                    文档切片 Mapper
     * @param ingestionPipeline              文档摄取管线
     * @param retrievalPipeline              混合检索管线
     * @param fileBizRelationClient          文件业务关联客户端
     * @param agentAppInternalClientProvider 应用资产权限内部客户端提供者
     * @param objectMapper                   JSON 序列化工具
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

    /**
     * 查询当前用户有权访问的知识库统计列表。
     *
     * @return 知识库列表
     */
    @Override
    public List<Map<String, Object>> listKnowledgeBases() {
        UserContext ctx = accessSupport.requireUser();
        return accessSupport.listAccessibleKnowledgeBases(ctx);
    }

    /**
     * 新建知识库并持久化默认摄取与检索配置。
     *
     * @param cmd 新建知识库命令
     * @return 新建知识库 ID
     */
    @Override
    @DataChangeAudit("新建知识库")
    public UUID createKnowledgeBase(CreateKbCommand cmd) {
        UserContext ctx = accessSupport.requireUser();
        UUID id = UuidV7Util.nextId();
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
        entity.setChunkStrategy(ingestSupport.normalizeStrategy(cmd.chunkStrategy()));
        entity.setChunkDelimiter(cmd.chunkDelimiter() != null ? cmd.chunkDelimiter() : "");
        entity.setChunkSize(cmd.chunkSize() != null && cmd.chunkSize() >= RagConstants.MIN_CHUNK_SIZE
                ? cmd.chunkSize() : RagConstants.DEFAULT_CHUNK_SIZE);
        entity.setChunkOverlap(cmd.chunkOverlap() != null && cmd.chunkOverlap() >= 0
                ? cmd.chunkOverlap() : RagConstants.DEFAULT_CHUNK_OVERLAP);
        entity.setIngestionConfig(accessSupport.serializeJson(
                cmd.ingestionConfig() != null ? cmd.ingestionConfig() : KbIngestionConfig.defaults()));
        entity.setRetrievalConfig(accessSupport.serializeJson(
                cmd.retrievalConfig() != null ? cmd.retrievalConfig() : KbRetrievalConfig.defaults()));
        kbMapper.insert(entity);
        return id;
    }

    /**
     * 局部更新知识库向量/精排模型、切块参数与摄取/检索配置。
     *
     * @param kbId 目标知识库 ID
     * @param cmd  知识库配置更新命令
     */
    @Override
    @DataChangeAudit(value = "更新知识库配置", snapshot = true)
    public void updateKnowledgeBaseConfig(UUID kbId, UpdateKbConfigCommand cmd) {
        UserContext ctx = accessSupport.requireUser();
        accessSupport.requireManageableKb(kbId, ctx);
        LambdaUpdateWrapper<KnowledgeBaseEntity> uw = new LambdaUpdateWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getId, kbId)
                .eq(KnowledgeBaseEntity::getTenantId, ctx.tenantId())
                .set(KnowledgeBaseEntity::getUpdatedAt, OffsetDateTime.now());
        if (cmd.embeddingModelId() != null) {
            // 在同一条更新中比较数据库当前模型，切换时清空旧维度，重复保存时保留并发回填结果。
            uw.setSql("embedding_dim = CASE WHEN embedding_model_id IS DISTINCT FROM {0} THEN NULL ELSE embedding_dim END",
                    cmd.embeddingModelId());
            uw.set(KnowledgeBaseEntity::getEmbeddingModelId, cmd.embeddingModelId());
        }
        if (cmd.rerankModelId() != null) {
            uw.set(KnowledgeBaseEntity::getRerankModelId, cmd.rerankModelId());
        }
        if (cmd.chunkStrategy() != null) {
            uw.set(KnowledgeBaseEntity::getChunkStrategy, ingestSupport.normalizeStrategy(cmd.chunkStrategy()));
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
            uw.setSql("ingestion_config = CAST({0} AS jsonb)", accessSupport.serializeJson(cmd.ingestionConfig()));
        }
        if (cmd.retrievalConfig() != null) {
            uw.setSql("retrieval_config = CAST({0} AS jsonb)", accessSupport.serializeJson(cmd.retrievalConfig()));
        }
        kbMapper.update(uw);
    }

    /**
     * 级联删除知识库及其下属全部文档与切片。
     *
     * @param kbId 目标知识库 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除知识库", snapshot = true)
    public void deleteKnowledgeBase(UUID kbId) {
        UserContext ctx = accessSupport.requireUser();
        // 先获取知识库排他锁（阻止并发上传新文档），再按有序 docId 获取文档排他锁（阻止并发写入孤立切片）
        docMapper.lockKbExclusive(kbId);
        accessSupport.requireManageableKb(kbId, ctx);
        List<DocumentFileEntity> docs = docMapper.selectList(new LambdaQueryWrapper<DocumentFileEntity>()
                .select(DocumentFileEntity::getId, DocumentFileEntity::getFileObjectId)
                .eq(DocumentFileEntity::getKbId, kbId)
                .eq(DocumentFileEntity::getTenantId, ctx.tenantId())
                .orderByAsc(DocumentFileEntity::getId));
        for (DocumentFileEntity doc : docs) {
            docMapper.lockDocExclusive(doc.getId());
        }
        chunkMapper.deleteByKbId(ctx.tenantId(), kbId);
        docMapper.delete(new LambdaQueryWrapper<DocumentFileEntity>()
                .eq(DocumentFileEntity::getKbId, kbId)
                .eq(DocumentFileEntity::getTenantId, ctx.tenantId()));
        kbMapper.delete(new LambdaQueryWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getId, kbId)
                .eq(KnowledgeBaseEntity::getTenantId, ctx.tenantId()));
        unbindAfterCommit(ctx.tenantId(), docs);
    }

    /**
     * 查询知识库下的全部文档列表。
     *
     * @param kbId 目标知识库 ID
     * @return 文档列表
     */
    @Override
    public List<Map<String, Object>> listDocuments(UUID kbId) {
        UserContext ctx = accessSupport.requireUser();
        accessSupport.requireAccessibleKb(kbId, ctx);
        return docMapper.selectDocumentsByKbId(ctx.tenantId(), kbId);
    }

    /**
     * 分页查询知识库文档列表，支持关键词、解析状态与文件类型筛选。
     *
     * @param kbId  目标知识库 ID
     * @param query 分页与筛选参数
     * @return 文档分页结果
     */
    @Override
    public PageResult<Map<String, Object>> pageDocuments(UUID kbId, DocumentPageQuery query) {
        UserContext ctx = accessSupport.requireUser();
        accessSupport.requireAccessibleKb(kbId, ctx);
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
                .map(ingestSupport::toDocumentRowMap)
                .toList();
        return PageResult.of(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    /**
     * 查询指定文档下的切片列表。
     *
     * @param docId 目标文档 ID
     * @return 切片列表
     */
    @Override
    public List<Map<String, Object>> listChunks(UUID docId) {
        UserContext ctx = accessSupport.requireUser();
        accessSupport.requireAccessibleDoc(docId, ctx);
        return chunkMapper.selectChunksByDocId(ctx.tenantId(), docId);
    }

    /**
     * 删除指定文档及其切片，并尝试解绑统一文件对象关联。
     *
     * @param docId 目标文档 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除知识库文档", snapshot = true)
    public void deleteDocument(UUID docId) {
        UserContext ctx = accessSupport.requireUser();
        // 获取文档排他锁，与后台摄取写切片短事务严格串行，避免删除后残留无归属切片
        docMapper.lockDocExclusive(docId);
        DocumentFileEntity existing = accessSupport.requireManageableDoc(docId, ctx);
        chunkMapper.deleteByDocId(ctx.tenantId(), docId);
        docMapper.delete(new LambdaQueryWrapper<DocumentFileEntity>()
                .eq(DocumentFileEntity::getId, docId)
                .eq(DocumentFileEntity::getTenantId, ctx.tenantId()));
        unbindAfterCommit(ctx.tenantId(), List.of(existing));
    }

    /**
     * 删除提交后再解除源文件关联，避免本地回滚导致文档丢失文件引用。
     *
     * @param tenantId 当前租户
     * @param documents 已删除的文档
     */
    private void unbindAfterCommit(String tenantId, List<DocumentFileEntity> documents) {
        List<UUID> linkedIds = documents.stream()
                .filter(doc -> doc.getFileObjectId() != null)
                .map(DocumentFileEntity::getId)
                .toList();
        if (linkedIds.isEmpty()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            linkedIds.forEach(id -> unbindSourceFile(tenantId, id));
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            /** 逐项解除关联，单项失败不影响后续文档。 */
            @Override
            public void afterCommit() {
                linkedIds.forEach(id -> unbindSourceFile(tenantId, id));
            }
        });
    }

    /**
     * 解除指定文档的源文件关联。
     *
     * @param tenantId 当前租户
     * @param docId 文档标识
     */
    private void unbindSourceFile(String tenantId, UUID docId) {
        try {
            R<Map<String, Object>> response = fileBizRelationClient.unbindFiles(new FileBizUnbindRequest(
                    tenantId, "KB_DOCUMENT", docId.toString(), "SOURCE_FILE", null));
            if (response == null || response.code() != 0) {
                log.warn("解除知识库源文件关联未成功，租户为 {}，文档为 {}", tenantId, docId);
            }
        } catch (RuntimeException ex) {
            log.warn("解除知识库源文件关联失败，租户为 {}，文档为 {}", tenantId, docId, ex);
        }
    }

    /**
     * 上传文档文件并触发解析与建索。
     *
     * @param file 上传的文档文件
     * @param req  知识库归属与切块参数
     * @return 入库结果摘要
     */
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
        return ingestSupport.persistAndIndexBytes(fileName, bytes, req);
    }

    /**
     * 从统一文件对象服务拉取原文件字节并触发解析与建索。
     *
     * @param req 包含 fileObjectId 与切块参数的摄取请求
     * @return 入库结果摘要
     */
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
        return ingestSupport.persistAndIndexBytes(fileName, bytes, req);
    }

    /**
     * 执行混合检索并返回标准引用列表。
     *
     * @param req 混合检索查询参数
     * @return 引用项列表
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
     * 执行混合检索并返回命中切片详情与耗时指标。
     *
     * @param req 混合检索查询参数
     * @return 包含命中列表（{@code items}）与检索指标（{@code metrics}）的结果映射
     */
    @Override
    public Map<String, Object> hybridSearchDetailed(HybridSearchQuery req) {
        UserContext ctx = accessSupport.requireUser();
        String query = req.query();
        if (query == null || query.isBlank()) {
            return Map.of("items", List.of(), "metrics", Map.of("totalMs", 0L));
        }

        KnowledgeBaseAccessSupport.AuthorizedSearchScope scope = accessSupport.resolveAuthorizedSearchScope(ctx, req);
        if (scope.isEmpty()) {
            return Map.of("items", List.of(), "metrics", Map.of("totalMs", 0L));
        }

        // 加载已授权知识库实体以支持异构向量分组、动态精排模型路由及默认检索参数读取
        var configKbIds = new LinkedHashSet<>(scope.kbIds());
        configKbIds.addAll(scope.docKbIds().values());
        Map<UUID, KnowledgeBaseEntity> authorizedKbMap = accessSupport.loadAuthorizedKbMap(
                List.copyOf(configKbIds), ctx.tenantId());
        KnowledgeBaseEntity primaryKb = scope.kbIds().size() == 1 ? authorizedKbMap.get(scope.kbIds().getFirst()) : null;
        KbRetrievalConfig baseCfg = primaryKb != null
                ? accessSupport.parseRetrievalConfig(primaryKb.getRetrievalConfig())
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
        UUID rerankModelId = accessSupport.resolveRerankModelId(scope.kbIds(), authorizedKbMap);

        RetrievalContext retrievalCtx = new RetrievalContext(
                ctx, query, scope.kbIds(), scope.docIds(), scope.sessionId(), scope.docKbIds(),
                authorizedKbMap, effectiveCfg, limit, candidateLimit,
                enableRerank, req.rerankUrl(), rerankModelId
        );

        RetrievalPipeline.RetrievalResult pipelineResult = retrievalPipeline.execute(retrievalCtx);
        List<Map<String, Object>> resultItems = pipelineResult.hits().stream()
                .map(ingestSupport::toDebugItemMap)
                .toList();

        return Map.of("items", resultItems, "metrics", pipelineResult.metrics());
    }
}
