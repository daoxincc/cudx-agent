package com.cudx.cloud.retrieval.model;

import com.cudx.cloud.retrieval.constant.RagConstants;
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
 * @param visionMaxPages           可选单文档视觉解析最大页数上限（1~200，为空时跟随系统默认 30）
 * @param visionRenderDpi          可选 PDF 视觉渲染清晰度 DPI（72~300，为空时跟随系统默认 150）
 * @param maxTableRowsPerChunk     可选单个表格切片最大数据行数（5~200，为空时跟随系统默认 25）
 */
public record KbIngestionConfig(
        String parseMode,
        Boolean enableContextPrefix,
        Boolean preserveTableHeader,
        Boolean stripPdfHeaderFooter,
        UUID visionModelId,
        Integer visionMaxPages,
        Integer visionRenderDpi,
        Integer maxTableRowsPerChunk
) {

    /**
     * 兼容历史四参构造器（不指定视觉解析模型 ID 与高级调优参数）。
     */
    public KbIngestionConfig(String parseMode,
                             Boolean enableContextPrefix,
                             Boolean preserveTableHeader,
                             Boolean stripPdfHeaderFooter) {
        this(parseMode, enableContextPrefix, preserveTableHeader, stripPdfHeaderFooter, null, null, null, null);
    }

    /**
     * 兼容五参构造器（不指定视觉页数/DPI 与表格行数覆盖参数）。
     */
    public KbIngestionConfig(String parseMode,
                             Boolean enableContextPrefix,
                             Boolean preserveTableHeader,
                             Boolean stripPdfHeaderFooter,
                             UUID visionModelId) {
        this(parseMode, enableContextPrefix, preserveTableHeader, stripPdfHeaderFooter, visionModelId, null, null, null);
    }

    /**
     * 返回默认摄取配置（标准解析 + 开启上下文增强、表格表头保护与 PDF 去噪）。
     *
     * @return 默认摄取配置
     */
    public static KbIngestionConfig defaults() {
        return new KbIngestionConfig(ParseMode.STANDARD.name(), true, true, true, null, null, null, null);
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

    /** 解析生效的单文档视觉解析最大页数上限（收敛至安全边界 1~200）。 */
    public int resolvedVisionMaxPages(int fallback) {
        if (visionMaxPages != null && visionMaxPages > 0) {
            return Math.min(Math.max(visionMaxPages, 1), 200);
        }
        return fallback > 0 ? fallback : RagConstants.PDF_VISION_MAX_PAGES_DEFAULT;
    }

    /** 解析生效的 PDF 视觉渲染清晰度 DPI（收敛至安全边界 72~300）。 */
    public float resolvedVisionRenderDpi(float fallback) {
        if (visionRenderDpi != null && visionRenderDpi >= 72) {
            return Math.min(visionRenderDpi, 300);
        }
        return fallback >= 72f ? fallback : RagConstants.PDF_VISION_RENDER_DPI;
    }

    /** 解析生效的单切片最大表格行数（收敛至安全边界 5~200）。 */
    public int resolvedMaxTableRowsPerChunk() {
        if (maxTableRowsPerChunk != null && maxTableRowsPerChunk > 0) {
            return Math.min(Math.max(maxTableRowsPerChunk, 5), 200);
        }
        return RagConstants.MAX_TABLE_ROWS_PER_CHUNK;
    }
}
