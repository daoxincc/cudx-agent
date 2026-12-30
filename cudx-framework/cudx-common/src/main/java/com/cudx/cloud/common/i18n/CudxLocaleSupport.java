package com.cudx.cloud.common.i18n;

import org.springframework.context.i18n.LocaleContextHolder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 后端多语言（i18n）区域解析与动态译文回退工具类。
 * <p>
 * 默认支持 {@code zh-CN} 与 {@code en-US}，同时完整兼容任意 BCP-47 语种标签（如 {@code ja-JP}、{@code zh-TW}），
 * 供菜单、数据字典及扩展业务表的多语言 JSONB 译文解析复用。
 */
public final class CudxLocaleSupport {

    /** 默认中文语言标签 */
    public static final String DEFAULT_LOCALE = "zh-CN";

    /** 英文语言标签 */
    public static final String EN_US = "en-US";

    /** 私有构造器，禁止外部实例化 */
    private CudxLocaleSupport() {
    }

    /**
     * 获取当前请求线程绑定的 {@link Locale}（缺失时回退 {@link Locale#SIMPLIFIED_CHINESE}）。
     *
     * @return 当前区域对象
     */
    public static Locale currentLocale() {
        Locale locale = LocaleContextHolder.getLocale();
        return locale != null ? locale : Locale.SIMPLIFIED_CHINESE;
    }

    /**
     * 获取当前请求的规范化语言标签（例如 {@code zh-CN}、{@code en-US}）。
     *
     * @return 规范化 BCP-47 语言标签
     */
    public static String currentLanguageTag() {
        return normalizeLanguageTag(currentLocale());
    }

    /**
     * 解析 HTTP {@code Accept-Language} 请求头为标准 {@link Locale}（供 WebFlux 网关等无 Servlet LocaleResolver 场景使用）。
     * <p>
     * 优先匹配首个合法语言范围，英文自动归一为 {@link Locale#US}，简体中文归一为 {@link Locale#SIMPLIFIED_CHINESE}，
     * 请求头为空或格式非法时安全回退 {@link Locale#SIMPLIFIED_CHINESE}。
     *
     * @param acceptLanguage HTTP {@code Accept-Language} 请求头值
     * @return 解析后的 {@link Locale}
     */
    public static Locale parseAcceptLanguage(String acceptLanguage) {
        if (acceptLanguage == null || acceptLanguage.isBlank()) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        try {
            List<Locale.LanguageRange> ranges = Locale.LanguageRange.parse(acceptLanguage);
            if (ranges.isEmpty()) {
                return Locale.SIMPLIFIED_CHINESE;
            }
            for (Locale.LanguageRange range : ranges) {
                String tag = range.getRange();
                if (tag == null || tag.isBlank() || "*".equals(tag)) {
                    continue;
                }
                Locale parsed = Locale.forLanguageTag(tag);
                if (parsed.getLanguage() != null && !parsed.getLanguage().isBlank()) {
                    return Locale.forLanguageTag(normalizeLanguageTag(parsed));
                }
            }
        } catch (IllegalArgumentException ignored) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        return Locale.SIMPLIFIED_CHINESE;
    }

    /**
     * 将任意 {@link Locale} 规范化为标准语言标签（如 {@code en} / {@code en_GB} 归一为 {@code en-US} 以便匹配默认英文包，
     * 保留具体区域标签如 {@code zh-TW}、{@code ja-JP}）。
     *
     * @param locale 原始区域对象
     * @return 规范化语言标签
     */
    public static String normalizeLanguageTag(Locale locale) {
        if (locale == null || locale.getLanguage() == null || locale.getLanguage().isBlank()) {
            return DEFAULT_LOCALE;
        }
        String lang = locale.getLanguage().toLowerCase(Locale.ROOT);
        String country = locale.getCountry() != null ? locale.getCountry().toUpperCase(Locale.ROOT) : "";
        if ("zh".equals(lang)) {
            if ("TW".equals(country) || "HK".equals(country) || "MO".equals(country)) {
                return "zh-" + country;
            }
            return DEFAULT_LOCALE;
        }
        if ("en".equals(lang)) {
            return EN_US;
        }
        return country.isEmpty() ? lang : lang + "-" + country;
    }

    /**
     * 按当前请求语言从多语言译文映射中解析展示文案（未命中时自动回退默认文案）。
     * <p>
     * 匹配优先级：精确匹配完整标签（如 {@code en-US}）→ 匹配语言前缀（如 {@code en}）→ 回退 {@code defaultLabel}。
     *
     * @param defaultLabel 默认文案（通常为简体中文）
     * @param i18nLabels   多语言译文 Map（可为 null 或空）
     * @return 解析后的最终展示文案
     */
    public static String resolveLabel(String defaultLabel, Map<String, String> i18nLabels) {
        return resolveLabel(defaultLabel, i18nLabels, currentLanguageTag());
    }

    /**
     * 按指定语言标签从多语言译文映射中解析展示文案。
     *
     * @param defaultLabel 默认文案
     * @param i18nLabels   多语言译文 Map
     * @param languageTag  目标语言标签
     * @return 解析后的最终展示文案
     */
    public static String resolveLabel(String defaultLabel, Map<String, String> i18nLabels, String languageTag) {
        if (i18nLabels == null || i18nLabels.isEmpty() || languageTag == null || languageTag.isBlank()) {
            return defaultLabel;
        }
        String direct = i18nLabels.get(languageTag);
        if (direct != null && !direct.isBlank()) {
            return direct.trim();
        }
        String lowerTarget = languageTag.toLowerCase(Locale.ROOT);
        String langPrefix = lowerTarget.contains("-") ? lowerTarget.substring(0, lowerTarget.indexOf('-')) : lowerTarget;
        for (Map.Entry<String, String> entry : i18nLabels.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isBlank()) {
                continue;
            }
            String keyLower = entry.getKey().trim().toLowerCase(Locale.ROOT).replace('_', '-');
            if (keyLower.equals(lowerTarget) || keyLower.equals(langPrefix)) {
                return entry.getValue().trim();
            }
        }
        return defaultLabel;
    }

    /**
     * 清洗并规范化前端提交的多语言译文映射（剔除空白键/值，保留合法语种标签）。
     *
     * @param raw 原始多语言 Map
     * @return 清洗后的有序 Map
     */
    public static Map<String, String> sanitizeLabels(Map<String, String> raw) {
        Map<String, String> cleaned = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return cleaned;
        }
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String key = entry.getKey().trim().replace('_', '-');
            String val = entry.getValue().trim();
            if (!key.isEmpty() && !val.isEmpty() && key.length() <= 32) {
                cleaned.put(key, val);
            }
        }
        return cleaned;
    }
}
