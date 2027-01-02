package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.common.security.SecretCryptoUtil;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 运行期模型配置组装与数值字段规范化辅助工具。
 */
final class ModelRuntimeConfigAssembler {

    static final int DEFAULT_TIMEOUT_MS = 30000;
    static final int DEFAULT_MAX_RETRIES = 2;
    static final int DEFAULT_CONTEXT_WINDOW = 32768;

    private ModelRuntimeConfigAssembler() {
    }

    /**
     * 将数据库查询行映射为运行期模型配置对象（透明解密存储的 API Key，并在扩展参数中携带单价与超时）。
     *
     * @param row             模型与供应商关联查询结果行
     * @param secretMasterKey 凭据静态加密主密钥
     * @return 运行期完整模型配置
     */
    static ModelRuntimeConfig toRuntimeConfig(Map<String, Object> row, String secretMasterKey) {
        UUID id = toUuid(row.get("id"));
        UUID providerId = toUuid(row.get("provider_id"));
        int contextWindow = row.get("context_window") instanceof Number n ? n.intValue() : DEFAULT_CONTEXT_WINDOW;
        Integer maxOutputTokens = row.get("max_output_tokens") instanceof Number m && m.intValue() > 0
                ? m.intValue() : null;
        String storedApiKey = row.get("api_key") != null ? String.valueOf(row.get("api_key")) : null;
        String plainApiKey = SecretCryptoUtil.decrypt(storedApiKey, secretMasterKey);
        Map<String, Object> extra = new HashMap<>();
        if (row.get("input_price_per_1k") != null) {
            extra.put("inputPricePer1k", row.get("input_price_per_1k"));
        }
        if (row.get("output_price_per_1k") != null) {
            extra.put("outputPricePer1k", row.get("output_price_per_1k"));
        }
        if (row.get("cached_price_per_1k") != null) {
            extra.put("cachedPricePer1k", row.get("cached_price_per_1k"));
        }
        if (row.get("currency") != null) {
            extra.put("currency", String.valueOf(row.get("currency")));
        }
        if (row.get("timeout_ms") != null) {
            extra.put("timeoutMs", row.get("timeout_ms"));
        }
        if (row.get("max_retries") != null) {
            extra.put("maxRetries", row.get("max_retries"));
        }
        return new ModelRuntimeConfig(
                id,
                providerId,
                row.get("provider_name") != null ? String.valueOf(row.get("provider_name")) : null,
                ModelProviderType.parseOrDefault(
                        row.get("provider_type") != null ? String.valueOf(row.get("provider_type")) : null),
                row.get("base_url") != null ? String.valueOf(row.get("base_url")) : null,
                plainApiKey,
                row.get("model_name") != null ? String.valueOf(row.get("model_name")) : null,
                row.get("display_name") != null ? String.valueOf(row.get("display_name")) : null,
                ModelType.parseOrDefault(row.get("model_type") != null ? String.valueOf(row.get("model_type")) : null),
                Boolean.TRUE.equals(row.get("supports_tool_calling")),
                Boolean.TRUE.equals(row.get("supports_thinking")),
                contextWindow,
                extra,
                maxOutputTokens
        );
    }

    /**
     * 规范化可选正整数配置（空或非正数统一置为 null，表示沿用调用场景默认值）。
     *
     * @param val 原始整数配置值
     * @return 正整数或 {@code null}
     */
    static Integer normalizeOptionalPositive(Integer val) {
        return (val != null && val > 0) ? val : null;
    }

    /**
     * 规范化正整数配置。
     *
     * @param val      原始整数配置值
     * @param fallback 无效时的默认正整数值
     * @return 规范化后的正整数
     */
    static int normalizePositive(Integer val, int fallback) {
        return (val != null && val > 0) ? val : fallback;
    }

    /**
     * 规范化非负整数配置。
     *
     * @param val      原始整数配置值
     * @param fallback 无效时的默认非负整数值
     * @return 规范化后的非负整数
     */
    static int normalizeNonNegative(Integer val, int fallback) {
        return (val != null && val >= 0) ? val : fallback;
    }

    /**
     * 规范化非负单价。
     *
     * @param val 原始单价数值
     * @return 非负高精度单价，为空或为负时返回 {@link BigDecimal#ZERO}
     */
    static BigDecimal normalizePrice(BigDecimal val) {
        return (val != null && val.compareTo(BigDecimal.ZERO) >= 0) ? val : BigDecimal.ZERO;
    }

    /**
     * 规范化币种编码。
     *
     * @param currency 原始币种编码
     * @return 大写规范化后的币种编码，为空时默认返回 {@code CNY}
     */
    static String normalizeCurrency(String currency) {
        return (currency == null || currency.isBlank()) ? "CNY" : currency.trim().toUpperCase();
    }

    /**
     * 将数据库对象安全转换为 {@link UUID}。
     *
     * @param value 数据库原始字段值
     * @return 转换后的 UUID，输入为空时返回 {@code null}
     */
    private static UUID toUuid(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof UUID u ? u : UUID.fromString(value.toString());
    }
}
