package com.cudx.cloud.retrieval.enums;

import java.util.Locale;

/**
 * 文档解析模式枚举（为未来接入外部高精度版面解析引擎预留路由维度）。
 */
public enum ParseMode {

    /** 标准模式：使用内置本地结构化解析器（零外部依赖，低延迟）。 */
    STANDARD,

    /** 智能路由模式：优先本地解析，当外部高精度解析引擎已接入且文档为复杂版面/扫描件时自动路由。 */
    AUTO,

    /** 高精度版面解析模式：优先路由至已注册的外部深度版面解析器，不可用时安全降级为本地解析。 */
    HIGH_PRECISION;

    /**
     * 安全解析文档解析模式，为空或非法时默认返回 {@link #STANDARD}。
     *
     * @param raw 原始模式字符串
     * @return 解析后的文档解析模式
     */
    public static ParseMode parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return STANDARD;
        }
        try {
            return ParseMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return STANDARD;
        }
    }
}
