package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeMode;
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
 * AI 技能执行节点（AI_SKILL）。
 * <p>
 * 通过 {@link WorkflowAiInvoker} SPI 委托统一 AI 能力引擎加载技能中心已上线规范并执行推理，
 * 自动完成模型路由、Token 统计与审计落库。
 */
@Slf4j
@Component
public class AiSkillNodeExecutor implements NodeExecutor {

    private final WorkflowAiInvoker aiInvoker;
    private final TemplateExpressionResolver expressionResolver;

    /**
     * 构造 AI 技能执行节点执行器。
     *
     * @param aiInvoker          工作流 AI 调用 SPI
     * @param expressionResolver 流程上下文模板渲染器
     */
    public AiSkillNodeExecutor(WorkflowAiInvoker aiInvoker,
                               TemplateExpressionResolver expressionResolver) {
        this.aiInvoker = aiInvoker;
        this.expressionResolver = expressionResolver;
    }

    /** 返回支持的节点类型 {@link WorkflowNodeType#AI_SKILL}。 */
    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.AI_SKILL;
    }

    /** 执行指定技能规范推理并将结果写回流程上下文。 */
    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        String skillName = asString(config.get("skillName")).trim();
        if (skillName.isBlank()) {
            throw new IllegalArgumentException("AI 技能节点未配置技能名称（skillName）");
        }
        String inputTpl = asString(config.get("inputTemplate"));
        String userInput = expressionResolver.render(inputTpl, context.variables());
        UUID modelId = parseUuid(asString(config.get("modelDefinitionId")));
        String tenantId = resolveTenantId(context);
        String instanceId = context.instance() != null && context.instance().getId() != null
                ? context.instance().getId().toString() : "";

        WorkflowAiInvoker.WorkflowAiCommand cmd = new WorkflowAiInvoker.WorkflowAiCommand(
                WorkflowAiInvokeMode.SKILL.name(), tenantId, instanceId,
                null, null, null, null, skillName,
                null, userInput, Map.of(), modelId,
                List.of(), List.of(), false, false
        );
        WorkflowAiInvoker.WorkflowAiResult result = aiInvoker.invoke(cmd);

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("runId", result.runId());
        output.put("skillName", skillName);
        output.put("modelName", result.modelName());
        output.put("content", result.content());
        output.put("estimatedCost", result.estimatedCost());
        return NodeExecutionResult.continueWith(output, result.tokenUsage());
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
     * 安全解析模型定义 UUID。
     *
     * @param raw 模型定义 UUID 原始字符串
     * @return 解析得到的 UUID，为空或格式非法时返回 null
     */
    private UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            log.warn("AI_SKILL 节点配置中的 modelDefinitionId UUID 非法: raw={}", raw);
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
