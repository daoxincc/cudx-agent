package com.cudx.cloud.retrieval.controller;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import com.cudx.cloud.retrieval.service.WebSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 混合检索与联网检索 REST 控制器。
 * <p>
 * 面向前端调试台与 {@code cudx-agent-runtime} 提供本地文档 Hybrid RAG 混合检索、
 * 带分项耗时与精排详情的调试检索，以及联网搜索与网页正文抓取能力。
 */
@Tag(name = "混合与联网检索", description = "多语言混合检索、调试检索与联网搜索抓取")
@RestController
@RequestMapping("/search")
public class RetrievalController {

    private final KnowledgeBaseService kbService;
    private final WebSearchService webSearchService;

    /**
     * 构造混合检索与联网检索控制器。
     *
     * @param kbService        知识库与混合检索服务
     * @param webSearchService 联网搜索与网页抓取服务
     */
    public RetrievalController(KnowledgeBaseService kbService,
                               WebSearchService webSearchService) {
        this.kbService = kbService;
        this.webSearchService = webSearchService;
    }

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

    /** 执行本地文档 Hybrid RAG 混合检索（面向 Agent 工具调用） */
    @Operation(summary = "本地文档混合检索")
    @PostMapping("/docs")
    public R<List<CitationItem>> searchDocs(@RequestBody DocSearchRequest req) {
        return R.ok(kbService.hybridSearch(toHybridSearchQuery(req)));
    }

    /** 执行带详细分项得分与阶段耗时的 Hybrid RAG 调试检索（面向前端知识库调试台） */
    @Operation(summary = "本地文档混合检索调试")
    @PostMapping("/docs/debug")
    public R<Map<String, Object>> debugSearchDocs(@RequestBody DocSearchRequest req) {
        return R.ok(kbService.hybridSearchDetailed(toHybridSearchQuery(req)));
    }

    /**
     * 将文档检索请求 DTO 转换为内部混合检索查询命令。
     *
     * @param req 前端或工具传入的文档检索请求体
     * @return 内部混合检索查询命令对象
     */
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
    @PostMapping("/web")
    public R<List<CitationItem>> searchWeb(@RequestBody WebSearchRequest req) {
        int maxResults = req.maxResults() != null ? req.maxResults() : RagConstants.DEFAULT_TOP_K;
        return R.ok(webSearchService.searchWeb(req.query(), maxResults));
    }

    /** 抓取并清洗指定网页正文 */
    @Operation(summary = "抓取网页正文")
    @PostMapping("/fetch")
    public R<Map<String, Object>> fetchWeb(@RequestBody WebFetchRequest req) {
        int maxChars = req.maxChars() != null ? req.maxChars() : 4000;
        return R.ok(webSearchService.fetchWebPage(req.url(), maxChars));
    }
}
