package com.cudx.cloud.runtime.tool;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.enums.ThoughtStepType;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.trace.AgentTraceRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 面向单次对话运行的检索工具集封装（供 Spring AI Function Calling / ReAct 自动调用）。
 * <p>
 * 按需拆分为 {@link DocTools}（本地知识库/附件 Hybrid RAG）与 {@link WebTools}（SearXNG 联网搜索与网页抓取），
 * 在工具执行前后通过回调实时向前端 SSE 推送 {@code thought_step} 与 {@code citation} 事件。
 */
public final class AgentRetrievalTools {

    private static final Logger LOG = LoggerFactory.getLogger(AgentRetrievalTools.class);

    /**
     * 私有构造方法，禁止工具类实例化。
     */
    private AgentRetrievalTools() {
    }

    /**
     * 检索工具链路的 Span 采集挂钩上下文。
     *
     * @param recorder 异步 Trace 采集器
     * @param runId    当前运行 ID
     * @param traceId  链路追踪 ID
     * @param tenantId 租户 ID
     * @param orgId    组织 ID
     */
    public record TraceHook(
            AgentTraceRecorder recorder,
            String runId,
            String traceId,
            String tenantId,
            UUID orgId
    ) {}

    /**
     * 本地知识库与会话附件混合检索工具。
     */
    public static class DocTools {
        private final RetrievalToolClient client;
        private final List<UUID> kbIds;
        private final List<UUID> docIds;
        private final UUID sessionId;
        private final Consumer<Map<String, Object>> onThoughtStep;
        private final Consumer<CitationItem> onCitation;
        private final UserContext callerContext;
        private final TraceHook traceHook;

        /**
         * 构造本地知识库与会话附件检索工具实例（无 Trace 采集）。
         */
        public DocTools(RetrievalToolClient client,
                        List<UUID> kbIds,
                        List<UUID> docIds,
                        UUID sessionId,
                        Consumer<Map<String, Object>> onThoughtStep,
                        Consumer<CitationItem> onCitation) {
            this(client, kbIds, docIds, sessionId, onThoughtStep, onCitation, null);
        }

        /**
         * 构造本地知识库与会话附件检索工具实例（支持 RAG Span 采集）。
         */
        public DocTools(RetrievalToolClient client,
                        List<UUID> kbIds,
                        List<UUID> docIds,
                        UUID sessionId,
                        Consumer<Map<String, Object>> onThoughtStep,
                        Consumer<CitationItem> onCitation,
                        TraceHook traceHook) {
            this.client = client;
            this.kbIds = kbIds;
            this.docIds = docIds;
            this.sessionId = sessionId;
            this.onThoughtStep = onThoughtStep;
            this.onCitation = onCitation;
            this.callerContext = UserContextHolder.get();
            this.traceHook = traceHook;
        }

        /**
         * 检索当前会话关联的本地知识库与上传附件。
         *
         * @param query 检索关键词或自然语言问题
         * @return 格式化后的检索命中片段文本
         */
        @Tool(name = "search_docs", description = "检索当前会话关联的本地知识库与上传附件，返回最相关的文档片段及来源。")
        public String searchDocs(
                @ToolParam(description = "用于检索知识库与附件的关键词或自然语言问题") String query) {
            String stepId = "rag-" + UUID.randomUUID().toString().substring(0, 6);
            OffsetDateTime startedAt = OffsetDateTime.now();
            onThoughtStep.accept(Map.of(
                    "stepId", stepId,
                    "type", ThoughtStepType.RAG.name(),
                    "title", "正在检索本地知识库: " + query,
                    "status", TraceStatus.RUNNING.name()
            ));
            try {
                List<CitationItem> hits = UserContextHolder.runWith(callerContext, () -> client.searchDocs(
                        new RetrievalToolClient.DocSearchQuery(query, kbIds, docIds, sessionId, 5)));
                hits.forEach(onCitation);
                recordRagSpan(query, hits, startedAt, null);
                onThoughtStep.accept(Map.of(
                        "stepId", stepId,
                        "type", ThoughtStepType.RAG.name(),
                        "title", "知识库检索完成（命中 " + hits.size() + " 个片段）",
                        "status", TraceStatus.SUCCESS.name()
                ));
                if (hits.isEmpty()) {
                    return "未在当前知识库或附件中检索到与「" + query + "」相关的内容。";
                }
                return formatCitations(hits);
            } catch (Exception ex) {
                LOG.warn("知识库检索工具调用失败: query={}, reason={}", query, ex.getMessage());
                recordRagSpan(query, List.of(), startedAt, ex.getMessage());
                onThoughtStep.accept(Map.of(
                        "stepId", stepId,
                        "type", ThoughtStepType.RAG.name(),
                        "title", "知识库检索暂不可用，请稍后重试",
                        "status", TraceStatus.ERROR.name()
                ));
                return "知识库检索暂不可用，当前无法获取知识库文档内容，请勿基于猜测作答。";
            }
        }

        /**
         * 记录知识库检索对应的 Trace Span。
         *
         * @param query     检索查询词
         * @param hits      命中的引用片段列表
         * @param startedAt 检索开始时间
         * @param errorMsg  失败时的错误信息（成功为 {@code null}）
         */
        private void recordRagSpan(String query, List<CitationItem> hits, OffsetDateTime startedAt, String errorMsg) {
            if (traceHook == null || traceHook.recorder() == null) {
                return;
            }
            OffsetDateTime endedAt = OffsetDateTime.now();
            long durationMs = Math.max(0L, endedAt.toInstant().toEpochMilli() - startedAt.toInstant().toEpochMilli());
            List<Map<String, Object>> hitSummaries = hits.stream().map(c -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("title", c.title());
                item.put("source", c.urlOrFileName());
                item.put("score", c.score());
                item.put("snippet", c.snippet());
                return item;
            }).toList();
            Map<String, Object> input = new LinkedHashMap<>();
            input.put("query", query);
            input.put("kbIds", kbIds != null ? kbIds.stream().map(UUID::toString).toList() : List.of());
            input.put("docIds", docIds != null ? docIds.stream().map(UUID::toString).toList() : List.of());
            input.put("topK", 5);

            Map<String, Object> output = new LinkedHashMap<>();
            output.put("hitCount", hits.size());
            output.put("hits", hitSummaries);

            traceHook.recorder().recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                    null, null, traceHook.runId(), traceHook.traceId(),
                    traceHook.tenantId(), traceHook.orgId(),
                    TraceSpanType.RAG_RETRIEVAL,
                    "知识库混合检索: " + (query != null ? query : ""),
                    errorMsg == null ? TraceStatus.SUCCESS : TraceStatus.ERROR,
                    startedAt, endedAt, durationMs, null,
                    null, null, 0L, 0L, 0L, BigDecimal.ZERO,
                    "search_docs", false, hits.size(),
                    errorMsg != null ? "RAG_ERROR" : null, errorMsg,
                    input, output, Map.of("topK", 5)
            ));
        }
    }

    /**
     * 自托管 SearXNG 联网搜索与网页正文抓取工具。
     */
    public static class WebTools {
        private final RetrievalToolClient client;
        private final Consumer<Map<String, Object>> onThoughtStep;
        private final Consumer<CitationItem> onCitation;
        private final UserContext callerContext;
        private final TraceHook traceHook;

        /**
         * 构造联网搜索与网页正文抓取工具实例（无 Trace 采集）。
         */
        public WebTools(RetrievalToolClient client,
                        Consumer<Map<String, Object>> onThoughtStep,
                        Consumer<CitationItem> onCitation) {
            this(client, onThoughtStep, onCitation, null);
        }

        /**
         * 构造联网搜索与网页正文抓取工具实例（支持 Tool Span 采集）。
         */
        public WebTools(RetrievalToolClient client,
                        Consumer<Map<String, Object>> onThoughtStep,
                        Consumer<CitationItem> onCitation,
                        TraceHook traceHook) {
            this.client = client;
            this.onThoughtStep = onThoughtStep;
            this.onCitation = onCitation;
            this.callerContext = UserContextHolder.get();
            this.traceHook = traceHook;
        }

        /**
         * 执行互联网实时搜索并返回格式化摘要结果。
         *
         * @param query 搜索关键词或问题
         * @return 格式化后的网页搜索结果文本
         */
        @Tool(name = "web_search", description = "使用联网搜索引擎查询最新实时信息（如天气、新闻、技术文档、实时数据），返回网页标题、链接与摘要。")
        public String webSearch(
                @ToolParam(description = "搜索关键词或问题") String query) {
            String stepId = "web-" + UUID.randomUUID().toString().substring(0, 6);
            OffsetDateTime startedAt = OffsetDateTime.now();
            onThoughtStep.accept(Map.of(
                    "stepId", stepId,
                    "type", ThoughtStepType.WEB.name(),
                    "title", "正在联网搜索: " + query,
                    "status", TraceStatus.RUNNING.name()
            ));
            try {
                List<CitationItem> hits = UserContextHolder.runWith(callerContext, () -> client.searchWeb(query, 5));
                hits.forEach(onCitation);
                recordWebSpan("web_search", Map.of("query", query != null ? query : ""),
                        Map.of("hitCount", hits.size()), startedAt, null);
                onThoughtStep.accept(Map.of(
                        "stepId", stepId,
                        "type", ThoughtStepType.WEB.name(),
                        "title", "联网搜索完成（获取 " + hits.size() + " 条网页结果）",
                        "status", TraceStatus.SUCCESS.name()
                ));
                if (hits.isEmpty()) {
                    return "联网搜索未找到与「" + query + "」相关的结果。";
                }
                return formatCitations(hits);
            } catch (Exception ex) {
                LOG.warn("联网搜索工具调用失败: query={}, reason={}", query, ex.getMessage());
                recordWebSpan("web_search", Map.of("query", query != null ? query : ""),
                        Map.of(), startedAt, ex.getMessage());
                onThoughtStep.accept(Map.of(
                        "stepId", stepId,
                        "type", ThoughtStepType.WEB.name(),
                        "title", "联网搜索暂不可用",
                        "status", TraceStatus.ERROR.name()
                ));
                return "联网搜索暂不可用，请稍后重试。";
            }
        }

        /**
         * 抓取并提取指定 URL 网页的正文内容。
         *
         * @param url 目标网页的完整 HTTP/HTTPS 链接
         * @return 提取到的网页正文内容
         */
        @Tool(name = "web_fetch", description = "抓取并阅读指定 URL 网页的正文内容，用于深入查看某条搜索结果的详细页面。")
        public String webFetch(
                @ToolParam(description = "需要抓取的完整 http/https 网页链接") String url) {
            String stepId = "fetch-" + UUID.randomUUID().toString().substring(0, 6);
            OffsetDateTime startedAt = OffsetDateTime.now();
            onThoughtStep.accept(Map.of(
                    "stepId", stepId,
                    "type", ThoughtStepType.WEB.name(),
                    "title", "正在抓取网页正文: " + url,
                    "status", TraceStatus.RUNNING.name()
            ));
            try {
                Map<String, Object> result = UserContextHolder.runWith(callerContext, () -> client.fetchWeb(url, 4000));
                String content = String.valueOf(result.getOrDefault("content", "未能提取到有效正文"));
                recordWebSpan("web_fetch", Map.of("url", url != null ? url : ""),
                        Map.of("contentLength", content.length()), startedAt, null);
                onThoughtStep.accept(Map.of(
                        "stepId", stepId,
                        "type", ThoughtStepType.WEB.name(),
                        "title", "网页正文提取完成",
                        "status", TraceStatus.SUCCESS.name()
                ));
                return content;
            } catch (Exception ex) {
                LOG.warn("网页抓取工具调用失败: url={}, reason={}", url, ex.getMessage());
                recordWebSpan("web_fetch", Map.of("url", url != null ? url : ""),
                        Map.of(), startedAt, ex.getMessage());
                onThoughtStep.accept(Map.of(
                        "stepId", stepId,
                        "type", ThoughtStepType.WEB.name(),
                        "title", "网页正文提取暂不可用",
                        "status", TraceStatus.ERROR.name()
                ));
                return "网页正文提取暂不可用，请稍后重试。";
            }
        }

        /**
         * 记录联网搜索或网页抓取工具对应的 Trace Span。
         *
         * @param toolName  工具名称
         * @param input     工具入参摘要
         * @param output    工具输出摘要
         * @param startedAt 调用开始时间
         * @param errorMsg  失败时的错误信息（成功为 {@code null}）
         */
        private void recordWebSpan(String toolName, Map<String, Object> input, Map<String, Object> output,
                                   OffsetDateTime startedAt, String errorMsg) {
            if (traceHook == null || traceHook.recorder() == null) {
                return;
            }
            OffsetDateTime endedAt = OffsetDateTime.now();
            long durationMs = Math.max(0L, endedAt.toInstant().toEpochMilli() - startedAt.toInstant().toEpochMilli());
            traceHook.recorder().recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                    null, null, traceHook.runId(), traceHook.traceId(),
                    traceHook.tenantId(), traceHook.orgId(),
                    TraceSpanType.TOOL_CALL,
                    "联网工具: " + toolName,
                    errorMsg == null ? TraceStatus.SUCCESS : TraceStatus.ERROR,
                    startedAt, endedAt, durationMs, null,
                    null, null, 0L, 0L, 0L, BigDecimal.ZERO,
                    toolName, false, null,
                    errorMsg != null ? "WEB_TOOL_ERROR" : null, errorMsg,
                    input, output, Map.of("category", CitationSourceType.WEB.name())
            ));
        }
    }

    /**
     * 将检索结果格式化为便于 LLM 阅读与标注来源的编号上下文。
     */
    public static String formatCitations(List<CitationItem> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            CitationItem c = items.get(i);
            sb.append("[").append(i + 1).append("] ")
                    .append(c.title()).append(" (").append(c.urlOrFileName()).append(")\n")
                    .append(c.snippet()).append("\n\n");
        }
        return sb.toString();
    }
}
