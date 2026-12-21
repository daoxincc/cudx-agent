package com.cudx.cloud.retrieval.chunker;

import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;

import java.util.List;

/**
 * 文档切片策略 SPI 扩展接口。
 * <p>
 * 直接消费结构化 {@link ParsedDocument} 中间表示，产出待增强与建索的 {@link ChunkDraft} 列表。
 */
public interface ChunkingStrategy {

    /**
     * 切片参数配置对象。
     *
     * @param strategy        目标切片策略枚举
     * @param chunkSize       目标块大小（字符基准）
     * @param chunkOverlap    相邻切片重叠长度
     * @param customDelimiter 自定义分隔符（仅段落/分隔符策略使用）
     * @param ingestionConfig 知识库摄取扩展配置
     */
    record ChunkOptions(
            ChunkStrategy strategy,
            int chunkSize,
            int chunkOverlap,
            String customDelimiter,
            KbIngestionConfig ingestionConfig
    ) {}

    /**
     * 返回切片策略唯一编码。
     *
     * @return 策略编码
     */
    String code();

    /**
     * 判断是否支持指定的切片策略枚举。
     *
     * @param strategy 切片策略枚举
     * @return 支持返回 {@code true}
     */
    boolean supports(ChunkStrategy strategy);

    /**
     * 对结构化文档执行切片。
     *
     * @param document 结构化文档中间表示
     * @param options  切片参数配置
     * @return 切片草稿列表
     */
    List<ChunkDraft> chunk(ParsedDocument document, ChunkOptions options);

    /**
     * 返回当前切片策略的能力自描述信息。
     *
     * @return 能力自描述对象
     */
    RagCapabilityDescriptor describe();
}
