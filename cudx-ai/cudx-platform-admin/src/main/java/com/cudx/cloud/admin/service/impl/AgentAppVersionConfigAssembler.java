package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.admin.entity.AgentAppEntity;
import com.cudx.cloud.admin.entity.AgentAppVersionEntity;
import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.admin.service.impl.AgentAppVersionAssets.VersionAssets;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.PromptRuntimeConfig;
import com.cudx.cloud.api.admin.enums.AgentMode;
import com.cudx.cloud.common.util.JsonSupport;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 将 Agent 应用版本及其资产、提示词组装为运行时配置和管理视图。
 */
@Slf4j
final class AgentAppVersionConfigAssembler {

    private final PromptService promptService;
    private final ObjectMapper objectMapper;

    /**
     * 初始化版本配置组装所需的提示词与 JSON 依赖。
     *
     * @param promptService 提示词服务
     * @param objectMapper JSON 解析器
     */
    AgentAppVersionConfigAssembler(PromptService promptService, ObjectMapper objectMapper) {
        this.promptService = promptService;
        this.objectMapper = objectMapper;
    }

    /**
     * 为工作台摘要补充已发布版本的配置和资产。
     *
     * @param item 工作台应用摘要
     * @param pub 已发布版本
     * @param assets 已发布版本的资产绑定
     */
    void appendWorkspaceConfig(Map<String, Object> item, AgentAppVersionEntity pub, VersionAssets assets) {
        item.put("openingStatement", pub.getOpeningStatement());
        item.put("suggestedQuestions", parseStringList(pub.getSuggestedQuestions()));
        item.put("modelDefinitionId", pub.getModelDefinitionId());
        item.put("kbIds", assets.kbIds());
        item.put("skillNames", assets.skillNames());
        item.put("toolCodes", assets.toolCodes());
        item.put("mcpServerIds", assets.mcpServerIds());
        item.put("webSearchEnabled", extractBool(pub.getGuardrailConfig(), "webSearchEnabled", false));
        item.put("memoryEnabled", extractBool(pub.getMemoryConfig(), "enabled", true));
    }

    /**
     * 将应用与版本快照合并为运行期配置（合并绑定的 Prompt 模板正文、用户模板、模型参数与业务工具）。
     *
     * @param app    Agent 应用主实体
     * @param v      Agent 应用版本实体
     * @param assets 该版本绑定的多对多资产集合
     * @return 运行期配置快照
     */
    AgentAppRuntimeConfig toRuntimeConfig(AgentAppEntity app, AgentAppVersionEntity v, VersionAssets assets) {
        StringBuilder promptBuilder = new StringBuilder();
        String promptCode = "";
        int promptVersionNo = 0;
        String userPromptTemplate = "";
        List<String> promptVariables = List.of();
        Map<String, Object> modelParams = Map.of();
        if (v.getPromptVersionId() != null) {
            try {
                PromptRuntimeConfig pv = promptService.getByVersionId(v.getPromptVersionId(), app.getTenantId());
                promptCode = pv.code();
                promptVersionNo = pv.versionNo();
                userPromptTemplate = pv.userPromptTemplate();
                promptVariables = pv.variables();
                modelParams = pv.modelParams();
                if (pv.systemPrompt() != null && !pv.systemPrompt().isBlank()) {
                    promptBuilder.append(pv.systemPrompt().trim());
                }
            } catch (Exception ex) {
                log.warn("加载 Agent 应用关联的 Prompt 版本失败，将仅使用覆盖提示词: appId={}, promptVersionId={}, reason={}",
                        app.getId(), v.getPromptVersionId(), ex.getMessage());
            }
        }
        if (v.getSystemPromptOverride() != null && !v.getSystemPromptOverride().isBlank()) {
            if (!promptBuilder.isEmpty()) {
                promptBuilder.append("\n\n");
            }
            promptBuilder.append(v.getSystemPromptOverride().trim());
        }
        Map<String, Object> mergedModelParams = new LinkedHashMap<>(modelParams);
        Double appTemperature = extractOptionalDouble(v.getMemoryConfig(), "temperature");
        Double appTopP = extractOptionalDouble(v.getMemoryConfig(), "topP");
        if (appTemperature != null) {
            mergedModelParams.put("temperature", appTemperature);
        }
        if (appTopP != null) {
            mergedModelParams.put("topP", appTopP);
        }
        Integer contextMaxMessages = extractOptionalInt(v.getMemoryConfig(), "contextMaxMessages");
        Integer contextMaxChars = extractOptionalInt(v.getMemoryConfig(), "contextMaxChars");
        return new AgentAppRuntimeConfig(
                app.getId(),
                app.getAppCode(),
                app.getName(),
                v.getId(),
                v.getVersionNo() != null ? v.getVersionNo() : 0,
                AgentMode.parseOrDefault(app.getMode()),
                v.getModelDefinitionId(),
                promptCode,
                promptVersionNo,
                promptBuilder.toString(),
                userPromptTemplate,
                promptVariables,
                mergedModelParams,
                assets.kbIds(),
                assets.skillNames(),
                assets.toolCodes(),
                assets.mcpServerIds(),
                extractBool(v.getMemoryConfig(), "enabled", true),
                extractBool(v.getGuardrailConfig(), "webSearchEnabled", false),
                v.getOpeningStatement() != null ? v.getOpeningStatement() : "",
                parseStringList(v.getSuggestedQuestions()),
                contextMaxMessages,
                contextMaxChars
        );
    }

    /**
     * 将应用版本实体映射为前端详情对象。
     *
     * @param v      Agent 应用版本实体
     * @param assets 该版本绑定的多对多资产集合
     * @return 前端版本详情 Map
     */
    Map<String, Object> toVersionMap(AgentAppVersionEntity v, VersionAssets assets) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", v.getId());
        item.put("appId", v.getAppId());
        item.put("versionNo", v.getVersionNo());
        item.put("isDraft", Boolean.TRUE.equals(v.getDraft()));
        item.put("modelDefinitionId", v.getModelDefinitionId());
        item.put("promptVersionId", v.getPromptVersionId());
        item.put("systemPromptOverride", v.getSystemPromptOverride());
        item.put("kbIds", assets.kbIds());
        item.put("skillNames", assets.skillNames());
        item.put("toolCodes", assets.toolCodes());
        item.put("mcpServerIds", assets.mcpServerIds());
        item.put("memoryEnabled", extractBool(v.getMemoryConfig(), "enabled", true));
        item.put("webSearchEnabled", extractBool(v.getGuardrailConfig(), "webSearchEnabled", false));
        item.put("temperature", extractOptionalDouble(v.getMemoryConfig(), "temperature"));
        item.put("topP", extractOptionalDouble(v.getMemoryConfig(), "topP"));
        item.put("contextMaxMessages", extractOptionalInt(v.getMemoryConfig(), "contextMaxMessages"));
        item.put("contextMaxChars", extractOptionalInt(v.getMemoryConfig(), "contextMaxChars"));
        item.put("openingStatement", v.getOpeningStatement());
        item.put("suggestedQuestions", parseStringList(v.getSuggestedQuestions()));
        item.put("publishedAt", v.getPublishedAt());
        item.put("updatedAt", v.getUpdatedAt());
        return item;
    }

    /**
     * 解析字符串列表 JSON。
     *
     * @param json JSON 数组字符串
     * @return 解析后的字符串列表
     */
    private List<String> parseStringList(String json) {
        return JsonSupport.readStringList(objectMapper, json);
    }

    /**
     * 从 JSON 对象字符串提取布尔配置值。
     *
     * @param json     JSON 对象字符串
     * @param key      配置键名
     * @param fallback 缺失或解析失败时的默认布尔值
     * @return 提取到的布尔配置值
     */
    @SuppressWarnings("unchecked")
    private boolean extractBool(String json, String key, boolean fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json, Map.class);
            Object val = map.get(key);
            return val instanceof Boolean b ? b : fallback;
        } catch (Exception ex) {
            log.debug("解析配置布尔值失败: key={}, reason={}", key, ex.getMessage());
            return fallback;
        }
    }

    /**
     * 从 JSON 对象字符串提取可选浮点配置值。
     *
     * @param json JSON 对象字符串
     * @param key  配置键名
     * @return 提取到的双精度浮点值，缺失或解析失败时返回 {@code null}
     */
    @SuppressWarnings("unchecked")
    private Double extractOptionalDouble(String json, String key) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json, Map.class);
            Object val = map.get(key);
            if (val instanceof Number n) {
                return n.doubleValue();
            }
            return val != null ? Double.parseDouble(String.valueOf(val).trim()) : null;
        } catch (Exception ex) {
            log.debug("解析配置浮点值失败: key={}, reason={}", key, ex.getMessage());
            return null;
        }
    }

    /**
     * 从 JSON 对象字符串提取可选整数配置值。
     *
     * @param json JSON 对象字符串
     * @param key  配置键名
     * @return 提取到的整数值，缺失或解析失败时返回 {@code null}
     */
    @SuppressWarnings("unchecked")
    private Integer extractOptionalInt(String json, String key) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json, Map.class);
            Object val = map.get(key);
            if (val instanceof Number n) {
                return n.intValue();
            }
            return val != null ? Integer.parseInt(String.valueOf(val).trim()) : null;
        } catch (Exception ex) {
            log.debug("解析配置整数值失败: key={}, reason={}", key, ex.getMessage());
            return null;
        }
    }
}
