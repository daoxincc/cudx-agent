package com.cudx.cloud.retrieval.enums;

import java.util.Locale;

/**
 * 文档切片持久化存储类型枚举。
 */
public enum ChunkType {

    /** 标准独立切片（既用于建索又用于召回展示）。 */
    STANDARD,

    /** 父切片（仅作为父子分块中的大粒度上下文承载行，不参与小块重复召回）。 */
    PARENT,

    /** 子切片（用于高精度向量与词法建索，命中后通过 {@code parent_chunk_id} 回溯父块）。 */
    CHILD;

    /**
     * 安全解析切片存储类型，为空或非法时默认返回 {@link #STANDARD}。
     *
     * @param raw 原始类型字符串
     * @return 解析后的切片存储类型
     */
    public static ChunkType parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return STANDARD;
        }
        try {
            return ChunkType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return STANDARD;
        }
    }
}
