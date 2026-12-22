package com.cudx.cloud.api.admin.enums;

import java.util.Locale;

/**
 * 大模型供应商协议类型枚举。
 */
public enum ModelProviderType {

    /** OpenAI 兼容协议供应商。 */
    OPENAI_COMPATIBLE,

    /** 本地 Ollama 推理服务。 */
    OLLAMA,

    /** Text Embeddings Inference (TEI) 协议服务（支持 /health、/info、/embed 与 /rerank）。 */
    TEI;

    /**
     * 安全解析供应商协议类型，为空或非法时默认返回 {@link #OPENAI_COMPATIBLE}。
     *
     * @param raw 原始协议类型字符串
     * @return 解析后的供应商协议类型枚举
     */
    public static ModelProviderType parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return OPENAI_COMPATIBLE;
        }
        for (ModelProviderType item : values()) {
            if (item.name().equals(raw.trim().toUpperCase(Locale.ROOT))) {
                return item;
            }
        }
        return OPENAI_COMPATIBLE;
    }
}
