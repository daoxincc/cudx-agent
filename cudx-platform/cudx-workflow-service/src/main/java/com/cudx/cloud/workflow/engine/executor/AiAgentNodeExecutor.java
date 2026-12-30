package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeMode;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeRequestBuilder;
import com.cudx.cloud.api.workflow.ai.WorkflowAiOutputContractValidator;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import com.cudx.cloud.workflow.engine.spi.WorkflowAiInvoker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * AI 智能体应用执行节点（AI_AGENT）。
 * <p>
 * 直接复用控制面已发布的业务 Agent 应用（含绑定模型、Prompt 工坊模板、知识库与业务系统接口工具），
 * 通过 {@link WorkflowAiInvoker} SPI 执行推理并将结论、结构化字段、引用来源与工具调用记录写入流程上下文。
 */
@Slf4j
@Component
public class AiAgentNodeExecutor implements NodeExecutor {

    private final WorkflowAiInvoker aiInvoker;
    private final TemplateExpressionResolver expressionResolver;

    /**
     * 构造 AI 智能体应用执行节点执行器。
     *
     * @param aiInvoker          工作流 AI 调用 SPI
     * @param expressionResolver 流程上下文模板渲染器
     */
    public AiAgentNodeExecutor(WorkflowAiInvoker aiInvoker,
                               TemplateExpressionResolver expressionResolver) {
        this.aiInvoker = aiInvoker;
        this.expressionResolver = expressionResolver;
    }

    /** 返回支持的节点类型 {@link WorkflowNodeType#AI_AGENT}。 */
    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.AI_AGENT;
    }

    /** 加载并执行已发布 Agent 应用，回写正文、引用、工具调用及结构化 JSON 字段。 */
    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        WorkflowAiNodeContractDTO nodeContract = WorkflowAiNodeRequestBuilder.fromNodeConfig(
                context.node().id(), context.node().label(), config);
        UUID agentAppId = nodeContract.agentAppId();
        String agentAppCode = nodeContract.agentAppCode() != null ? nodeContract.agentAppCode().trim() : "";
        if (agentAppId == null && agentAppCode.isBlank()) {
            throw new IllegalArgumentException("AI 智能体节点未选择关联的已发布 Agent 应用");
        }
        // 与发布门禁评测共用 WorkflowAiNodeRequestBuilder（SSOT），确保请求参数逐字段一致
        WorkflowAiNodeRequestBuilder.BuiltNodeRequest builtReq =
                WorkflowAiNodeRequestBuilder.buildFromNodeContract(nodeContract, context.variables());
        UUID modelOverrideId = parseUuid(config.get("modelDefinitionId"));
        boolean enableTools = builtReq.enableTools();
        boolean outputJson = builtReq.outputJson();

        String tenantId = resolveTenantId(context);
        String instanceId = context.instance() != null && context.instance().getId() != null
                ? context.instance().getId().toString() : "";

        WorkflowAiInvoker.WorkflowAiCommand cmd = new WorkflowAiInvoker.WorkflowAiCommand(
                WorkflowAiInvokeMode.AGENT_APP.name(), tenantId, instanceId,
                agentAppId, agentAppCode, null, null, null,
                builtReq.systemPrompt(), builtReq.userPrompt(), builtReq.variables(), modelOverrideId,
                List.of(), List.of(), enableTools, outputJson
        );
        WorkflowAiInvoker.WorkflowAiResult result = aiInvoker.invoke(cmd);

        // JSON 契约强校验：与发布门禁评测共用 WorkflowAiOutputContractValidator（SSOT），消除双轨漂移
        WorkflowAiOutputContractValidator.ValidationResult contractResult =
                WorkflowAiOutputContractValidator.validate(outputJson, result.structuredData(), builtReq.requiredFields());
        if (!contractResult.valid()) {
            return NodeExecutionResult.failed(contractResult.message());
        }

        Map<String, Object> output = new LinkedHashMap<>();
        // 先写入模型结构化输出，再由服务端权威字段与 _serverMeta 覆盖，彻底杜绝模型输出伪造或覆盖 Agent 身份
        if (outputJson && result.structuredData() != null && !result.structuredData().isEmpty()) {
            output.putAll(result.structuredData());
        }
        String nodeExecIdStr = context.nodeExecution() != null && context.nodeExecution().getId() != null
                ? context.nodeExecution().getId().toString() : "";
        // P0：优先使用运行时实际解析执行的 Agent 身份（防止发布包冻结 Agent A 而节点仅配 Agent B 编码导致审批固化错对象）
        UUID effectiveAgentId = result.resolvedAgentAppId() != null ? result.resolvedAgentAppId() : agentAppId;
        String safeAgentAppId = effectiveAgentId != null ? effectiveAgentId.toString() : "";
        String safeAgentAppCode = (result.resolvedAgentAppCode() != null && !result.resolvedAgentAppCode().isBlank())
                ? result.resolvedAgentAppCode().trim()
                : (result.resolvedAgentAppId() != null ? "" : agentAppCode);
        String safeAgentVersionId = result.resolvedAgentAppVersionId() != null
                ? result.resolvedAgentAppVersionId().toString() : "";
        output.put("runId", result.runId());
        output.put("nodeExecutionId", nodeExecIdStr);
        output.put("agentAppId", safeAgentAppId);
        output.put("agentAppCode", safeAgentAppCode);
        if (!safeAgentVersionId.isBlank()) {
            output.put("agentAppVersionId", safeAgentVersionId);
        }
        output.put("modelName", result.modelName());
        if (result.promptVersion() != null && !result.promptVersion().isBlank()) {
            output.put("promptVersion", result.promptVersion());
        }
        output.put("text", result.content());
        output.put("content", result.content());
        output.put("citations", result.citations());
        output.put("toolCalls", result.toolCalls());
        output.put("estimatedCost", result.estimatedCost());

        Map<String, Object> serverMeta = new LinkedHashMap<>();
        serverMeta.put("agentAppId", safeAgentAppId);
        serverMeta.put("agentAppCode", safeAgentAppCode);
        serverMeta.put("agentAppVersionId", safeAgentVersionId);
        serverMeta.put("nodeExecutionId", nodeExecIdStr);
        output.put("_serverMeta", serverMeta);
        return NodeExecutionResult.continueWith(output, result.tokenUsage());
    }

    /**
     * 渲染节点附加变量映射表。
     *
     * @param raw    节点配置中的原始变量映射对象
     * @param wfVars 当前流程上下文变量映射
     * @return 渲染后的变量键值对映射
     */
    private Map<String, Object> renderVariablesMap(Object raw, Map<String, Object> wfVars) {
        if (!(raw instanceof Map<?, ?> map) || map.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String key = String.valueOf(entry.getKey()).trim();
            if (!key.isEmpty()) {
                out.put(key, expressionResolver.render(asString(entry.getValue()), wfVars));
            }
        }
        return out;
    }

    /**
     * 解析流程实例租户标识。
     *
     * @param context 节点执行上下文
     * @return 租户标识，缺失时返回默认租户标识
     */
    private String resolveTenantId(NodeExecutionContext context) {
        if (context.instance() != null && context.instance().getTenantId() != null
                && !context.instance().getTenantId().isBlank()) {
            return context.instance().getTenantId().trim();
        }
        return TenantConstants.DEFAULT_TENANT;
    }

    /**
     * 安全解析 UUID 字段。
     *
     * @param raw 原始对象值
     * @return 解析得到的 UUID，为空或格式非法时返回 null
     */
    private UUID parseUuid(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(String.valueOf(raw).trim());
        } catch (IllegalArgumentException ex) {
            log.warn("AI_AGENT 节点配置中的 UUID 非法: raw={}", raw);
            return null;
        }
    }

    /**
     * 空安全转字符串。
     *
     * @param raw 原始对象值
     * @return 非空字符串，入参为 null 时返回空字符串
     */
    private String asString(Object raw) {
        return raw != null ? String.valueOf(raw) : "";
    }
}
