package com.cudx.cloud.api.admin.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Prompt 模板服务端渲染结果 DTO。
 *
 * @param templateId           模板主键 ID
 * @param templateCode         模板唯一编码
 * @param versionId            实际使用的版本 ID
 * @param versionNo            实际使用的版本号
 * @param renderedSystemPrompt 变量替换后的系统提示词
 * @param renderedUserPrompt   变量替换后的用户提示词
 * @param modelParams          该版本推荐的模型推理参数
 * @param missingVariables     模板声明但本次未提供值的占位符列表
 */
public record PromptRenderResult(
        UUID templateId,
        String templateCode,
        UUID versionId,
        int versionNo,
        String renderedSystemPrompt,
        String renderedUserPrompt,
        Map<String, Object> modelParams,
        List<String> missingVariables
) {
    /**
     * 规范化紧凑构造，确保文本与集合字段不为 null。
     */
    public PromptRenderResult {
        renderedSystemPrompt = renderedSystemPrompt != null ? renderedSystemPrompt : "";
        renderedUserPrompt = renderedUserPrompt != null ? renderedUserPrompt : "";
        modelParams = modelParams != null ? Map.copyOf(modelParams) : Map.of();
        missingVariables = missingVariables != null ? List.copyOf(missingVariables) : List.of();
    }
}
