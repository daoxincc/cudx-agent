package com.cudx.cloud.retrieval.enums;

import java.util.Locale;

/**
 * 知识库文档切块策略枚举。
 */
public enum ChunkStrategy {

    /** 递归语义切块（默认）。 */
    RECURSIVE,

    /** Markdown 标题结构切块。 */
    MARKDOWN,

    /** 段落或自定义分隔符切块。 */
    PARAGRAPH,

    /** 固定窗口切块。 */
    FIXED,

    /** 父子分块策略。 */
    PARENT_CHILD;

    /**
     * 安全解析切块策略，为空或不支持时默认回退为 {@link #RECURSIVE}。
     *
     * @param raw 原始策略字符串
     * @return 解析后的切块策略枚举
     */
    public static ChunkStrategy parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return RECURSIVE;
        }
        try {
            return ChunkStrategy.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return RECURSIVE;
        }
    }
}
