package com.cudx.cloud.retrieval.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.enums.AssetType;
import com.cudx.cloud.api.file.client.FileBizRelationClient;
import com.cudx.cloud.api.file.dto.FileBizUnbindRequest;
import com.cudx.cloud.api.file.client.FileObjectInternalClient;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.enums.VisibilityScope;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.retrieval.dto.DocumentPageQuery;
import com.cudx.cloud.retrieval.dto.UploadDocumentRequest;
import com.cudx.cloud.retrieval.entity.DocumentFileEntity;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.enums.DocumentParseStatus;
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
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link KnowledgeBaseServiceImpl} 知识库管理、多维鉴权、文档摄取与混合检索单元测试。
 */
@ExtendWith(MockitoExtension.class)
class KnowledgeBaseServiceImplTest {

    private static final String TENANT = "tenant-rag";
    private static final UUID ORG_A = UUID.fromString("01960000-0000-7000-8000-000000000001");
    private static final UUID ORG_B = UUID.fromString("01960000-0000-7000-8000-000000000002");

    @Mock
    private KnowledgeBaseMapper kbMapper;
    @Mock
    private DocumentFileMapper docMapper;
    @Mock
    private DocumentChunkMapper chunkMapper;
    @Mock
    private IngestionPipeline ingestionPipeline;
    @Mock
    private RetrievalPipeline retrievalPipeline;
    @Mock
    private FileBizRelationClient fileBizRelationClient;
    @Mock
    private ObjectProvider<AgentAppInternalClient> agentAppInternalClientProvider;
    @Mock
    private AgentAppInternalClient agentAppInternalClient;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private KnowledgeBaseServiceImpl service;

    @BeforeAll
    static void initMybatisMeta() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, KnowledgeBaseEntity.class);
        TableInfoHelper.initTableInfo(assistant, DocumentFileEntity.class);
    }

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(docMapper.update(any())).thenReturn(1);
        service = new KnowledgeBaseServiceImpl(
                kbMapper, docMapper, chunkMapper, ingestionPipeline, retrievalPipeline,
                fileBizRelationClient, agentAppInternalClientProvider, objectMapper
        );
    }

    @AfterEach
    void tearDown() {
        service.shutdownExecutor();
        UserContextHolder.clear();
    }

    private UserContext adminCtx() {
        return new UserContext(
                "admin-1", "admin", TENANT,
                Set.of("ADMIN"), Set.of("kb:manage", "kb:create", "kb:delete"), true,
                ORG_A.toString(), ORG_A.toString(), DataScopeType.ALL, Set.of(ORG_A.toString(), ORG_B.toString())
        );
    }

    private UserContext userCtx(String userId, DataScopeType scope, Set<String> roles, Set<String> perms) {
        return new UserContext(
                userId, userId, TENANT,
                roles, perms, false,
                ORG_A.toString(), ORG_A.toString(), scope, Set.of(ORG_A.toString())
        );
    }

    @Test
    void shouldRejectWhenUnauthenticated() {
        UserContextHolder.clear();
        assertThrows(BusinessException.class, () -> service.listKnowledgeBases());
    }

    @Test
    void shouldFilterKnowledgeBasesByVisibilityRoleGrantsAndDataScope() {
        UUID kbPrivateSelf = UUID.randomUUID();
        UUID kbPrivateOther = UUID.randomUUID();
        UUID kbTenant = UUID.randomUUID();
        UUID kbOrgAllowed = UUID.randomUUID();
        UUID kbOrgDenied = UUID.randomUUID();
        UUID kbRoleDenied = UUID.randomUUID();

        List<Map<String, Object>> rows = List.of(
                kbRow(kbPrivateSelf, ORG_A, "u1", VisibilityScope.PRIVATE.name(), "{}"),
                kbRow(kbPrivateOther, ORG_A, "u2", VisibilityScope.PRIVATE.name(), "invalid-json"),
                kbRow(kbTenant, ORG_B, "u2", VisibilityScope.TENANT.name(), null),
                kbRow(kbOrgAllowed, ORG_A, "u2", VisibilityScope.ORG.name(), "{}"),
                kbRow(kbOrgDenied, ORG_B, "u2", VisibilityScope.ORG.name(), "{}"),
                kbRow(kbRoleDenied, ORG_A, "u2", VisibilityScope.TENANT.name(), "{}")
        );

        UserContextHolder.set(userCtx("u1", DataScopeType.ORG, Set.of("ROLE_MEMBER"), Set.of()));
        when(kbMapper.selectKnowledgeBasesWithStats(TENANT)).thenReturn(rows);
        when(agentAppInternalClientProvider.getIfAvailable()).thenReturn(agentAppInternalClient);
        when(agentAppInternalClient.listAssetGrantMap(AssetType.KB.name(), TENANT))
                .thenReturn(R.ok(Map.of(kbRoleDenied.toString(), List.of("ROLE_VIP"))));

        List<Map<String, Object>> visible = service.listKnowledgeBases();
        Set<Object> visibleIds = visible.stream().map(m -> m.get("id")).collect(java.util.stream.Collectors.toSet());

        assertEquals(3, visible.size());
        assertTrue(visibleIds.contains(kbPrivateSelf));
        assertTrue(visibleIds.contains(kbTenant));
        assertTrue(visibleIds.contains(kbOrgAllowed));
        assertFalse(visibleIds.contains(kbPrivateOther));
        assertFalse(visibleIds.contains(kbOrgDenied));
        assertFalse(visibleIds.contains(kbRoleDenied));
        assertTrue(visible.getFirst().get("ingestion_config") instanceof KbIngestionConfig);
        assertTrue(visible.getFirst().get("retrieval_config") instanceof KbRetrievalConfig);
    }

    @Test
    void shouldFailClosedForNonAdminWhenGrantClientFails() {
        UUID kbId = UUID.randomUUID();
        UserContextHolder.set(userCtx("u1", DataScopeType.ALL, Set.of("USER"), Set.of()));
        when(kbMapper.selectKnowledgeBasesWithStats(TENANT))
                .thenReturn(List.of(kbRow(kbId, ORG_A, "u2", VisibilityScope.TENANT.name(), "{}")));
        when(agentAppInternalClientProvider.getIfAvailable()).thenReturn(agentAppInternalClient);
        when(agentAppInternalClient.listAssetGrantMap(AssetType.KB.name(), TENANT))
                .thenThrow(new RuntimeException("admin down"));

        List<Map<String, Object>> visible = service.listKnowledgeBases();
        assertTrue(visible.isEmpty());
    }

    @Test
    void shouldHandleSelfDataScopeVisibility() {
        UUID kbSelf = UUID.randomUUID();
        UUID kbOther = UUID.randomUUID();
        UserContextHolder.set(userCtx("u1", DataScopeType.SELF, Set.of(), Set.of()));
        when(kbMapper.selectKnowledgeBasesWithStats(TENANT)).thenReturn(List.of(
                kbRow(kbSelf, ORG_A, "u1", VisibilityScope.ORG.name(), "{}"),
                kbRow(kbOther, ORG_A, "u2", VisibilityScope.ORG.name(), "{}")
        ));
        when(agentAppInternalClientProvider.getIfAvailable()).thenReturn(null);

        List<Map<String, Object>> visible = service.listKnowledgeBases();
        assertEquals(1, visible.size());
        assertEquals(kbSelf, visible.getFirst().get("id"));
    }

    @Test
    void shouldCreateUpdateAndDeleteKnowledgeBase() {
        UserContextHolder.set(adminCtx());
        UUID embId = UUID.randomUUID();
        UUID rerankId = UUID.randomUUID();

        UUID id = service.createKnowledgeBase(new KnowledgeBaseService.CreateKbCommand(
                "产品手册库", "研发文档", embId, rerankId,
                "MARKDOWN", "##", 600, 80,
                KbIngestionConfig.defaults(), KbRetrievalConfig.defaults()
        ));
        assertNotNull(id);
        ArgumentCaptor<KnowledgeBaseEntity> captor = ArgumentCaptor.forClass(KnowledgeBaseEntity.class);
        verify(kbMapper).insert(captor.capture());
        assertEquals("MARKDOWN", captor.getValue().getChunkStrategy());
        assertEquals(600, captor.getValue().getChunkSize());
        assertEquals(80, captor.getValue().getChunkOverlap());

        KnowledgeBaseEntity existing = new KnowledgeBaseEntity();
        existing.setId(id);
        existing.setTenantId(TENANT);
        existing.setOrgId(ORG_A);
        existing.setUserId("admin-1");
        existing.setVisibilityScope(VisibilityScope.ORG.name());
        when(kbMapper.selectById(id)).thenReturn(existing);

        service.updateKnowledgeBaseConfig(id, new KnowledgeBaseService.UpdateKbConfigCommand(
                embId, rerankId, "PARENT_CHILD", "---", 800, 100,
                KbIngestionConfig.defaults(), KbRetrievalConfig.defaults()
        ));
        verify(kbMapper).update(any(LambdaUpdateWrapper.class));

        service.deleteKnowledgeBase(id);
        verify(chunkMapper).deleteByKbId(TENANT, id);
        verify(docMapper).delete(any(LambdaQueryWrapper.class));
        verify(kbMapper).delete(any(LambdaQueryWrapper.class));
    }

    /** 删除整库只在事务提交后解绑存在源文件的文档。 */
    @Test
    void deleteKnowledgeBaseUnbindsSourceFilesAfterCommit() {
        UserContextHolder.set(adminCtx());
        UUID kbId = UUID.randomUUID();
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(kbId);
        kb.setTenantId(TENANT);
        kb.setUserId("admin-1");
        kb.setOrgId(ORG_A);
        when(kbMapper.selectById(kbId)).thenReturn(kb);
        DocumentFileEntity linked = new DocumentFileEntity();
        linked.setId(UUID.randomUUID());
        linked.setFileObjectId(UUID.randomUUID());
        DocumentFileEntity plain = new DocumentFileEntity();
        plain.setId(UUID.randomUUID());
        when(docMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(linked, plain));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.deleteKnowledgeBase(kbId);
            verify(fileBizRelationClient, never()).unbindFiles(any());
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            ArgumentCaptor<FileBizUnbindRequest> request = ArgumentCaptor.forClass(FileBizUnbindRequest.class);
            verify(fileBizRelationClient).unbindFiles(request.capture());
            assertEquals(new FileBizUnbindRequest(TENANT, "KB_DOCUMENT", linked.getId().toString(),
                    "SOURCE_FILE", null), request.getValue());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** 文档删除回滚时必须保留原文件关联。 */
    @Test
    void deleteDocumentRollbackKeepsFileBinding() {
        UserContextHolder.set(adminCtx());
        DocumentFileEntity doc = new DocumentFileEntity();
        doc.setId(UUID.randomUUID());
        doc.setTenantId(TENANT);
        doc.setUserId("admin-1");
        doc.setOrgId(ORG_A);
        doc.setFileObjectId(UUID.randomUUID());
        when(docMapper.selectById(doc.getId())).thenReturn(doc);

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.deleteDocument(doc.getId());
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            verify(fileBizRelationClient, never()).unbindFiles(any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void shouldRejectCrossTenantOrForbiddenKbAccess() {
        UUID kbId = UUID.randomUUID();
        KnowledgeBaseEntity otherTenantKb = new KnowledgeBaseEntity();
        otherTenantKb.setId(kbId);
        otherTenantKb.setTenantId("other-tenant");
        otherTenantKb.setOrgId(ORG_A);
        otherTenantKb.setUserId("u2");
        otherTenantKb.setVisibilityScope(VisibilityScope.TENANT.name());

        UserContextHolder.set(userCtx("u1", DataScopeType.ORG, Set.of(), Set.of()));
        when(kbMapper.selectById(kbId)).thenReturn(otherTenantKb);
        assertThrows(BusinessException.class, () -> service.listDocuments(kbId));

        KnowledgeBaseEntity privateKb = new KnowledgeBaseEntity();
        privateKb.setId(kbId);
        privateKb.setTenantId(TENANT);
        privateKb.setOrgId(ORG_A);
        privateKb.setUserId("u2");
        privateKb.setVisibilityScope(VisibilityScope.PRIVATE.name());
        when(kbMapper.selectById(kbId)).thenReturn(privateKb);
        assertThrows(BusinessException.class, () -> service.listDocuments(kbId));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldListPageChunksAndDeleteDocuments() {
        UserContextHolder.set(adminCtx());
        UUID kbId = UUID.randomUUID();
        UUID docId = UUID.randomUUID();
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(kbId);
        kb.setTenantId(TENANT);
        kb.setOrgId(ORG_A);
        kb.setUserId("admin-1");
        kb.setVisibilityScope(VisibilityScope.ORG.name());
        when(kbMapper.selectById(kbId)).thenReturn(kb);
        when(docMapper.selectDocumentsByKbId(TENANT, kbId)).thenReturn(List.of(Map.of("id", docId)));

        assertEquals(1, service.listDocuments(kbId).size());

        DocumentFileEntity docEntity = new DocumentFileEntity();
        docEntity.setId(docId);
        docEntity.setTenantId(TENANT);
        docEntity.setKbId(kbId);
        docEntity.setFileName("guide.pdf");
        docEntity.setFileType("pdf");
        docEntity.setFileSize(1024L);
        docEntity.setParseStatus("READY");
        docEntity.setChunkCount(5);
        docEntity.setCreatedAt(OffsetDateTime.now());

        Page<DocumentFileEntity> mpPage = new Page<>(1, 10);
        mpPage.setRecords(List.of(docEntity));
        mpPage.setTotal(1L);
        when(docMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(mpPage);

        DocumentPageQuery query = new DocumentPageQuery();
        query.setPageNum(1);
        query.setPageSize(200);
        query.setKeyword("guide");
        query.setParseStatus("ready");
        query.setFileType("PDF");

        PageResult<Map<String, Object>> pageResult = service.pageDocuments(kbId, query);
        assertEquals(1L, pageResult.total());
        assertEquals("guide.pdf", pageResult.records().getFirst().get("file_name"));

        when(docMapper.selectById(docId)).thenReturn(docEntity);
        when(chunkMapper.selectChunksByDocId(TENANT, docId)).thenReturn(List.of(Map.of("chunk_index", 0)));
        assertEquals(1, service.listChunks(docId).size());

        service.deleteDocument(docId);
        verify(chunkMapper).deleteByDocId(TENANT, docId);
        verify(docMapper).delete(any(LambdaQueryWrapper.class));
    }

    @Test
    void shouldRejectAccessingOtherUserSessionDocument() {
        UserContextHolder.set(userCtx("u1", DataScopeType.ORG, Set.of(), Set.of()));
        UUID docId = UUID.randomUUID();
        DocumentFileEntity sessionDoc = new DocumentFileEntity();
        sessionDoc.setId(docId);
        sessionDoc.setTenantId(TENANT);
        sessionDoc.setKbId(null);
        sessionDoc.setUserId("u2");
        when(docMapper.selectById(docId)).thenReturn(sessionDoc);

        assertThrows(BusinessException.class, () -> service.listChunks(docId));
    }

    @Test
    void shouldSkipDimensionBackfillWhenNoChunksEmbedded() throws Exception {
        UserContextHolder.set(adminCtx());
        UUID kbId = UUID.randomUUID();
        UUID embId = UUID.randomUUID();
        UUID fileObjId = UUID.randomUUID();

        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(kbId);
        kb.setTenantId(TENANT);
        kb.setOrgId(ORG_A);
        kb.setUserId("admin-1");
        kb.setEmbeddingModelId(embId);
        kb.setEmbeddingDim(null);
        kb.setChunkStrategy("PARAGRAPH");
        kb.setChunkDelimiter("---");
        kb.setChunkSize(512);
        kb.setChunkOverlap(64);
        kb.setVisibilityScope(VisibilityScope.ORG.name());
        when(kbMapper.selectById(kbId)).thenReturn(kb);

        doThrow(new RuntimeException("file service busy")).when(fileBizRelationClient).bindFiles(any());
        when(ingestionPipeline.execute(any()))
                .thenReturn(new IngestionPipeline.IngestResult("LOCAL_STRUCTURED", 3, 4, 0, 768, 42L));

        MockMultipartFile file = new MockMultipartFile(
                "file", "spec.md", "text/markdown", "# 标题\n内容".getBytes(StandardCharsets.UTF_8)
        );
        UploadDocumentRequest req = new UploadDocumentRequest();
        req.setKbId(kbId);
        req.setFileObjectId(fileObjId);
        req.setAsyncParse(false);
        req.setChunkStrategy("MARKDOWN");
        req.setChunkDelimiter("\n\n");
        req.setChunkSize(400);
        req.setChunkOverlap(50);

        Map<String, Object> result = service.uploadAndIndexDocument(file, req);

        assertEquals(DocumentParseStatus.READY.name(), result.get("parseStatus"));
        assertEquals(4, result.get("chunkCount"));
        assertEquals(0, result.get("embeddedCount"));
        assertEquals(768, result.get("embeddingDim"));
        assertNotNull(result.get("warning"));
        verify(docMapper).insert(any(DocumentFileEntity.class));
        verify(kbMapper, never()).backfillEmbeddingDimension(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    /** 维度回填失败不能推翻已经落库的文档和切片。 */
    @Test
    void metadataFailureLeavesIndexedDocumentReady() throws Exception {
        UserContextHolder.set(adminCtx());
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(UUID.randomUUID());
        kb.setTenantId(TENANT);
        kb.setOrgId(ORG_A);
        kb.setUserId("admin-1");
        kb.setVisibilityScope(VisibilityScope.ORG.name());
        when(kbMapper.selectById(kb.getId())).thenReturn(kb);
        when(ingestionPipeline.execute(any()))
                .thenReturn(new IngestionPipeline.IngestResult("LOCAL", 1, 2, 2, 768, 5L));
        when(kbMapper.backfillEmbeddingDimension(TENANT, kb.getId(),
                new KnowledgeBaseMapper.EmbeddingSnapshot(null, null), 768))
                .thenThrow(new IllegalStateException("回填失败"));
        UploadDocumentRequest req = new UploadDocumentRequest();
        req.setKbId(kb.getId());
        req.setAsyncParse(false);
        MockMultipartFile file = new MockMultipartFile(
                "file", "test.txt", "text/plain", "正文".getBytes(StandardCharsets.UTF_8));

        Map<String, Object> result = service.uploadAndIndexDocument(file, req);

        assertEquals(DocumentParseStatus.READY.name(), result.get("parseStatus"));
        assertEquals(2, result.get("embeddedCount"));
        verify(docMapper, org.mockito.Mockito.times(2)).update(any(LambdaUpdateWrapper.class));
    }

    @Test
    void shouldSanitizeParseErrorsAndRejectMissingUploadPermission() throws Exception {
        UUID kbId = UUID.randomUUID();
        UserContextHolder.set(userCtx("u1", DataScopeType.ORG, Set.of(), Set.of()));
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain", "hi".getBytes(StandardCharsets.UTF_8));
        UploadDocumentRequest kbReq = new UploadDocumentRequest();
        kbReq.setKbId(kbId);
        assertThrows(BusinessException.class, () -> service.uploadAndIndexDocument(file, kbReq));

        // 校验上传文件读取失败分支
        MultipartFile brokenFile = mock(MultipartFile.class);
        when(brokenFile.getOriginalFilename()).thenReturn("broken");
        when(brokenFile.getBytes()).thenThrow(new IOException("disk error"));
        assertThrows(BusinessException.class, () -> service.uploadAndIndexDocument(brokenFile, new UploadDocumentRequest()));

        // 校验同步解析失败的错误脱敏分支（encrypted / invalid pdf / utf8 / fallback）
        UserContextHolder.set(adminCtx());
        UploadDocumentRequest syncSessionReq = new UploadDocumentRequest();
        syncSessionReq.setSessionId(UUID.randomUUID());
        syncSessionReq.setAsyncParse(false);

        doThrow(new RuntimeException("PDF is encrypted with password")).when(ingestionPipeline).execute(any());
        IllegalStateException ex1 = assertThrows(IllegalStateException.class,
                () -> service.uploadAndIndexDocument(file, syncSessionReq));
        assertTrue(ex1.getMessage().contains("加密"));

        doThrow(new RuntimeException("invalid pdf format")).when(ingestionPipeline).execute(any());
        IllegalStateException ex2 = assertThrows(IllegalStateException.class,
                () -> service.uploadAndIndexDocument(file, syncSessionReq));
        assertTrue(ex2.getMessage().contains("格式损坏"));

        doThrow(new RuntimeException("invalid utf8 byte 0x00")).when(ingestionPipeline).execute(any());
        IllegalStateException ex3 = assertThrows(IllegalStateException.class,
                () -> service.uploadAndIndexDocument(file, syncSessionReq));
        assertTrue(ex3.getMessage().contains("编码"));

        doThrow(BusinessException.badRequest("自定义业务错误")).when(ingestionPipeline).execute(any());
        IllegalStateException ex4 = assertThrows(IllegalStateException.class,
                () -> service.uploadAndIndexDocument(file, syncSessionReq));
        assertEquals("自定义业务错误", ex4.getMessage());
    }

    @Test
    void shouldReturnPendingImmediatelyWhenAsyncParseEnabled() throws Exception {
        UserContextHolder.set(adminCtx());
        UUID kbId = UUID.randomUUID();
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(kbId);
        kb.setTenantId(TENANT);
        kb.setOrgId(ORG_A);
        kb.setUserId("admin-1");
        kb.setVisibilityScope(VisibilityScope.ORG.name());
        when(kbMapper.selectById(kbId)).thenReturn(kb);
        CountDownLatch latch = new CountDownLatch(1);
        when(ingestionPipeline.execute(any())).thenAnswer(inv -> {
            latch.countDown();
            return new IngestionPipeline.IngestResult("LOCAL", 1, 2, 2, 768, 5L);
        });

        MockMultipartFile file = new MockMultipartFile("file", "async.txt", "text/plain", "content".getBytes(StandardCharsets.UTF_8));
        UploadDocumentRequest req = new UploadDocumentRequest();
        req.setKbId(kbId);
        req.setAsyncParse(true);

        Map<String, Object> resp = service.uploadAndIndexDocument(file, req);
        assertEquals(DocumentParseStatus.PENDING.name(), resp.get("parseStatus"));
        assertEquals(ChunkStrategy.RECURSIVE.name(), resp.get("chunkStrategy"));
        assertTrue(latch.await(3, TimeUnit.SECONDS));
    }

    @Test
    void shouldExecuteHybridSearchAndMapCitationsAndDebugItems() {
        UserContextHolder.set(adminCtx());
        UUID kbId = UUID.randomUUID();
        UUID docId = UUID.randomUUID();
        UUID rerankId = UUID.randomUUID();

        // 空查询直接返回空
        Map<String, Object> emptyRes = service.hybridSearchDetailed(
                new KnowledgeBaseService.HybridSearchQuery("  ", List.of(kbId), null, null, 5, null, null, null, null, null, null));
        assertTrue(((List<?>) emptyRes.get("items")).isEmpty());
        verify(retrievalPipeline, never()).execute(any());

        when(kbMapper.selectKnowledgeBasesWithStats(TENANT))
                .thenReturn(List.of(kbRow(kbId, ORG_A, "admin-1", VisibilityScope.ORG.name(), "{}")));
        when(agentAppInternalClientProvider.getIfAvailable()).thenReturn(null);

        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(kbId);
        kb.setTenantId(TENANT);
        kb.setRerankModelId(rerankId);
        kb.setRetrievalConfig("{\"vectorWeight\":0.7,\"keywordWeight\":0.3,\"minScoreThreshold\":0.1,\"adjacentWindow\":1,\"rerankEnabled\":true}");
        when(kbMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(kb));

        DocumentFileEntity doc = new DocumentFileEntity();
        doc.setId(docId);
        doc.setTenantId(TENANT);
        doc.setKbId(kbId);
        when(docMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(doc));

        ScoredChunk hit = new ScoredChunk();
        hit.setChunkId(UUID.randomUUID().toString());
        hit.setDocId(docId.toString());
        hit.setFileName("manual.pdf");
        hit.setChunkIndex(2);
        hit.setChunkType(ChunkType.CHILD);
        hit.setChunkMode("PARENT_CHILD");
        hit.setParentIndex(0);
        hit.setParentContent("父级完整段落内容，长度测试".repeat(40));
        hit.setContent("命中的子切片");
        hit.setPageNo(3);
        hit.setHeadingPath("第1章 > 架构");
        hit.setFinalScore(0.87654);
        hit.setNormalizedRrf(0.65432);
        hit.setVectorScore(0.91234);
        hit.setKeywordScore(0.45678);
        hit.setRerankScore(0.88888);

        when(retrievalPipeline.execute(any(RetrievalContext.class)))
                .thenReturn(new RetrievalPipeline.RetrievalResult(List.of(hit), Map.of("totalMs", 15L)));

        List<CitationItem> citations = service.hybridSearch(new KnowledgeBaseService.HybridSearchQuery(
                "架构设计", List.of(kbId), List.of(docId), null, 5, null, null, null, null, null, null));

        assertEquals(1, citations.size());
        assertTrue(citations.getFirst().title().contains("manual.pdf"));
        assertTrue(citations.getFirst().title().contains("父块 #1"));
        assertTrue(citations.getFirst().title().contains("P3"));
        assertEquals(0.8765, citations.getFirst().score(), 1e-4);
        assertTrue(citations.getFirst().snippet().endsWith("..."));

        // 仅选择文档时应加载其模型配置，但不应把所属知识库作为召回范围。
        service.hybridSearchDetailed(new KnowledgeBaseService.HybridSearchQuery(
                "架构", List.of(), List.of(docId), null, 5, false, null, null, null, null, null));
        var contexts = ArgumentCaptor.forClass(RetrievalContext.class);
        verify(retrievalPipeline, times(2)).execute(contexts.capture());
        var selected = contexts.getValue();
        assertTrue(selected.effectiveKbIds().isEmpty());
        assertEquals(List.of(docId), selected.effectiveDocIds());
        assertEquals(Map.of(docId, kbId), selected.docKbIds());
        assertEquals(kb, selected.authorizedKbMap().get(kbId));

        // 无权限 scope 直接返回空
        when(kbMapper.selectKnowledgeBasesWithStats(TENANT)).thenReturn(List.of());
        Map<String, Object> unauthorizedRes = service.hybridSearchDetailed(
                new KnowledgeBaseService.HybridSearchQuery("架构", List.of(UUID.randomUUID()), null, null, 5, false, null, null, null, null, null));
        assertTrue(((List<?>) unauthorizedRes.get("items")).isEmpty());
        verify(retrievalPipeline, times(2)).execute(any());
    }

    @Test
    @DisplayName("基于 fileObjectId 触发文档解析建索应拉取原文件并支持删除时解绑关联")
    @SuppressWarnings("unchecked")
    void ingestFromFileObject_andDeleteUnbindsFile() throws Exception {
        UserContextHolder.set(adminCtx());
        FileObjectInternalClient fileObjClient = org.mockito.Mockito.mock(FileObjectInternalClient.class);
        ObjectProvider<FileObjectInternalClient> fileObjProvider = org.mockito.Mockito.mock(ObjectProvider.class);
        when(fileObjProvider.getIfAvailable()).thenReturn(fileObjClient);

        KnowledgeBaseServiceImpl svc = new KnowledgeBaseServiceImpl(
                kbMapper, docMapper, chunkMapper, ingestionPipeline, retrievalPipeline,
                fileBizRelationClient, fileObjProvider, agentAppInternalClientProvider, objectMapper);

        UUID fileObjId = UUID.randomUUID();
        FileObjectVO meta = new FileObjectVO(
                fileObjId, TENANT, "cudx-files", "k", "guide.md", "md", "text/markdown", 12L,
                "sha", "KB_DOC", "PRIVATE", "READY", "admin-1", "admin", null, null, null, null);
        when(fileObjClient.getFile(fileObjId)).thenReturn(R.ok(meta));
        when(fileObjClient.downloadBytes(fileObjId)).thenReturn("# Hello RAG".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(ingestionPipeline.execute(any())).thenReturn(new IngestionPipeline.IngestResult(
                "LOCAL_STRUCTURED", 1, 1, 0, 1024, 5L));

        UploadDocumentRequest req = new UploadDocumentRequest();
        req.setFileObjectId(fileObjId);
        req.setAsyncParse(false);

        Map<String, Object> result = svc.ingestFromFileObject(req);
        assertEquals("guide.md", result.get("fileName"));
        verify(fileBizRelationClient).bindFiles(any());

        UUID docId = UUID.randomUUID();
        DocumentFileEntity storedDoc = new DocumentFileEntity();
        storedDoc.setId(docId);
        storedDoc.setTenantId(TENANT);
        storedDoc.setOrgId(ORG_A);
        storedDoc.setUserId("admin-1");
        storedDoc.setFileObjectId(fileObjId);
        when(docMapper.selectById(docId)).thenReturn(storedDoc);

        svc.deleteDocument(docId);
        verify(fileBizRelationClient).unbindFiles(any());
    }

    private Map<String, Object> kbRow(UUID id, UUID orgId, String userId, String visibility, String configJson) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("org_id", orgId);
        row.put("user_id", userId);
        row.put("visibility_scope", visibility);
        row.put("ingestion_config", configJson);
        row.put("retrieval_config", configJson);
        return row;
    }
}
