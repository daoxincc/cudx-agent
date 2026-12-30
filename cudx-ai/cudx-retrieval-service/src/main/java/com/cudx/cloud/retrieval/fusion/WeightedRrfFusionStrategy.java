package com.cudx.cloud.retrieval.fusion;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 置信度调制加权倒数排名融合策略（Confidence-Modulated Weighted RRF）。
 * <p>
 * 结合多路召回排名与各通道原始绝对相关度置信度融合候选结果，输出兼具跨通道鲁棒性与绝对相关度尺度的
 * {@code [0, 1]} 归一化综合得分，既防止尾部词法噪声借双路叠加挤压单路高分向量冠军，又使下游阈值过滤在无精排时依然有效。
 */
@Component
public class WeightedRrfFusionStrategy implements ScoreFusionStrategy {

    @Override
    public String code() {
        return RagConstants.FUSION_WEIGHTED_RRF;
    }

    @Override
    public List<ScoredChunk> fuse(Map<String, List<ScoredChunk>> channelResults, KbRetrievalConfig config) {
        if (channelResults == null || channelResults.isEmpty()) {
            return List.of();
        }
        KbRetrievalConfig effective = config != null ? config : KbRetrievalConfig.defaults();
        Map<String, ScoredChunk> merged = new LinkedHashMap<>();
        double activeWeightSum = 0.0;

        for (Map.Entry<String, List<ScoredChunk>> entry : channelResults.entrySet()) {
            String channel = entry.getKey();
            List<ScoredChunk> list = entry.getValue();
            if (list == null || list.isEmpty()) {
                continue;
            }
            double weight = resolveChannelWeight(channel, effective);
            if (weight <= 0.0) {
                continue;
            }
            activeWeightSum += weight;
            boolean channelHasRawScores = hasPositiveRawScore(channel, list);
            for (int rank = 0; rank < list.size(); rank++) {
                ScoredChunk item = list.get(rank);
                ScoredChunk target = merged.computeIfAbsent(item.getChunkId(), k -> item);
                if (item.getVectorScore() > target.getVectorScore()) {
                    target.setVectorScore(item.getVectorScore());
                }
                if (item.getKeywordScore() > target.getKeywordScore()) {
                    target.setKeywordScore(item.getKeywordScore());
                }
                double confidence = resolveChannelConfidence(channel, item, channelHasRawScores);
                target.setRawRrfScore(target.getRawRrfScore()
                        + (weight * confidence) / (RagConstants.RRF_K + rank + 1.0));
            }
        }

        double maxTheoreticalRrf = activeWeightSum > 0.0
                ? (activeWeightSum / (RagConstants.RRF_K + 1.0))
                : (1.0 / (RagConstants.RRF_K + 1.0));

        List<ScoredChunk> fused = new ArrayList<>(merged.values());
        for (ScoredChunk candidate : fused) {
            double normalized = Math.max(0.0, Math.min(1.0, candidate.getRawRrfScore() / maxTheoreticalRrf));
            candidate.setNormalizedRrf(normalized);
            candidate.setFinalScore(normalized);
        }
        fused.sort(Comparator.comparingDouble(ScoredChunk::getFinalScore).reversed());
        return fused;
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.FUSION.name(),
                code(),
                "置信度加权多路融合（Confidence-Modulated RRF）",
                "融合多路召回排名与绝对相关性置信度，防止低质词法噪声挤压高分语义命中并保障阈值过滤有效性",
                true,
                Map.of("rrfK", RagConstants.RRF_K, "lexicalPivot", RagConstants.LEXICAL_CONFIDENCE_PIVOT)
        );
    }

    /**
     * 根据召回通道编码获取对应融合权重。
     *
     * @param channel 召回通道编码
     * @param config  知识库检索配置
     * @return 该通道在融合阶段使用的权重值
     */
    private double resolveChannelWeight(String channel, KbRetrievalConfig config) {
        if (RagConstants.CHANNEL_VECTOR.equals(channel)) {
            return config.resolvedVectorWeight();
        }
        if (RagConstants.CHANNEL_LEXICAL.equals(channel)) {
            return config.resolvedKeywordWeight();
        }
        return RagConstants.DEFAULT_CHANNEL_CONFIDENCE;
    }

    /**
     * 判断指定通道的候选列表中是否存在有效的正向原始得分。
     *
     * @param channel 召回通道编码
     * @param list    该通道召回的候选切片列表
     * @return 若存在正向原始得分则返回 {@code true}
     */
    private boolean hasPositiveRawScore(String channel, List<ScoredChunk> list) {
        for (ScoredChunk item : list) {
            if (RagConstants.CHANNEL_VECTOR.equals(channel) && item.getVectorScore() > 0.0) {
                return true;
            }
            if (RagConstants.CHANNEL_LEXICAL.equals(channel) && item.getKeywordScore() > 0.0) {
                return true;
            }
        }
        return false;
    }

    /**
     * 计算单条候选在指定召回通道中的绝对相关性置信度（归一化至 {@code [0, 1]}）。
     *
     * @param channel             召回通道编码
     * @param item                候选切片打分对象
     * @param channelHasRawScores 该通道是否存在有效正向原始得分
     * @return 归一化至 {@code [0, 1]} 区间的置信度系数
     */
    private double resolveChannelConfidence(String channel, ScoredChunk item, boolean channelHasRawScores) {
        if (!channelHasRawScores) {
            return RagConstants.DEFAULT_CHANNEL_CONFIDENCE;
        }
        if (RagConstants.CHANNEL_VECTOR.equals(channel)) {
            return Math.max(0.0, Math.min(1.0, item.getVectorScore()));
        }
        if (RagConstants.CHANNEL_LEXICAL.equals(channel)) {
            double kw = Math.max(0.0, item.getKeywordScore());
            return kw / (kw + RagConstants.LEXICAL_CONFIDENCE_PIVOT);
        }
        return RagConstants.DEFAULT_CHANNEL_CONFIDENCE;
    }
}
