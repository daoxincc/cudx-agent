package com.cudx.cloud.runtime.model;

import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 大模型执行辅助工具单元测试（模板渲染、JSON 提取、费用核算与版本标识）。
 */
class LlmExecutionSupportTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void applyTemplateVariablesShouldReplaceMatchedAndKeepUnmatched() {
        String rendered = LlmExecutionSupport.applyTemplateVariables(
                "采购物品：{{ itemName }}，金额：{{amount}}，未知：{{missing}}",
                Map.of("itemName", "服务器", "amount", 15000)
        );
        assertEquals("采购物品：服务器，金额：15000，未知：{{missing}}", rendered);
    }

    @Test
    void tryParseJsonObjectShouldExtractJsonInsideMarkdownFence() {
        String raw = "审核意见如下：\n```json\n{\"riskLevel\":\"HIGH\",\"score\":90}\n```";
        Map<String, Object> parsed = LlmExecutionSupport.tryParseJsonObject(raw, objectMapper);
        assertEquals("HIGH", parsed.get("riskLevel"));
        assertEquals(90, parsed.get("score"));
    }

    @Test
    void computeEstimatedCostShouldCalculateUncachedCachedAndOutputCost() {
        ModelRuntimeConfig cfg = new ModelRuntimeConfig(
                UUID.randomUUID(), UUID.randomUUID(), "DeepSeek",
                ModelProviderType.OPENAI_COMPATIBLE, "https://api.example.com", "key",
                "deepseek-chat", "DeepSeek Chat", ModelType.CHAT, true, true, 64000,
                Map.of("inputPricePer1k", "0.002", "cachedPricePer1k", "0.0005", "outputPricePer1k", "0.008")
        );
        BigDecimal cost = LlmExecutionSupport.computeEstimatedCost(cfg, 2000L, 1000L, 1000L);
        assertEquals(0, new BigDecimal("0.010500").compareTo(cost));
    }

    @Test
    void formatPromptVersionShouldFormatOrReturnNull() {
        assertEquals("purchase-audit:v3", LlmExecutionSupport.formatPromptVersion("purchase-audit", 3));
        assertEquals("purchase-audit", LlmExecutionSupport.formatPromptVersion("purchase-audit", 0));
        assertNull(LlmExecutionSupport.formatPromptVersion("  ", 2));
        assertTrue(LlmExecutionSupport.tryParseJsonObject("纯文本无JSON", objectMapper).isEmpty());
    }
}
