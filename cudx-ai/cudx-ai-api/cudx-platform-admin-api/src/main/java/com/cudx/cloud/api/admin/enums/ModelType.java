package com.cudx.cloud.api.admin.enums;

import java.util.Locale;

/**
 * 模型能力类型枚举。
 */
public enum ModelType {

    /** 对话生成模型。 */
    CHAT,

    /** 文本向量化模型。 */
    EMBEDDING,

    /** 检索精排模型。 */
    RERANK;

    /**
     * 安全解析模型类型，为空或非法时默认返回 {@link #CHAT}。
     *
     * @param raw 原始类型字符串
     * @return 解析后的模型类型枚举
     */
    public static ModelType parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return CHAT;
        }
        for (ModelType item : values()) {
            if (item.name().equals(raw.trim().toUpperCase(Locale.ROOT))) {
                return item;
            }
        }
        return CHAT;
    }
}
