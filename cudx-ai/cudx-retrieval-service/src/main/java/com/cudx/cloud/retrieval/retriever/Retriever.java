package com.cudx.cloud.retrieval.retriever;

import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;

import java.util.List;
import java.util.Map;

/**
 * 单路候选召回器 SPI 扩展接口。
 * <p>
 * 在线检索管线会自动并发调度所有启用的 {@link Retriever} 实现（如语义向量召回、多语言词法召回，
 * 以及未来可扩展的稀疏向量/外部搜索引擎/图谱召回），并汇总其候选集与耗时指标。
 */
public interface Retriever {

    /**
     * 单路召回执行结果封装。
     *
     * @param channelCode 召回通道编码
     * @param chunks      候选切片列表（按当前通道得分降序）
     * @param elapsedMs   本通道检索耗时（毫秒）
     * @param metrics     附加分阶段耗时或诊断指标（如 embedMs）
     */
    record RetrievalChannelResult(
            String channelCode,
            List<ScoredChunk> chunks,
            long elapsedMs,
            Map<String, Object> metrics
    ) {}

    /**
     * 返回召回通道唯一编码（如 VECTOR / LEXICAL）。
     *
     * @return 通道编码
     */
    String channelCode();

    /**
     * 执行单路候选召回。
     *
     * @param context 在线检索上下文
     * @return 本通道召回结果与耗时指标
     */
    RetrievalChannelResult retrieve(RetrievalContext context);

    /**
     * 返回当前召回器的能力自描述信息。
     *
     * @return 能力自描述对象
     */
    RagCapabilityDescriptor describe();
}
