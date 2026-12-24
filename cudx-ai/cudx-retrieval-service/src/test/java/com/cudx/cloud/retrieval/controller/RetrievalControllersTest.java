package com.cudx.cloud.retrieval.controller;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.retrieval.dto.DocumentPageQuery;
import com.cudx.cloud.retrieval.dto.UploadDocumentRequest;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.pipeline.RagCapabilityRegistry;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import com.cudx.cloud.retrieval.service.WebSearchService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link KnowledgeBaseController}、{@link DocumentController}、{@link RetrievalController}
 * 与 {@link RagCapabilityController} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class RetrievalControllersTest {

    @Mock
    private KnowledgeBaseService kbService;
    @Mock
    private WebSearchService webSearchService;
    @Mock
    private RagCapabilityRegistry capabilityRegistry;

    @Test
    void shouldDelegateKnowledgeBaseControllerEndpoints() {
        KnowledgeBaseController controller = new KnowledgeBaseController(kbService);
        UUID kbId = UUID.randomUUID();

        when(kbService.listKnowledgeBases()).thenReturn(List.of(Map.of("id", kbId)));
        assertEquals(1, controller.listKbs().data().size());

        when(kbService.createKnowledgeBase(any())).thenReturn(kbId);
        R<Map<String, Object>> created = controller.createKb(new KnowledgeBaseController.CreateKbRequest(
                "测试库", "描述", null, null, "RECURSIVE", "", 500, 50,
                KbIngestionConfig.defaults(), KbRetrievalConfig.defaults()
        ));
        assertEquals(kbId, created.data().get("id"));

        R<Void> updated = controller.updateKbConfig(kbId, new KnowledgeBaseController.UpdateKbConfigRequest(
                null, null, "MARKDOWN", "", 600, 60, KbIngestionConfig.defaults(), KbRetrievalConfig.defaults()
        ));
        assertEquals(0, updated.code());
        verify(kbService).updateKnowledgeBaseConfig(eq(kbId), any());

        R<Void> deleted = controller.deleteKb(kbId);
        assertEquals(0, deleted.code());
        verify(kbService).deleteKnowledgeBase(kbId);

        when(kbService.listDocuments(kbId)).thenReturn(List.of(Map.of("file_name", "a.pdf")));
        assertEquals(1, controller.listKbDocs(kbId).data().size());

        DocumentPageQuery query = new DocumentPageQuery();
        when(kbService.pageDocuments(kbId, query)).thenReturn(PageResult.of(List.of(), 0L, 1L, 10L));
        assertEquals(0L, controller.pageKbDocs(kbId, query).data().total());
    }

    @Test
    void shouldDelegateDocumentControllerEndpoints() {
        DocumentController controller = new DocumentController(kbService);
        UUID docId = UUID.randomUUID();
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain", "hi".getBytes(StandardCharsets.UTF_8));
        UploadDocumentRequest req = new UploadDocumentRequest();

        when(kbService.uploadAndIndexDocument(file, req)).thenReturn(Map.of("id", docId));
        assertEquals(docId, controller.uploadDoc(file, req).data().get("id"));

        when(kbService.listChunks(docId)).thenReturn(List.of(Map.of("chunk_index", 0)));
        assertEquals(1, controller.listDocChunks(docId).data().size());

        assertEquals(0, controller.deleteDoc(docId).code());
        verify(kbService).deleteDocument(docId);
    }

    @Test
    void shouldDelegateRetrievalAndCapabilityControllerEndpoints() {
        RetrievalController controller = new RetrievalController(kbService, webSearchService);
        CitationItem docItem = new CitationItem("1", CitationSourceType.DOC, "title", "a.pdf", "snippet", 0.9);
        CitationItem webItem = new CitationItem("web-1", CitationSourceType.WEB, "Web", "https://example.com", "desc", 1.0);

        when(kbService.hybridSearch(any())).thenReturn(List.of(docItem));
        when(kbService.hybridSearchDetailed(any())).thenReturn(Map.of("items", List.of(), "metrics", Map.of()));
        when(webSearchService.searchWeb("java", 5)).thenReturn(List.of(webItem));
        when(webSearchService.fetchWebPage("https://example.com", 4000)).thenReturn(Map.of("engine", "standard"));

        RetrievalController.DocSearchRequest req = new RetrievalController.DocSearchRequest(
                "query", List.of(), List.of(), null, null, true, null, 0.6, 0.4, 0.1, 1
        );
        assertEquals(1, controller.searchDocs(req).data().size());
        assertTrue(controller.debugSearchDocs(req).data().containsKey("items"));
        assertEquals(1, controller.searchWeb(new RetrievalController.WebSearchRequest("java", null)).data().size());
        assertEquals("standard", controller.fetchWeb(new RetrievalController.WebFetchRequest("https://example.com", null)).data().get("engine"));

        RagCapabilityController capController = new RagCapabilityController(capabilityRegistry);
        when(capabilityRegistry.listCapabilities()).thenReturn(Map.of(
                "parsers", List.of(new RagCapabilityDescriptor("PARSER", "LOCAL", "本地", "d", true, Map.of()))
        ));
        assertEquals(1, capController.listRagCapabilities().data().get("parsers").size());
    }
}
