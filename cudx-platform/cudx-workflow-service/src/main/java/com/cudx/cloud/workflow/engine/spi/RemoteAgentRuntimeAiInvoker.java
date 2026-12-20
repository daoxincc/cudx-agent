package com.cudx.cloud.workflow.engine.spi;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.runtime.client.AiExecutionClient;
import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.api.runtime.dto.AiToolCallRecord;
import com.cudx.cloud.api.runtime.enums.AiInvokeMode;
import com.cudx.cloud.common.api.R;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 {@code cudx-agent-runtime-api} 的默认远程 AI 执行 SPI 适配器。
 * <p>
 * 由 {@link WorkflowAiSpiConfiguration} 通过 {@code @ConditionalOnMissingBean} 条件装配，
 * 以便未来接入外部插件化 SPI 实现时无缝覆盖。
 */
public class RemoteAgentRuntimeAiInvoker implements WorkflowAiInvoker {

    private static final String CALLER_WORKFLOW = "WORKFLOW";

    private final AiExecutionClient aiExecutionClient;

    /**
     * 构造默认远程 AI 执行适配器。
     *
     * @param aiExecutionClient 智能体运行时统一内部执行客户端
     */
    public RemoteAgentRuntimeAiInvoker(AiExecutionClient aiExecutionClient) {
        this.aiExecutionClient = aiExecutionClient;
    }

    /** 将工作流 SPI 命令转换为内部契约请求并委托远程 AI 执行引擎同步执行。 */
    @Override
    public WorkflowAiResult invoke(WorkflowAiCommand cmd) {
        AiInvokeRequest req = new AiInvokeRequest(
                AiInvokeMode.parseOrDefault(cmd.mode()),
                cmd.tenantId(),
                CALLER_WORKFLOW,
                cmd.instanceId(),
                cmd.agentAppId(),
                cmd.agentAppCode(),
                cmd.promptCode(),
                cmd.promptVersionId(),
                cmd.skillName(),
                cmd.systemPrompt(),
                cmd.userPrompt(),
                cmd.variables(),
                cmd.modelDefinitionId(),
                cmd.kbIds(),
                cmd.toolCodes(),
                cmd.enableTools(),
                cmd.outputJson()
        );
        R<AiInvokeResponse> resp = aiExecutionClient.invoke(req);
        if (resp == null || resp.code() != 0 || resp.data() == null) {
            String msg = resp != null && resp.message() != null ? resp.message() : "AI 能力服务未返回有效响应";
            throw new IllegalStateException("工作流调用 AI 能力失败：" + msg);
        }
        AiInvokeResponse data = resp.data();
        Map<String, Object> tokenUsage = new LinkedHashMap<>();
        tokenUsage.put("promptTokens", data.promptTokens());
        tokenUsage.put("completionTokens", data.completionTokens());
        tokenUsage.put("cachedTokens", data.cachedTokens());
        tokenUsage.put("totalTokens", data.totalTokens());

        return new WorkflowAiResult(
                data.runId(),
                data.modelName(),
                data.promptVersion(),
                data.content(),
                data.structuredData(),
                toCitationMaps(data.citations()),
                toToolCallMaps(data.toolCalls()),
                tokenUsage,
                data.estimatedCost()
        );
    }

    /** 将引用 DTO 列表转为可写入流程上下文的通用 Map 列表。 */
    private List<Map<String, Object>> toCitationMaps(List<CitationItem> citations) {
        if (citations == null || citations.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> list = new ArrayList<>(citations.size());
        for (CitationItem item : citations) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("title", item.title());
            m.put("source", item.urlOrFileName());
            m.put("snippet", item.snippet());
            m.put("score", item.score());
            list.add(m);
        }
        return list;
    }

    /** 将工具调用记录转为可写入流程上下文的通用 Map 列表。 */
    private List<Map<String, Object>> toToolCallMaps(List<AiToolCallRecord> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> list = new ArrayList<>(toolCalls.size());
        for (AiToolCallRecord rec : toolCalls) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("toolName", rec.toolName());
            m.put("success", rec.success());
            m.put("durationMs", rec.durationMs());
            m.put("summary", rec.summary());
            list.add(m);
        }
        return list;
    }
}
