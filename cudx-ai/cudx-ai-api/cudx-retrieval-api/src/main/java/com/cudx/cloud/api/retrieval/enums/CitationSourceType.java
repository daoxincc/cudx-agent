package com.cudx.cloud.api.retrieval.enums;

import java.util.Locale;

/**
 * 检索引用来源类型枚举（跨 {@code cudx-retrieval-service} 与 {@code cudx-agent-runtime} 共享）。
 */
public enum CitationSourceType {

    /** 本地知识库文档切片来源。 */
    DOC,

    /** 联网实时检索网页来源。 */
    WEB;

    /**
     * 安全解析来源类型字符串，为空或非法时返回默认值。
     *
     * @param raw          原始来源类型字符串
     * @param defaultValue 默认来源类型
     * @return 解析后的来源类型枚举
     */
    public static CitationSourceType parseOrDefault(String raw, CitationSourceType defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return CitationSourceType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return defaultValue;
        }
    }
}
