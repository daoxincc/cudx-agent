package com.cudx.cloud.retrieval.fusion;

import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.ScoredChunk;

import java.util.List;
import java.util.Map;

/**
 * 多路召回结果融合策略 SPI 接口。
 */
public interface ScoreFusionStrategy {

    /**
     * 返回融合策略唯一编码。
     *
     * @return 策略编码
     */
    String code();

    /**
     * 将多路召回结果融合为统一的候选切片排序列表。
     *
     * @param channelResults 各通道召回结果（Key 为通道编码，Value 为按得分降序的候选列表）
     * @param config         检索融合配置（包含各路权重等）
     * @return 融合并降序排列后的候选切片列表
     */
    List<ScoredChunk> fuse(Map<String, List<ScoredChunk>> channelResults, KbRetrievalConfig config);

    /**
     * 返回当前融合策略的能力自描述信息。
     *
     * @return 能力自描述对象
     */
    RagCapabilityDescriptor describe();
}
