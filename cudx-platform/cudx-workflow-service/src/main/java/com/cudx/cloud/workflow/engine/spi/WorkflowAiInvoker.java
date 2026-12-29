package com.cudx.cloud.workflow.engine.spi;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流 AI 能力调用 SPI 接口。
 * <p>
 * 解耦工作流引擎核心与底层 AI 微服务实现：未来将 AI 节点执行能力拆分为独立插件包时，
 * 仅需替换该 SPI 的实现 Bean，无需改动工作流引擎与节点执行器核心代码。
 */
public interface WorkflowAiInvoker {

    /**
     * 工作流发起 AI 推理的 SPI 标准化命令（不绑定具体 AI 微服务契约类）。
     *
     * @param mode              调用模式（PROMPT / AGENT_APP / SKILL / DIRECT）
     * @param tenantId          租户标识
     * @param instanceId        流程实例 ID（用于审计追溯）
     * @param agentAppId        已发布 Agent 应用 ID
     * @param agentAppCode      已发布 Agent 应用编码
     * @param promptCode        Prompt 工坊模板编码
     * @param promptVersionId   指定 Prompt 不可变版本 ID
     * @param skillName         技能名称
     * @param systemPrompt      自定义系统提示词
     * @param userPrompt        用户输入正文
     * @param variables         已渲染后的模板变量映射
     * @param modelDefinitionId 可选覆盖对话模型 ID
     * @param kbIds             附加检索的知识库 ID 列表
     * @param toolCodes         附加允许调用的外部业务接口编码列表
     * @param enableTools       是否允许自动调用工具
     * @param outputJson        是否要求并解析结构化 JSON 结果
     */
    record WorkflowAiCommand(
            String mode,
            String tenantId,
            String instanceId,
            UUID agentAppId,
            String agentAppCode,
            String promptCode,
            UUID promptVersionId,
            String skillName,
            String systemPrompt,
            String userPrompt,
            Map<String, Object> variables,
            UUID modelDefinitionId,
            List<UUID> kbIds,
            List<String> toolCodes,
            boolean enableTools,
            boolean outputJson
    ) {}

    /**
     * 工作流 AI 推理 SPI 标准化返回结果。
     *
     * @param runId                     运行追踪 ID
     * @param modelName                 实际执行模型标识
     * @param promptVersion             实际生效的 Prompt 版本标签
     * @param content                   生成正文
     * @param structuredData            解析后的结构化 JSON 字段
     * @param citations                 检索引用来源列表
     * @param toolCalls                 工具调用摘要列表
     * @param tokenUsage                Token 消耗统计映射
     * @param estimatedCost             预估费用
     * @param resolvedAgentAppId        运行时实际解析执行的 Agent 应用 ID
     * @param resolvedAgentAppCode      运行时实际解析执行的 Agent 应用编码
     * @param resolvedAgentAppVersionId 运行时实际解析执行的 Agent 版本 ID
     */
    record WorkflowAiResult(
            String runId,
            String modelName,
            String promptVersion,
            String content,
            Map<String, Object> structuredData,
            List<Map<String, Object>> citations,
            List<Map<String, Object>> toolCalls,
            Map<String, Object> tokenUsage,
            BigDecimal estimatedCost,
            UUID resolvedAgentAppId,
            String resolvedAgentAppCode,
            UUID resolvedAgentAppVersionId
    ) {
        /** 兼容历史 9 参构造器。 */
        public WorkflowAiResult(
                String runId,
                String modelName,
                String promptVersion,
                String content,
                Map<String, Object> structuredData,
                List<Map<String, Object>> citations,
                List<Map<String, Object>> toolCalls,
                Map<String, Object> tokenUsage,
                BigDecimal estimatedCost
        ) {
            this(runId, modelName, promptVersion, content, structuredData, citations, toolCalls,
                    tokenUsage, estimatedCost, null, null, null);
        }
    }

    /**
     * 同步执行一次工作流 AI 推理任务。
     *
     * @param command SPI 调用命令
     * @return 标准化执行结果
     */
    WorkflowAiResult invoke(WorkflowAiCommand command);
}
