package com.cudx.cloud.runtime.model;

import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.metadata.Usage;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 大模型执行通用辅助工具（Token 缓存解析、费用核算、模板插值与结构化 JSON 提取）。
 */
public final class LlmExecutionSupport {

    private static final Logger log = LoggerFactory.getLogger(LlmExecutionSupport.class);
    /** 长度受限的安全占位符正则，防止 ReDoS */
    private static final Pattern TEMPLATE_VAR_PATTERN = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_]{1,64})\\s*\\}\\}");
    private static final BigDecimal ONE_THOUSAND = BigDecimal.valueOf(1000);

    /** 私有构造器，禁止外部实例化工具类。 */
    private LlmExecutionSupport() {}

    /**
     * 从 Spring AI {@link Usage} 原生响应对象中安全提取 Prompt 缓存命中 Token 数。
     *
     * @param usage 模型返回的 Usage 元数据
     * @return 缓存命中 Token 数（未提供时返回 0）
     */
    public static long extractCachedTokens(Usage usage) {
        if (usage == null) {
            return 0L;
        }
        Object nativeUsage = usage.getNativeUsage();
        if (nativeUsage == null) {
            return 0L;
        }
        if (nativeUsage instanceof Map<?, ?> map) {
            for (String key : List.of("prompt_cache_hit_tokens", "cached_tokens", "cache_read_input_tokens", "cachedTokens")) {
                if (map.get(key) instanceof Number n) {
                    return n.longValue();
                }
            }
            Object details = map.get("prompt_tokens_details");
            if (details == null) {
                details = map.get("promptTokensDetails");
            }
            if (details instanceof Map<?, ?> dm) {
                Object cached = dm.get("cached_tokens");
                if (cached == null) {
                    cached = dm.get("cachedTokens");
                }
                if (cached instanceof Number n) {
                    return n.longValue();
                }
            }
            return 0L;
        }
        try {
            var detailsMethod = nativeUsage.getClass().getMethod("promptTokensDetails");
            Object details = detailsMethod.invoke(nativeUsage);
            if (details != null) {
                var cachedMethod = details.getClass().getMethod("cachedTokens");
                Object cached = cachedMethod.invoke(details);
                if (cached instanceof Number n) {
                    return n.longValue();
                }
            }
        } catch (Exception ex) {
            log.debug("通过反射从 {} 提取 cachedTokens 失败: {}",
                    nativeUsage.getClass().getName(), ex.getMessage());
        }
        return 0L;
    }

    /**
     * 依据模型控制面配置的真实单价（每千 Token）核算本次推理预估费用。
     *
     * @param cfg              模型运行期配置
     * @param promptTokens     输入 Token 数
     * @param completionTokens 输出 Token 数
     * @param cachedTokens     缓存命中 Token 数
     * @return 预估费用（精度 6 位小数，非负）
     */
    public static BigDecimal computeEstimatedCost(ModelRuntimeConfig cfg,
                                                  long promptTokens,
                                                  long completionTokens,
                                                  long cachedTokens) {
        Map<String, Object> params = cfg != null ? cfg.defaultParams() : null;
        BigDecimal inputPrice = toDecimal(params != null ? params.get("inputPricePer1k") : null);
        BigDecimal outputPrice = toDecimal(params != null ? params.get("outputPricePer1k") : null);
        BigDecimal cachedPrice = toDecimal(params != null ? params.get("cachedPricePer1k") : null);
        if (inputPrice.signum() == 0 && outputPrice.signum() == 0 && cachedPrice.signum() == 0) {
            return BigDecimal.ZERO;
        }
        long uncachedPrompt = Math.max(0L, promptTokens - cachedTokens);
        BigDecimal cost = BigDecimal.valueOf(uncachedPrompt).multiply(inputPrice)
                .add(BigDecimal.valueOf(cachedTokens).multiply(cachedPrice.signum() > 0 ? cachedPrice : inputPrice))
                .add(BigDecimal.valueOf(completionTokens).multiply(outputPrice))
                .divide(ONE_THOUSAND, 6, RoundingMode.HALF_UP);
        return cost.max(BigDecimal.ZERO);
    }

    /**
     * 将模板中的 {@code {{var}}} 占位符替换为对应变量值（未匹配时保留原占位符）。
     *
     * @param template  模板文本
     * @param variables 变量映射
     * @return 渲染后文本
     */
    public static String applyTemplateVariables(String template, Map<String, Object> variables) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        if (variables == null || variables.isEmpty()) {
            return template;
        }
        Matcher matcher = TEMPLATE_VAR_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            Object val = variables.get(key);
            String replacement = val != null ? String.valueOf(val) : matcher.group(0);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 从大模型回复文本中安全提取首个最外层 JSON 对象（兼容 Markdown 代码块包裹）。
     *
     * @param raw          原始回复文本
     * @param objectMapper JSON 解析器
     * @return 解析后的键值映射；无法解析时返回空 Map
     */
    public static Map<String, Object> tryParseJsonObject(String raw, ObjectMapper objectMapper) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        String trimmed = raw.trim();
        int firstBrace = trimmed.indexOf('{');
        int lastBrace = trimmed.lastIndexOf('}');
        if (firstBrace < 0 || lastBrace <= firstBrace) {
            return Map.of();
        }
        String candidate = trimmed.substring(firstBrace, lastBrace + 1);
        try {
            return objectMapper.readValue(candidate, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("解析模型结构化 JSON 输出失败: {}", ex.getMessage());
            return Map.of();
        }
    }

    /**
     * 格式化审计用的 Prompt 版本标签（如 {@code purchase-audit:v3}）。
     *
     * @param promptCode 模板编码
     * @param versionNo  版本号
     * @return 规范化标签；编码为空时返回 null
     */
    public static String formatPromptVersion(String promptCode, int versionNo) {
        if (promptCode == null || promptCode.isBlank()) {
            return null;
        }
        return versionNo > 0 ? promptCode.trim() + ":v" + versionNo : promptCode.trim();
    }

    /**
     * 安全将对象转为非负 BigDecimal。
     *
     * @param val 原始配置值
     * @return 非负高精度数值，无效或为负时返回 {@link BigDecimal#ZERO}
     */
    private static BigDecimal toDecimal(Object val) {
        if (val == null) {
            return BigDecimal.ZERO;
        }
        try {
            BigDecimal d = val instanceof BigDecimal bd ? bd : new BigDecimal(val.toString());
            return d.signum() >= 0 ? d : BigDecimal.ZERO;
        } catch (Exception ex) {
            log.debug("解析模型价格配置失败: value={}, reason={}", val, ex.getMessage());
            return BigDecimal.ZERO;
        }
    }
}
