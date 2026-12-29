package com.cudx.cloud.api.workflow.ai;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流发布版本内单个 AI 节点的生产执行与输出契约快照 DTO。
 * <p>
 * 供发布门禁（{@code cudx-platform-admin}）在评测阶段按候选包绑定的工作流版本读取生产节点配置，
 * 确保评测与生产执行使用完全一致的 {@code inputTemplate}、{@code variableTemplates}、
 * {@code enableTools}、{@code outputJson}、{@code controlledProposalOnly} 与 {@code requiredFields}。
 *
 * @param nodeId                 节点 ID
 * @param nodeName               节点名称
 * @param agentAppId             节点静态配置的 Agent 应用 ID（可为空）
 * @param agentAppCode           节点静态配置的 Agent 应用编码（可为空）
 * @param controlledProposalOnly 是否启用受控提案模式（强制关闭写工具且强制 JSON 输出）
 * @param outputJson             是否强制要求结构化 JSON 输出
 * @param enableTools            是否允许调用工具
 * @param requiredFields         生产节点强制校验的 JSON 必需字段列表
 * @param inputTemplate          节点输入模板（可为空）
 * @param variableTemplates      节点变量模板映射（可为空）
 */
public record WorkflowAiNodeContractDTO(
        String nodeId,
        String nodeName,
        UUID agentAppId,
        String agentAppCode,
        boolean controlledProposalOnly,
        boolean outputJson,
        boolean enableTools,
        List<String> requiredFields,
        String inputTemplate,
        Map<String, String> variableTemplates
) {
    /**
     * 向后兼容 9 参构造器（无节点变量模板映射时置空）。
     */
    public WorkflowAiNodeContractDTO(
            String nodeId,
            String nodeName,
            UUID agentAppId,
            String agentAppCode,
            boolean controlledProposalOnly,
            boolean outputJson,
            boolean enableTools,
            List<String> requiredFields,
            String inputTemplate
    ) {
        this(nodeId, nodeName, agentAppId, agentAppCode, controlledProposalOnly,
                outputJson, enableTools, requiredFields, inputTemplate, Map.of());
    }
}
