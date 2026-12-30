package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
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
    private final ObjectProvider<InternalAuthSigner> internalAuthSignerProvider;

    public AiRagNodeExecutor(
            @LoadBalanced RestClient.Builder builder,
            TemplateExpressionResolver expressionResolver,
            ObjectMapper objectMapper,
            ObjectProvider<InternalAuthSigner> internalAuthSignerProvider
    ) {
        this.retrievalClient = builder.clone().baseUrl("http://cudx-retrieval-service").build();
        this.expressionResolver = expressionResolver;
        this.objectMapper = objectMapper;
        this.internalAuthSignerProvider = internalAuthSignerProvider;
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

        RestClient.RequestBodySpec req = retrievalClient.post()
                .uri("/api/v1/search/docs")
                .contentType(MediaType.APPLICATION_JSON);
        attachIdentityHeaders(req, context.instance());
        String rawResponse = req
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
            log.warn("解析 AI_RAG 节点检索响应失败: nodeId={}, error={}", context.node().id(), ex.getMessage());
        }

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("query", query);
        output.put("count", citations.size());
        output.put("contextText", contextBuilder.toString().trim());
        output.put("citations", citations);
        return NodeExecutionResult.continueWith(output);
    }

    /**
     * 从配置对象中提取去空后的字符串列表。
     *
     * @param raw 原始配置值
     * @return 字符串列表
     */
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

    /**
     * 解析正整数配置并裁剪至 [1, 20] 区间，解析失败时返回默认值。
     *
     * @param raw        原始配置值
     * @param defaultVal 缺省值
     * @return 有效正整数
     */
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

    /**
     * 将对象安全转换为字符串，null 时返回空串。
     *
     * @param raw 原始对象
     * @return 非空字符串
     */
    private String asString(Object raw) {
        return raw != null ? String.valueOf(raw) : "";
    }

    /**
     * 为检索请求附加当前用户或流程实例的租户与组织数据权限请求头，确保满足下游强鉴权要求。
     *
     * @param req      下游检索 HTTP 请求构建器
     * @param instance 当前流程实例
     */
    private void attachIdentityHeaders(RestClient.RequestBodySpec req, WfInstanceEntity instance) {
        req.headers(headers -> {
            UserContext ctx = UserContextHolder.get();
            if (ctx != null && ctx.isAuthenticated()) {
                headers.set(AuthHeaderConstants.HEADER_USER_ID, ctx.userId());
                if (ctx.username() != null && !ctx.username().isBlank()) {
                    headers.set(AuthHeaderConstants.HEADER_USER_NAME, ctx.username());
                }
                if (ctx.tenantId() != null && !ctx.tenantId().isBlank()) {
                    headers.set(AuthHeaderConstants.HEADER_TENANT_ID, ctx.tenantId());
                }
                headers.set(AuthHeaderConstants.HEADER_USER_ADMIN, String.valueOf(ctx.admin()));
                if (ctx.roles() != null && !ctx.roles().isEmpty()) {
                    headers.set(AuthHeaderConstants.HEADER_USER_ROLES, String.join(",", ctx.roles()));
                }
                if (ctx.permissions() != null && !ctx.permissions().isEmpty()) {
                    headers.set(AuthHeaderConstants.HEADER_USER_PERMISSIONS, String.join(",", ctx.permissions()));
                }
                if (ctx.activeOrgId() != null && !ctx.activeOrgId().isBlank()) {
                    headers.set(AuthHeaderConstants.HEADER_ORG_ID, ctx.activeOrgId());
                }
                if (ctx.activeOrgCode() != null && !ctx.activeOrgCode().isBlank()) {
                    headers.set(AuthHeaderConstants.HEADER_ORG_CODE, ctx.activeOrgCode());
                }
                if (ctx.dataScope() != null) {
                    headers.set(AuthHeaderConstants.HEADER_DATA_SCOPE, ctx.dataScope().name());
                }
                if (ctx.allowedOrgIds() != null && !ctx.allowedOrgIds().isEmpty()) {
                    headers.set(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, String.join(",", ctx.allowedOrgIds()));
                }
            } else {
                // 后台工作流无用户上下文时严格遵循最小权限原则：仅以发起人 SELF 范围检索，禁止隐式提权为 ORG
                String tenantId = (instance != null && instance.getTenantId() != null && !instance.getTenantId().isBlank())
                        ? instance.getTenantId().trim()
                        : TenantConstants.DEFAULT_TENANT;
                String starterId = (instance != null && instance.getStarterId() != null && !instance.getStarterId().isBlank())
                        ? instance.getStarterId()
                        : "workflow-engine";
                headers.set(AuthHeaderConstants.HEADER_USER_ID, starterId);
                headers.set(AuthHeaderConstants.HEADER_TENANT_ID, tenantId);
                if (instance != null && instance.getOrgId() != null) {
                    headers.set(AuthHeaderConstants.HEADER_ORG_ID, instance.getOrgId().toString());
                }
                headers.set(AuthHeaderConstants.HEADER_DATA_SCOPE, DataScopeType.SELF.name());
            }
            AuditRequestContext auditCtx = AuditRequestContextHolder.get();
            if (auditCtx != null && auditCtx.traceId() != null && !auditCtx.traceId().isBlank()) {
                headers.set(AuthHeaderConstants.HEADER_TRACE_ID, auditCtx.traceId());
            }
            InternalAuthSigner signer = internalAuthSignerProvider != null
                    ? internalAuthSignerProvider.getIfAvailable()
                    : null;
            if (signer != null && signer.isEnabled()) {
                signer.signHeaders(headers);
            }
        });
    }
}
