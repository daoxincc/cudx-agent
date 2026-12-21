package com.cudx.cloud.retrieval.enricher;

import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;

import java.util.List;

/**
 * 切片上下文增强器 SPI 扩展接口。
 * <p>
 * 按 {@link #order()} 升序链式执行，可在不破坏展示原文的前提下增强建索文本（如注入文档名、章节路径、页码、摘要或假想问题）。
 */
public interface ChunkEnricher {

    /**
     * 返回增强器唯一编码。
     *
     * @return 增强器编码
     */
    String code();

    /**
     * 返回责任链执行顺序（数值越小越先执行）。
     *
     * @return 执行顺序号
     */
    default int order() {
        return 100;
    }

    /**
     * 对切片草稿列表执行上下文增强。
     *
     * @param document 结构化文档
     * @param drafts   原始或上游增强后的切片草稿列表
     * @param config   知识库摄取配置
     * @return 增强后的切片草稿列表
     */
    List<ChunkDraft> enrich(ParsedDocument document, List<ChunkDraft> drafts, KbIngestionConfig config);

    /**
     * 返回当前增强器的能力自描述信息。
     *
     * @return 能力自描述对象
     */
    RagCapabilityDescriptor describe();
}
