package com.cudx.cloud.common.i18n;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * {@link CudxLocaleSupport} 多语言解析与译文回退单元测试。
 */
class CudxLocaleSupportTest {

    @AfterEach
    void tearDown() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void shouldNormalizeLocaleTagsCorrectly() {
        assertEquals("zh-CN", CudxLocaleSupport.normalizeLanguageTag(Locale.SIMPLIFIED_CHINESE));
        assertEquals("zh-TW", CudxLocaleSupport.normalizeLanguageTag(Locale.TRADITIONAL_CHINESE));
        assertEquals("en-US", CudxLocaleSupport.normalizeLanguageTag(Locale.UK));
        assertEquals("en-US", CudxLocaleSupport.normalizeLanguageTag(Locale.ENGLISH));
        assertEquals("ja-JP", CudxLocaleSupport.normalizeLanguageTag(Locale.JAPAN));
    }

    @Test
    void shouldResolveLabelWithFallbackAndPrefixMatching() {
        Map<String, String> labels = Map.of("en-US", "Trace Explorer", "ja", "トレース");
        assertEquals("Trace Explorer", CudxLocaleSupport.resolveLabel("链路可观测", labels, "en-US"));
        assertEquals("トレース", CudxLocaleSupport.resolveLabel("链路可观测", labels, "ja-JP"));
        assertEquals("链路可观测", CudxLocaleSupport.resolveLabel("链路可观测", labels, "zh-CN"));

        LocaleContextHolder.setLocale(Locale.US);
        assertEquals("Trace Explorer", CudxLocaleSupport.resolveLabel("链路可观测", labels));
    }

    @Test
    void shouldSanitizeLabelsMap() {
        Map<String, String> cleaned = CudxLocaleSupport.sanitizeLabels(Map.of(
                "en_US", "  English Name  ",
                "fr-FR", "   "
        ));
        assertEquals("English Name", cleaned.get("en-US"));
        assertFalse(cleaned.containsKey("fr-FR"));
    }
}
