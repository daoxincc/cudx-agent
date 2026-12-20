package com.cudx.cloud.api.admin.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Prompt 模板运行期版本配置快照 DTO，供跨微服务内部消费。
 *
 * @param templateId         Prompt 模板主键 ID
 * @param code               模板唯一编码（租户内唯一）
 * @param name               模板名称
 * @param versionId          当前生效或指定版本 ID
 * @param versionNo          版本号
 * @param systemPrompt       系统提示词正文（可能含 {{var}} 占位符）
 * @param userPromptTemplate 用户提示词模板（可能含 {{var}} 占位符）
 * @param variables          自动提取的变量占位符名称列表
 * @param modelParams        推荐模型推理参数（如 temperature / topP / maxTokens）
 */
public record PromptRuntimeConfig(
        UUID templateId,
        String code,
        String name,
        UUID versionId,
        int versionNo,
        String systemPrompt,
        String userPromptTemplate,
        List<String> variables,
        Map<String, Object> modelParams
) {
    /**
     * 规范化紧凑构造，保证集合字段非 null。
     */
    public PromptRuntimeConfig {
        systemPrompt = systemPrompt != null ? systemPrompt : "";
        userPromptTemplate = userPromptTemplate != null ? userPromptTemplate : "";
        variables = variables != null ? List.copyOf(variables) : List.of();
        modelParams = modelParams != null ? Map.copyOf(modelParams) : Map.of();
    }
}
