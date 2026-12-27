package com.cudx.cloud.retrieval.model;

import com.cudx.cloud.retrieval.enums.ParseMode;

import java.util.UUID;

/**
 * 知识库摄取（解析、切片与上下文增强）结构化配置，持久化于 {@code knowledge_base.ingestion_config} JSONB 列。
 *
 * @param parseMode                文档解析模式（STANDARD / AUTO / HIGH_PRECISION）
 * @param enableContextPrefix      是否将文档名、章节路径与页码注入建索文本（上下文增强）
 * @param preserveTableHeader      表格跨块切分时是否自动复写表头
 * @param stripPdfHeaderFooter     PDF 解析时是否自动去除高频重复页眉页脚
 * @param visionModelId            可选的多模态视觉解析模型 ID（AUTO / HIGH_PRECISION 模式下生效，为空时自动回退租户默认对话模型）
 */
public record KbIngestionConfig(
        String parseMode,
        Boolean enableContextPrefix,
        Boolean preserveTableHeader,
        Boolean stripPdfHeaderFooter,
        UUID visionModelId
) {

    /**
     * 兼容历史四参构造器（不指定视觉解析模型 ID）。
     */
    public KbIngestionConfig(String parseMode,
                             Boolean enableContextPrefix,
                             Boolean preserveTableHeader,
                             Boolean stripPdfHeaderFooter) {
        this(parseMode, enableContextPrefix, preserveTableHeader, stripPdfHeaderFooter, null);
    }

    /**
     * 返回默认摄取配置（标准解析 + 开启上下文增强、表格表头保护与 PDF 去噪）。
     *
     * @return 默认摄取配置
     */
    public static KbIngestionConfig defaults() {
        return new KbIngestionConfig(ParseMode.STANDARD.name(), true, true, true, null);
    }

    /** 解析生效的解析模式枚举。 */
    public ParseMode resolvedParseMode() {
        return ParseMode.parseOrDefault(parseMode);
    }

    /** 是否启用上下文前缀增强（默认开启）。 */
    public boolean contextPrefixEnabled() {
        return enableContextPrefix == null || enableContextPrefix;
    }

    /** 是否启用表格表头保护（默认开启）。 */
    public boolean tableHeaderPreserved() {
        return preserveTableHeader == null || preserveTableHeader;
    }

    /** 是否启用 PDF 高频页眉页脚去噪（默认开启）。 */
    public boolean pdfHeaderFooterStripped() {
        return stripPdfHeaderFooter == null || stripPdfHeaderFooter;
    }
}
