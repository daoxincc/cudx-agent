package com.cudx.cloud.retrieval.controller;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.dto.UploadDocumentRequest;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.pipeline.RagCapabilityRegistry;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import com.cudx.cloud.retrieval.service.WebSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 知识库文档管理与混合检索 REST 控制器。
 * <p>
 * 面向前端提供知识库摄取/检索配置、文档上传与切片详情查看、带分项耗时与精排的调试检索及能力自描述查询，
 * 同时向 {@code cudx-agent-runtime} 提供 Hybrid RAG 与联网检索能力。
 */
@Tag(name = "知识库与检索", description = "知识库维护、文档解析切片与多语言混合检索调试")
@RestController
@RequestMapping("/api/v1")
public class RetrievalController {

    private final KnowledgeBaseService kbService;
    private final WebSearchService webSearchService;
    private final RagCapabilityRegistry capabilityRegistry;

    /**
     * 构造知识库文档管理与混合检索控制器。
     *
     * @param kbService          知识库与混合检索服务
     * @param webSearchService   联网搜索与网页抓取服务
     * @param capabilityRegistry RAG 算子能力注册表
     */
    public RetrievalController(KnowledgeBaseService kbService,
                               WebSearchService webSearchService,
                               RagCapabilityRegistry capabilityRegistry) {
        this.kbService = kbService;
        this.webSearchService = webSearchService;
        this.capabilityRegistry = capabilityRegistry;
    }

    /** 新建知识库请求体 */
    public record CreateKbRequest(
            String name,
            String description,
            UUID embeddingModelId,
            UUID rerankModelId,
            String chunkStrategy,
            String chunkDelimiter,
            Integer chunkSize,
            Integer chunkOverlap,
            KbIngestionConfig ingestionConfig,
            KbRetrievalConfig retrievalConfig
    ) {}

    /** 更新知识库切块、模型与检索策略配置请求体 */
    public record UpdateKbConfigRequest(
            UUID embeddingModelId,
            UUID rerankModelId,
            String chunkStrategy,
            String chunkDelimiter,
            Integer chunkSize,
            Integer chunkOverlap,
            KbIngestionConfig ingestionConfig,
            KbRetrievalConfig retrievalConfig
    ) {}

    /** 本地文档 Hybrid RAG 检索请求体 */
    public record DocSearchRequest(
            String query,
            List<UUID> kbIds,
            List<UUID> docIds,
            UUID sessionId,
            Integer topK,
            Boolean enableRerank,
            String rerankUrl,
            Double vectorWeight,
            Double keywordWeight,
            Double minScoreThreshold,
            Integer adjacentWindow
    ) {}

    /** 联网搜索请求体 */
    public record WebSearchRequest(String query, Integer maxResults) {}

    /** 网页正文抓取请求体 */
    public record WebFetchRequest(String url, Integer maxChars) {}

    /** 查询当前检索服务已注册的 RAG 扩展算子能力清单 */
    @Operation(summary = "查询知识库解析与检索能力清单")
    @GetMapping("/rag/capabilities")
    public R<Map<String, List<RagCapabilityDescriptor>>> listRagCapabilities() {
        return R.ok(capabilityRegistry.listCapabilities());
    }

    /** 查询知识库列表 */
    @Operation(summary = "查询知识库列表")
    @GetMapping("/kb")
    public R<List<Map<String, Object>>> listKbs() {
        return R.ok(kbService.listKnowledgeBases());
    }

    /** 新建知识库 */
    @Operation(summary = "新建知识库")
    @RequirePermission({"kb:create", "kb:manage"})
    @PostMapping("/kb")
    public R<Map<String, Object>> createKb(@RequestBody CreateKbRequest req) {
        UUID id = kbService.createKnowledgeBase(new KnowledgeBaseService.CreateKbCommand(
                req.name(), req.description(), req.embeddingModelId(), req.rerankModelId(),
                req.chunkStrategy(), req.chunkDelimiter(), req.chunkSize(), req.chunkOverlap(),
                req.ingestionConfig(), req.retrievalConfig()));
        return R.ok(Map.of("id", id));
    }

    /** 更新知识库切块策略、模型与检索参数 */
    @Operation(summary = "更新知识库配置")
    @RequirePermission("kb:manage")
    @PatchMapping("/kb/{id}/config")
    public R<Void> updateKbConfig(@PathVariable("id") UUID id, @RequestBody UpdateKbConfigRequest req) {
        kbService.updateKnowledgeBaseConfig(id, new KnowledgeBaseService.UpdateKbConfigCommand(
                req.embeddingModelId(), req.rerankModelId(), req.chunkStrategy(),
                req.chunkDelimiter(), req.chunkSize(), req.chunkOverlap(),
                req.ingestionConfig(), req.retrievalConfig()));
        return R.ok();
    }

    /** 删除知识库 */
    @Operation(summary = "删除知识库")
    @RequirePermission({"kb:delete", "kb:manage"})
    @DeleteMapping("/kb/{id}")
    public R<Void> deleteKb(@PathVariable("id") UUID id) {
        kbService.deleteKnowledgeBase(id);
        return R.ok();
    }

    /** 查询指定知识库下的文档清单 */
    @Operation(summary = "查询知识库文档清单")
    @GetMapping("/kb/{id}/docs")
    public R<List<Map<String, Object>>> listKbDocs(@PathVariable("id") UUID id) {
        return R.ok(kbService.listDocuments(id));
    }

    /** 上传文档到指定知识库或会话临时附件（支持临时覆盖切块方案） */
    @Operation(summary = "上传文档并解析建索")
    @PostMapping(value = "/docs/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<Map<String, Object>> uploadDoc(
            @RequestPart("file") MultipartFile file,
            @ModelAttribute UploadDocumentRequest req) {
        return R.ok(kbService.uploadAndIndexDocument(file, req));
    }

    /** 查看指定文档的完整切片列表 */
    @Operation(summary = "查看文档切片列表")
    @GetMapping("/docs/{docId}/chunks")
    public R<List<Map<String, Object>>> listDocChunks(@PathVariable("docId") UUID docId) {
        return R.ok(kbService.listChunks(docId));
    }

    /** 删除指定文档及其切片 */
    @Operation(summary = "删除文档及切片")
    @RequirePermission({"kb:delete", "kb:manage"})
    @DeleteMapping("/docs/{docId}")
    public R<Void> deleteDoc(@PathVariable("docId") UUID docId) {
        kbService.deleteDocument(docId);
        return R.ok();
    }

    /** 执行本地文档 Hybrid RAG 混合检索（面向 Agent 工具调用） */
    @Operation(summary = "本地文档混合检索")
    @PostMapping("/search/docs")
    public R<List<CitationItem>> searchDocs(@RequestBody DocSearchRequest req) {
        return R.ok(kbService.hybridSearch(toHybridSearchQuery(req)));
    }

    /** 执行带详细分项得分与阶段耗时的 Hybrid RAG 调试检索（面向前端知识库调试台） */
    @Operation(summary = "本地文档混合检索调试")
    @PostMapping("/search/docs/debug")
    public R<Map<String, Object>> debugSearchDocs(@RequestBody DocSearchRequest req) {
        return R.ok(kbService.hybridSearchDetailed(toHybridSearchQuery(req)));
    }

    /** 将文档检索请求 DTO 转换为内部混合检索查询命令。 */
    private KnowledgeBaseService.HybridSearchQuery toHybridSearchQuery(DocSearchRequest req) {
        int topK = req.topK() != null ? req.topK() : RagConstants.DEFAULT_TOP_K;
        return new KnowledgeBaseService.HybridSearchQuery(
                req.query(), req.kbIds(), req.docIds(), req.sessionId(), topK,
                req.enableRerank(), req.rerankUrl(),
                req.vectorWeight(), req.keywordWeight(),
                req.minScoreThreshold(), req.adjacentWindow()
        );
    }

    /** 执行联网搜索 */
    @Operation(summary = "联网搜索")
    @PostMapping("/search/web")
    public R<List<CitationItem>> searchWeb(@RequestBody WebSearchRequest req) {
        int maxResults = req.maxResults() != null ? req.maxResults() : RagConstants.DEFAULT_TOP_K;
        return R.ok(webSearchService.searchWeb(req.query(), maxResults));
    }

    /** 抓取并清洗指定网页正文 */
    @Operation(summary = "抓取网页正文")
    @PostMapping("/search/fetch")
    public R<Map<String, Object>> fetchWeb(@RequestBody WebFetchRequest req) {
        int maxChars = req.maxChars() != null ? req.maxChars() : 4000;
        return R.ok(webSearchService.fetchWebPage(req.url(), maxChars));
    }
}
