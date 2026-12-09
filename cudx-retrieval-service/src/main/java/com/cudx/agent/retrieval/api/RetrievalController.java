package com.cudx.agent.retrieval.api;

import com.cudx.agent.common.api.ApiResponse;
import com.cudx.agent.common.dto.CitationItem;
import com.cudx.agent.retrieval.rag.KnowledgeBaseService;
import com.cudx.agent.retrieval.web.WebSearchService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 知识库文档管理与混合检索 REST 控制器。
 * <p>
 * 面向前端提供知识库切块配置、文档上传与切片详情查看、带分项耗时与 Rerank 的调试检索，
 * 同时向 {@code cudx-agent-runtime} 提供 Hybrid RAG 与自托管 SearXNG / Crawl4AI 联网检索能力。
 */
@RestController
@RequestMapping("/api/v1")
public class RetrievalController {

    private final KnowledgeBaseService kbService;
    private final WebSearchService webSearchService;

    public RetrievalController(KnowledgeBaseService kbService, WebSearchService webSearchService) {
        this.kbService = kbService;
        this.webSearchService = webSearchService;
    }

    /** 新建知识库请求体 */
    public record CreateKbRequest(String name, String description, String chunkStrategy,
                                  String chunkDelimiter, Integer chunkSize, Integer chunkOverlap) {}

    /** 更新知识库切块配置请求体 */
    public record UpdateKbConfigRequest(String chunkStrategy, String chunkDelimiter,
                                        Integer chunkSize, Integer chunkOverlap) {}

    /** 本地文档 Hybrid RAG 检索请求体 */
    public record DocSearchRequest(String query, List<UUID> kbIds, List<UUID> docIds, UUID sessionId,
                                   Integer topK, Boolean enableRerank, String rerankUrl) {}

    /** 联网搜索请求体 */
    public record WebSearchRequest(String query, Integer maxResults) {}

    /** 网页正文抓取请求体 */
    public record WebFetchRequest(String url, Integer maxChars) {}

    /** 查询知识库列表 */
    @GetMapping("/kb")
    public ApiResponse<List<Map<String, Object>>> listKbs() {
        return ApiResponse.ok(kbService.listKnowledgeBases());
    }

    /** 新建知识库 */
    @PostMapping("/kb")
    public ApiResponse<Map<String, Object>> createKb(@RequestBody CreateKbRequest req) {
        UUID id = kbService.createKnowledgeBase(
                req.name(), req.description(), req.chunkStrategy(),
                req.chunkDelimiter(), req.chunkSize(), req.chunkOverlap());
        return ApiResponse.ok(Map.of("id", id));
    }

    /** 更新知识库切块策略与参数 */
    @PatchMapping("/kb/{id}/config")
    public ApiResponse<Void> updateKbConfig(@PathVariable("id") UUID id, @RequestBody UpdateKbConfigRequest req) {
        kbService.updateKnowledgeBaseConfig(id, req.chunkStrategy(), req.chunkDelimiter(), req.chunkSize(), req.chunkOverlap());
        return ApiResponse.ok();
    }

    /** 删除知识库 */
    @DeleteMapping("/kb/{id}")
    public ApiResponse<Void> deleteKb(@PathVariable("id") UUID id) {
        kbService.deleteKnowledgeBase(id);
        return ApiResponse.ok();
    }

    /** 查询指定知识库下的文档清单 */
    @GetMapping("/kb/{id}/docs")
    public ApiResponse<List<Map<String, Object>>> listKbDocs(@PathVariable("id") UUID id) {
        return ApiResponse.ok(kbService.listDocuments(id));
    }

    /** 上传文档到指定知识库或会话临时附件（支持临时覆盖切块方案） */
    @PostMapping(value = "/docs/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> uploadDoc(
            @RequestPart("file") MultipartFile file,
            @RequestParam(value = "kbId", required = false) UUID kbId,
            @RequestParam(value = "sessionId", required = false) UUID sessionId,
            @RequestParam(value = "chunkStrategy", required = false) String chunkStrategy,
            @RequestParam(value = "chunkSize", required = false) Integer chunkSize,
            @RequestParam(value = "chunkOverlap", required = false) Integer chunkOverlap,
            @RequestParam(value = "chunkDelimiter", required = false) String chunkDelimiter) {
        return ApiResponse.ok(kbService.uploadAndIndexDocument(
                file, kbId, sessionId, chunkStrategy, chunkSize, chunkOverlap, chunkDelimiter));
    }

    /** 查看指定文档的完整切片列表 */
    @GetMapping("/docs/{docId}/chunks")
    public ApiResponse<List<Map<String, Object>>> listDocChunks(@PathVariable("docId") UUID docId) {
        return ApiResponse.ok(kbService.listChunks(docId));
    }

    /** 删除指定文档及其切片 */
    @DeleteMapping("/docs/{docId}")
    public ApiResponse<Void> deleteDoc(@PathVariable("docId") UUID docId) {
        kbService.deleteDocument(docId);
        return ApiResponse.ok();
    }

    /** 执行本地文档 Hybrid RAG 混合检索（面向 Agent 工具调用） */
    @PostMapping("/search/docs")
    public ApiResponse<List<CitationItem>> searchDocs(@RequestBody DocSearchRequest req) {
        int topK = req.topK() != null ? req.topK() : 5;
        boolean rerank = Boolean.TRUE.equals(req.enableRerank());
        return ApiResponse.ok(kbService.hybridSearch(
                req.query(), req.kbIds(), req.docIds(), req.sessionId(), topK, rerank, req.rerankUrl()));
    }

    /** 执行带详细分项得分与阶段耗时的 Hybrid RAG 调试检索（面向前端知识库调试台） */
    @PostMapping("/search/docs/debug")
    public ApiResponse<Map<String, Object>> debugSearchDocs(@RequestBody DocSearchRequest req) {
        int topK = req.topK() != null ? req.topK() : 5;
        boolean rerank = Boolean.TRUE.equals(req.enableRerank());
        return ApiResponse.ok(kbService.hybridSearchDetailed(
                req.query(), req.kbIds(), req.docIds(), req.sessionId(), topK, rerank, req.rerankUrl()));
    }

    /** 执行自托管 SearXNG 联网搜索 */
    @PostMapping("/search/web")
    public ApiResponse<List<CitationItem>> searchWeb(@RequestBody WebSearchRequest req) {
        int maxResults = req.maxResults() != null ? req.maxResults() : 5;
        return ApiResponse.ok(webSearchService.searchWeb(req.query(), maxResults));
    }

    /** 抓取并清洗指定网页正文 */
    @PostMapping("/search/fetch")
    public ApiResponse<Map<String, Object>> fetchWeb(@RequestBody WebFetchRequest req) {
        int maxChars = req.maxChars() != null ? req.maxChars() : 4000;
        return ApiResponse.ok(webSearchService.fetchWebPage(req.url(), maxChars));
    }
}
