package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 知识库混合检索节点执行器（AI_RAG）。
 * <p>
 * 调用 {@code cudx-retrieval-service} 的 Hybrid RAG 检索接口，将命中的文档片段拼装为 {@code contextText}
 * 与结构化 {@code citations} 写入流程上下文，供下游 {@code AI_LLM} 节点直接引用。
 */
@Slf4j
@Component
public class AiRagNodeExecutor implements NodeExecutor {

    private final RestClient retrievalClient;
    private final TemplateExpressionResolver expressionResolver;
    private final ObjectMapper objectMapper;

    public AiRagNodeExecutor(
            @LoadBalanced RestClient.Builder builder,
            TemplateExpressionResolver expressionResolver,
            ObjectMapper objectMapper
    ) {
        this.retrievalClient = builder.clone().baseUrl("http://cudx-retrieval-service").build();
        this.expressionResolver = expressionResolver;
        this.objectMapper = objectMapper;
    }

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.AI_RAG;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        String queryTpl = asString(config.get("queryTemplate"));
        String query = expressionResolver.render(queryTpl, context.variables()).trim();
        if (query.isBlank()) {
            throw new IllegalArgumentException("AI 检索节点查询表达式渲染结果为空");
        }

        List<String> kbIds = extractStringList(config.get("kbIds"));
        int topK = parsePositiveInt(config.get("topK"), 5);
        boolean enableRerank = Boolean.TRUE.equals(config.get("enableRerank"));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("query", query);
        if (!kbIds.isEmpty()) {
            payload.put("kbIds", kbIds);
        }
        payload.put("topK", topK);
        payload.put("enableRerank", enableRerank);

        String rawResponse = retrievalClient.post()
                .uri("/api/v1/search/docs")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String.class);

        List<Map<String, Object>> citations = new ArrayList<>();
        StringBuilder contextBuilder = new StringBuilder();
        try {
            JsonNode root = objectMapper.readTree(rawResponse);
            JsonNode data = root.path("data");
            if (data.isArray()) {
                int idx = 1;
                for (JsonNode item : data) {
                    String title = item.path("docTitle").asText(item.path("title").asText("参考片段" + idx));
                    String snippet = item.path("snippet").asText(item.path("content").asText(""));
                    double score = item.path("score").asDouble(0.0);
                    Map<String, Object> citation = new LinkedHashMap<>();
                    citation.put("index", idx);
                    citation.put("title", title);
                    citation.put("snippet", snippet);
                    citation.put("score", score);
                    citations.add(citation);

                    contextBuilder.append("[").append(idx).append("] ").append(title).append("\n")
                            .append(snippet).append("\n\n");
                    idx++;
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to parse retrieval response in AI_RAG node {}: {}", context.node().id(), ex.getMessage());
        }

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("query", query);
        output.put("count", citations.size());
        output.put("contextText", contextBuilder.toString().trim());
        output.put("citations", citations);
        return NodeExecutionResult.continueWith(output);
    }

    private List<String> extractStringList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (item != null && !String.valueOf(item).isBlank()) {
                result.add(String.valueOf(item).trim());
            }
        }
        return result;
    }

    private int parsePositiveInt(Object raw, int defaultVal) {
        if (raw == null) {
            return defaultVal;
        }
        try {
            int val = Integer.parseInt(String.valueOf(raw).trim());
            return Math.max(1, Math.min(val, 20));
        } catch (NumberFormatException ex) {
            return defaultVal;
        }
    }

    private String asString(Object raw) {
        return raw != null ? String.valueOf(raw) : "";
    }
}
