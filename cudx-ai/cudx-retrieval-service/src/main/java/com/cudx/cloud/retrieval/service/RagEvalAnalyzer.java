package com.cudx.cloud.retrieval.service;

import com.cudx.cloud.retrieval.constant.RagEvalConstants;
import com.cudx.cloud.retrieval.entity.RagEvalResultEntity;
import com.cudx.cloud.retrieval.enums.EvalDiffChangeType;
import com.cudx.cloud.retrieval.enums.EvalErrorType;
import com.cudx.cloud.retrieval.model.CandidateTrace;
import com.cudx.cloud.retrieval.model.ChannelRankEntry;
import com.cudx.cloud.retrieval.model.GoldDocTrace;
import com.cudx.cloud.retrieval.pipeline.RetrievalPipeline;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * RAG 评测指标计算、自动错误归因与实验 A/B Diff 核心分析器（纯函数无状态组件）。
 */
@Component
public class RagEvalAnalyzer {

    /**
     * 单条 Query 的完整评估与自动归因结果。
     *
     * @param labeledCandidates 已写入相关性标签的 Top-N 候选列表
     * @param goldTraces        每个 Gold 正例在各阶段的去向追踪
     * @param hitAt1            Hit@1 得分
     * @param hitAt5            Hit@5 得分
     * @param recallAt10        Recall@10 得分
     * @param mrrAt10           MRR@10 得分
     * @param ndcgAt10          NDCG@10 得分
     * @param oodRejected       域外题是否成功拒答（常规题为 null）
     * @param autoErrorType     系统自动归因分类
     */
    public record QueryEvalOutcome(
            List<CandidateTrace> labeledCandidates,
            List<GoldDocTrace> goldTraces,
            double hitAt1,
            double hitAt5,
            double recallAt10,
            double mrrAt10,
            double ndcgAt10,
            Boolean oodRejected,
            EvalErrorType autoErrorType
    ) {}

    /**
     * 单条 Query 评测上下文入参。
     *
     * @param ood          是否域外拒答题
     * @param goldDocIds   标注正例文档 ID 列表
     * @param goldDocNames 标注正例文档名列表
     * @param goldChunkIds 标注正例切片 ID 列表
     */
    public record QueryGoldSpec(
            boolean ood,
            List<String> goldDocIds,
            List<String> goldDocNames,
            List<String> goldChunkIds
    ) {}

    /**
     * 结合管线全链路采样与 Gold 标注，计算单条 Query 的各项检索指标与自动错误归因。
     *
     * @param spec  单条 Query 的标注规范
     * @param trace 管线全链路采样结果
     * @return 单条 Query 的完整评估与归因结果
     */
    public QueryEvalOutcome evaluate(QueryGoldSpec spec, RetrievalPipeline.TraceRetrievalResult trace) {
        List<CandidateTrace> labeled = labelCandidates(trace.topCandidates(), spec);
        List<GoldDocTrace> goldTraces = spec.ood() ? List.of() : buildGoldTraces(spec, trace, labeled);
        return recomputeFromCandidates(spec, labeled, goldTraces);
    }

    /**
     * 在人工修正候选相关性标签后，基于当前候选快照与 Gold 追踪重新计算指标与自动归因。
     *
     * @param spec       单条 Query 的标注规范
     * @param candidates 当前候选列表（含人工修正后的 {@code humanRelevanceLabel}）
     * @param goldTraces Gold 阶段追踪列表
     * @return 重算后的评估与归因结果
     */
    public QueryEvalOutcome recomputeFromCandidates(QueryGoldSpec spec,
                                                    List<CandidateTrace> candidates,
                                                    List<GoldDocTrace> goldTraces) {
        if (spec.ood()) {
            boolean rejected = candidates.stream().noneMatch(CandidateTrace::inFinalTopK);
            EvalErrorType err = rejected ? EvalErrorType.PASS : EvalErrorType.OOD_FALSE_POSITIVE;
            return new QueryEvalOutcome(candidates, List.of(), 0D, 0D, 0D, 0D, 0D, rejected, err);
        }

        // 仅统计通过阈值且进入最终 Top-K 的候选（按 docId 去重以与文档级 Gold 保持一致）
        List<CandidateTrace> finalDocs = deduplicateByDoc(
                candidates.stream().filter(CandidateTrace::inFinalTopK).toList()
        );

        int totalGold = resolveTotalGoldCount(spec, candidates);
        double hit1 = computeHitAtK(finalDocs, RagEvalConstants.METRIC_K_1);
        double hit5 = computeHitAtK(finalDocs, RagEvalConstants.METRIC_K_5);
        double recall10 = computeRecallAtK(finalDocs, RagEvalConstants.METRIC_K_10, totalGold);
        double mrr10 = computeMrrAtK(finalDocs, RagEvalConstants.METRIC_K_10);
        double ndcg10 = computeNdcgAtK(finalDocs, RagEvalConstants.METRIC_K_10, totalGold);

        EvalErrorType autoError = diagnoseErrorType(candidates, goldTraces, hit1, recall10);
        return new QueryEvalOutcome(candidates, goldTraces, hit1, hit5, recall10, mrr10, ndcg10, null, autoError);
    }

    /**
     * 汇总整轮实验的所有指标（均值、OOD 拒答率、P50/P95 延迟以及各类错因计数分布）。
     *
     * @param results 本轮全部 Query 评测明细
     * @return 可直接序列化为 JSONB 的汇总指标映射
     */
    public Map<String, Object> summarizeRun(List<RagEvalResultEntity> results) {
        Map<String, Object> summary = new LinkedHashMap<>();
        int total = results.size();
        int regularCount = 0;
        int oodCount = 0;
        int oodRejectedCount = 0;
        int reviewedCount = 0;
        double sumHit1 = 0D;
        double sumHit5 = 0D;
        double sumRecall10 = 0D;
        double sumMrr10 = 0D;
        double sumNdcg10 = 0D;
        List<Long> latencies = new ArrayList<>(total);
        Map<String, Integer> errorCounts = new LinkedHashMap<>();
        for (EvalErrorType type : EvalErrorType.values()) {
            errorCounts.put(type.name(), 0);
        }

        for (RagEvalResultEntity r : results) {
            if (Boolean.TRUE.equals(r.getReviewed())) {
                reviewedCount++;
            }
            if (r.getLatencyMs() != null) {
                latencies.add(r.getLatencyMs());
            }
            String effectiveErr = (r.getHumanErrorType() != null && !r.getHumanErrorType().isBlank())
                    ? r.getHumanErrorType()
                    : r.getAutoErrorType();
            if (effectiveErr != null) {
                errorCounts.merge(effectiveErr, 1, Integer::sum);
            }
            if (Boolean.TRUE.equals(r.getOod())) {
                oodCount++;
                if (Boolean.TRUE.equals(r.getOodRejected())) {
                    oodRejectedCount++;
                }
            } else {
                regularCount++;
                sumHit1 += safeDouble(r.getHitAt1());
                sumHit5 += safeDouble(r.getHitAt5());
                sumRecall10 += safeDouble(r.getRecallAt10());
                sumMrr10 += safeDouble(r.getMrrAt10());
                sumNdcg10 += safeDouble(r.getNdcgAt10());
            }
        }

        summary.put("totalCount", total);
        summary.put("regularCount", regularCount);
        summary.put("oodCount", oodCount);
        summary.put("reviewedCount", reviewedCount);
        summary.put("hitAt1", regularCount > 0 ? round4(sumHit1 / regularCount) : 0D);
        summary.put("hitAt5", regularCount > 0 ? round4(sumHit5 / regularCount) : 0D);
        summary.put("recallAt10", regularCount > 0 ? round4(sumRecall10 / regularCount) : 0D);
        summary.put("mrrAt10", regularCount > 0 ? round4(sumMrr10 / regularCount) : 0D);
        summary.put("ndcgAt10", regularCount > 0 ? round4(sumNdcg10 / regularCount) : 0D);
        summary.put("oodRejectRate", oodCount > 0 ? round4((double) oodRejectedCount / oodCount) : null);
        summary.put("p50LatencyMs", percentile(latencies, 0.50D));
        summary.put("p95LatencyMs", percentile(latencies, 0.95D));
        summary.put("errorCounts", errorCounts);
        return summary;
    }

    /**
     * 对比基准实验与目标实验的 Query 级差异（A/B Diff）。
     *
     * @param baseResults   基准实验结果列表
     * @param targetResults 目标实验结果列表
     * @return 包含汇总差值与改进/退化/持平 Query 列表的对比结果
     */
    public Map<String, Object> diffRuns(List<RagEvalResultEntity> baseResults,
                                        List<RagEvalResultEntity> targetResults) {
        Map<String, RagEvalResultEntity> baseMap = new HashMap<>(baseResults.size() * 2);
        for (RagEvalResultEntity r : baseResults) {
            baseMap.put(String.valueOf(r.getQueryId()), r);
        }

        int improved = 0;
        int regressed = 0;
        int unchanged = 0;
        List<Map<String, Object>> items = new ArrayList<>();

        for (RagEvalResultEntity target : targetResults) {
            RagEvalResultEntity base = baseMap.get(String.valueOf(target.getQueryId()));
            if (base == null) {
                continue;
            }
            double deltaMrr = round4(safeDouble(target.getMrrAt10()) - safeDouble(base.getMrrAt10()));
            double deltaRecall = round4(safeDouble(target.getRecallAt10()) - safeDouble(base.getRecallAt10()));
            EvalDiffChangeType changeType;
            if (Boolean.TRUE.equals(target.getOod())) {
                boolean baseOk = Boolean.TRUE.equals(base.getOodRejected());
                boolean targetOk = Boolean.TRUE.equals(target.getOodRejected());
                changeType = baseOk == targetOk
                        ? EvalDiffChangeType.UNCHANGED
                        : (targetOk ? EvalDiffChangeType.IMPROVED : EvalDiffChangeType.REGRESSED);
            } else if (deltaRecall > 0.0001D || (Math.abs(deltaRecall) <= 0.0001D && deltaMrr > 0.0001D)) {
                changeType = EvalDiffChangeType.IMPROVED;
            } else if (deltaRecall < -0.0001D || (Math.abs(deltaRecall) <= 0.0001D && deltaMrr < -0.0001D)) {
                changeType = EvalDiffChangeType.REGRESSED;
            } else {
                changeType = EvalDiffChangeType.UNCHANGED;
            }

            if (changeType == EvalDiffChangeType.IMPROVED) {
                improved++;
            } else if (changeType == EvalDiffChangeType.REGRESSED) {
                regressed++;
            } else {
                unchanged++;
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("queryId", target.getQueryId());
            row.put("baseResultId", base.getId());
            row.put("targetResultId", target.getId());
            row.put("queryText", target.getQueryText());
            row.put("ood", Boolean.TRUE.equals(target.getOod()));
            row.put("changeType", changeType.name());
            row.put("baseErrorType", effectiveErrorType(base));
            row.put("targetErrorType", effectiveErrorType(target));
            row.put("baseRecallAt10", safeDouble(base.getRecallAt10()));
            row.put("targetRecallAt10", safeDouble(target.getRecallAt10()));
            row.put("deltaRecallAt10", deltaRecall);
            row.put("baseMrrAt10", safeDouble(base.getMrrAt10()));
            row.put("targetMrrAt10", safeDouble(target.getMrrAt10()));
            row.put("deltaMrrAt10", deltaMrr);
            items.add(row);
        }

        // 将退化与改进排在前面，方便快速排查
        items.sort((a, b) -> Integer.compare(changePriority((String) a.get("changeType")),
                changePriority((String) b.get("changeType"))));

        Map<String, Object> baseSummary = summarizeRun(baseResults);
        Map<String, Object> targetSummary = summarizeRun(targetResults);
        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("baseSummary", baseSummary);
        diff.put("targetSummary", targetSummary);
        diff.put("improvedCount", improved);
        diff.put("regressedCount", regressed);
        diff.put("unchangedCount", unchanged);
        diff.put("items", items);
        return diff;
    }

    /**
     * 为 Top-N 候选写入原始相关性标注（匹配 goldChunkIds / goldDocIds / goldDocNames）。
     *
     * @param raw  未标注的原始候选追踪列表
     * @param spec 单条 Query 的标准答案标注规范
     * @return 已写入初始相关性标签的候选追踪列表
     */
    private List<CandidateTrace> labelCandidates(List<CandidateTrace> raw, QueryGoldSpec spec) {
        if (spec.ood()) {
            return raw;
        }
        Set<String> idSet = toNormalizedSet(spec.goldDocIds());
        Set<String> nameSet = toNormalizedSet(spec.goldDocNames());
        Set<String> chunkSet = toNormalizedSet(spec.goldChunkIds());

        List<CandidateTrace> labeled = new ArrayList<>(raw.size());
        for (CandidateTrace c : raw) {
            boolean rel = matchesGold(c.chunkId(), c.docId(), c.docName(), chunkSet, idSet, nameSet);
            labeled.add(c.withRelevanceLabel(rel ? RagEvalConstants.RELEVANCE_RELEVANT : RagEvalConstants.RELEVANCE_IRRELEVANT));
        }
        return labeled;
    }

    /**
     * 追踪每个 Gold 正例在向量路、词法路、融合阶段与最终 Top-N 中的最佳表现。
     *
     * @param spec              单条 Query 的标准答案标注规范
     * @param trace             管线全链路采样结果
     * @param labeledCandidates 已标注相关性的候选追踪列表
     * @return 每个 Gold 正例的阶段追踪列表
     */
    private List<GoldDocTrace> buildGoldTraces(QueryGoldSpec spec,
                                               RetrievalPipeline.TraceRetrievalResult trace,
                                               List<CandidateTrace> labeledCandidates) {
        List<String> keys = new ArrayList<>();
        if (spec.goldDocIds() != null && !spec.goldDocIds().isEmpty()) {
            keys.addAll(spec.goldDocIds());
        } else if (spec.goldDocNames() != null && !spec.goldDocNames().isEmpty()) {
            keys.addAll(spec.goldDocNames());
        } else if (spec.goldChunkIds() != null && !spec.goldChunkIds().isEmpty()) {
            keys.addAll(spec.goldChunkIds());
        }

        List<GoldDocTrace> result = new ArrayList<>(keys.size());
        for (String key : keys) {
            String normKey = normalizeKey(key);
            ChannelRankEntry bestVec = findBestEntry(trace.vectorChannel(), normKey);
            ChannelRankEntry bestLex = findBestEntry(trace.lexicalChannel(), normKey);
            ChannelRankEntry bestFused = findBestEntry(trace.fusedChannel(), normKey);
            CandidateTrace bestFinal = findBestCandidate(labeledCandidates, normKey);

            String docId = firstNonNull(
                    bestFinal != null ? bestFinal.docId() : null,
                    bestFused != null ? bestFused.docId() : null,
                    bestVec != null ? bestVec.docId() : null,
                    bestLex != null ? bestLex.docId() : null
            );
            String docName = firstNonNull(
                    bestFinal != null ? bestFinal.docName() : null,
                    bestFused != null ? bestFused.docName() : null,
                    bestVec != null ? bestVec.docName() : null,
                    bestLex != null ? bestLex.docName() : null
            );
            result.add(new GoldDocTrace(
                    key,
                    docId,
                    docName != null ? docName : key,
                    bestVec != null ? bestVec.rank() : null,
                    bestVec != null ? bestVec.score() : null,
                    bestLex != null ? bestLex.rank() : null,
                    bestLex != null ? bestLex.score() : null,
                    bestFused != null ? bestFused.rank() : null,
                    bestFused != null ? bestFused.score() : null,
                    bestFinal != null ? bestFinal.finalRank() : null,
                    bestFinal != null ? bestFinal.rerankScore() : null,
                    bestFinal != null && bestFinal.passedThreshold(),
                    bestFinal != null && bestFinal.inFinalTopK()
            ));
        }
        return result;
    }

    /**
     * 按严格漏斗优先级判定单条常规 Query 的自动归因类型。
     *
     * @param candidates 候选追踪列表
     * @param goldTraces Gold 正例阶段追踪列表
     * @param hitAt1     Hit@1 得分
     * @param recallAt10 Recall@10 得分
     * @return 自动诊断出的错误归因类型
     */
    private EvalErrorType diagnoseErrorType(List<CandidateTrace> candidates,
                                            List<GoldDocTrace> goldTraces,
                                            double hitAt1,
                                            double recallAt10) {
        // 1. Top-10 已召回全部正例（或单正例已进 Top-1）
        if (recallAt10 >= 0.9999D && hitAt1 >= 0.9999D) {
            return EvalErrorType.PASS;
        }
        // 2. 存在正例进入 Top-N 且排在前列但被阈值误杀
        boolean killedByThreshold = candidates.stream()
                .anyMatch(c -> c.effectiveRelevance() == RagEvalConstants.RELEVANCE_RELEVANT && !c.passedThreshold());
        if (killedByThreshold && recallAt10 < 0.9999D) {
            return EvalErrorType.THRESHOLD_ERROR;
        }
        // 3. 疑似标注问题：Top-3 出现高精排分（>=0.70）但标注为负例，且尚未命中 Top-1
        boolean highConfidenceUnlabeled = candidates.stream()
                .filter(c -> c.finalRank() <= RagEvalConstants.SUSPECTED_NOISE_MAX_RANK)
                .filter(c -> c.effectiveRelevance() == RagEvalConstants.RELEVANCE_IRRELEVANT)
                .anyMatch(c -> c.rerankScore() != null && c.rerankScore() >= RagEvalConstants.SUSPECTED_NOISE_RERANK_SCORE);
        if (hitAt1 < 0.9999D && highConfidenceUnlabeled) {
            return EvalErrorType.SUSPECTED_LABEL_NOISE;
        }
        // 4. 正例已进入 Top-N 候选池，但未排 Top-1 或跌出 Top-K -> 排序错误
        boolean anyGoldInPool = candidates.stream()
                .anyMatch(c -> c.effectiveRelevance() == RagEvalConstants.RELEVANCE_RELEVANT);
        if (anyGoldInPool) {
            return recallAt10 >= 0.9999D ? EvalErrorType.PASS : EvalErrorType.RANKING_ERROR;
        }
        // 5. 正例未进 Top-N，但单路召回曾捞到 -> 融合截断丢失
        boolean anyGoldInSingleChannel = goldTraces.stream()
                .anyMatch(g -> g.vectorRank() != null || g.lexicalRank() != null);
        if (anyGoldInSingleChannel) {
            return EvalErrorType.FUSION_DROP;
        }
        // 6. 双路召回均未命中 -> 纯召回错误
        return EvalErrorType.RECALL_MISS;
    }

    /**
     * 按文档 ID 去重保留同文档最高排名候选（兼容无 docId 时退化按 chunkId 去重）。
     *
     * @param list 待去重的候选追踪列表
     * @return 按文档去重后的候选追踪列表
     */
    private List<CandidateTrace> deduplicateByDoc(List<CandidateTrace> list) {
        List<CandidateTrace> dedup = new ArrayList<>(list.size());
        Set<String> seen = new HashSet<>();
        for (CandidateTrace c : list) {
            String key = (c.docId() != null && !c.docId().isBlank()) ? c.docId() : c.chunkId();
            if (seen.add(key)) {
                dedup.add(c);
            }
        }
        return dedup;
    }

    /**
     * 解析本条 Query 的有效 Gold 正例总数（兼容人工新增标为正例的文档）。
     *
     * @param spec       单条 Query 的标准答案标注规范
     * @param candidates 当前候选追踪列表（含人工修正标签）
     * @return 有效 Gold 正例总数（最小为 1）
     */
    private int resolveTotalGoldCount(QueryGoldSpec spec, List<CandidateTrace> candidates) {
        int baseCount = 0;
        if (spec.goldDocIds() != null && !spec.goldDocIds().isEmpty()) {
            baseCount = spec.goldDocIds().size();
        } else if (spec.goldDocNames() != null && !spec.goldDocNames().isEmpty()) {
            baseCount = spec.goldDocNames().size();
        } else if (spec.goldChunkIds() != null && !spec.goldChunkIds().isEmpty()) {
            baseCount = spec.goldChunkIds().size();
        }
        long humanAdded = candidates.stream()
                .filter(c -> c.relevanceLabel() == RagEvalConstants.RELEVANCE_IRRELEVANT
                        && c.effectiveRelevance() == RagEvalConstants.RELEVANCE_RELEVANT)
                .map(c -> c.docId() != null ? c.docId() : c.chunkId())
                .distinct()
                .count();
        long humanRemoved = candidates.stream()
                .filter(c -> c.relevanceLabel() == RagEvalConstants.RELEVANCE_RELEVANT
                        && c.effectiveRelevance() == RagEvalConstants.RELEVANCE_IRRELEVANT)
                .map(c -> c.docId() != null ? c.docId() : c.chunkId())
                .distinct()
                .count();
        return (int) Math.max(1L, baseCount + humanAdded - humanRemoved);
    }

    /**
     * 计算前 K 条文档中是否至少命中 1 条相关标准答案（Hit@K）。
     *
     * @param docs 按最终得分排序后的文档级去重候选列表
     * @param k    截断位置 K
     * @return 命中返回 1.0，否则返回 0.0
     */
    private double computeHitAtK(List<CandidateTrace> docs, int k) {
        int limit = Math.min(docs.size(), k);
        for (int i = 0; i < limit; i++) {
            if (docs.get(i).effectiveRelevance() == RagEvalConstants.RELEVANCE_RELEVANT) {
                return 1D;
            }
        }
        return 0D;
    }

    /**
     * 计算前 K 条文档中的标准答案召回率（Recall@K）。
     *
     * @param docs      按最终得分排序后的文档级去重候选列表
     * @param k         截断位置 K
     * @param totalGold 有效标准答案总数
     * @return 保留 4 位小数的 Recall@K 指标
     */
    private double computeRecallAtK(List<CandidateTrace> docs, int k, int totalGold) {
        int limit = Math.min(docs.size(), k);
        int hits = 0;
        for (int i = 0; i < limit; i++) {
            if (docs.get(i).effectiveRelevance() == RagEvalConstants.RELEVANCE_RELEVANT) {
                hits++;
            }
        }
        return round4(Math.min(1D, (double) hits / Math.max(1, totalGold)));
    }

    /**
     * 计算前 K 条文档的平均倒数排名（MRR@K）。
     *
     * @param docs 按最终得分排序后的文档级去重候选列表
     * @param k    截断位置 K
     * @return 首个相关文档排名的倒数（保留 4 位小数），未命中返回 0.0
     */
    private double computeMrrAtK(List<CandidateTrace> docs, int k) {
        int limit = Math.min(docs.size(), k);
        for (int i = 0; i < limit; i++) {
            if (docs.get(i).effectiveRelevance() == RagEvalConstants.RELEVANCE_RELEVANT) {
                return round4(1D / (i + 1));
            }
        }
        return 0D;
    }

    /**
     * 计算前 K 条文档的归一化折损累计增益（NDCG@K）。
     *
     * @param docs      按最终得分排序后的文档级去重候选列表
     * @param k         截断位置 K
     * @param totalGold 有效标准答案总数
     * @return 保留 4 位小数的 NDCG@K 指标
     */
    private double computeNdcgAtK(List<CandidateTrace> docs, int k, int totalGold) {
        // 按折损权重 1 / log2(rank + 1) 累计实际 DCG 与理想 IDCG
        int limit = Math.min(docs.size(), k);
        double dcg = 0D;
        for (int i = 0; i < limit; i++) {
            if (docs.get(i).effectiveRelevance() == RagEvalConstants.RELEVANCE_RELEVANT) {
                dcg += 1D / (Math.log(i + 2D) / Math.log(2D));
            }
        }
        int idealHits = Math.min(k, Math.max(1, totalGold));
        double idcg = 0D;
        for (int i = 0; i < idealHits; i++) {
            idcg += 1D / (Math.log(i + 2D) / Math.log(2D));
        }
        return idcg > 0D ? round4(dcg / idcg) : 0D;
    }

    /**
     * 判断候选切片是否命中任意标准答案（按切片 ID、文档 ID、文档名依次归一化比对）。
     *
     * @param chunkId 候选切片 ID
     * @param docId   候选文档 ID
     * @param docName 候选文档名称
     * @param chunkSet 归一化后的标准切片 ID 集合
     * @param idSet    归一化后的标准文档 ID 集合
     * @param nameSet  归一化后的标准文档名称集合
     * @return 是否命中标准答案
     */
    private boolean matchesGold(String chunkId, String docId, String docName,
                                Set<String> chunkSet, Set<String> idSet, Set<String> nameSet) {
        if (!chunkSet.isEmpty() && chunkId != null && chunkSet.contains(normalizeKey(chunkId))) {
            return true;
        }
        if (!idSet.isEmpty() && docId != null && idSet.contains(normalizeKey(docId))) {
            return true;
        }
        if (!nameSet.isEmpty() && docName != null && nameSet.contains(normalizeKey(docName))) {
            return true;
        }
        return false;
    }

    /**
     * 在单路召回或融合通道排名列表中查找首个匹配目标标准答案键的排名记录。
     *
     * @param entries 通道排名列表
     * @param normKey 归一化后的目标标识键
     * @return 最佳匹配排名记录，未命中返回 {@code null}
     */
    private ChannelRankEntry findBestEntry(List<ChannelRankEntry> entries, String normKey) {
        if (entries == null) {
            return null;
        }
        for (ChannelRankEntry e : entries) {
            if (normKey.equals(normalizeKey(e.docId()))
                    || normKey.equals(normalizeKey(e.docName()))
                    || normKey.equals(normalizeKey(e.chunkId()))) {
                return e;
            }
        }
        return null;
    }

    /**
     * 在精排后候选列表中查找首个匹配目标标准答案键的候选追踪记录。
     *
     * @param candidates 候选追踪列表
     * @param normKey    归一化后的目标标识键
     * @return 最佳匹配候选记录，未命中返回 {@code null}
     */
    private CandidateTrace findBestCandidate(List<CandidateTrace> candidates, String normKey) {
        for (CandidateTrace c : candidates) {
            if (normKey.equals(normalizeKey(c.docId()))
                    || normKey.equals(normalizeKey(c.docName()))
                    || normKey.equals(normalizeKey(c.chunkId()))) {
                return c;
            }
        }
        return null;
    }

    /**
     * 将原始标识列表去空、去首尾空格并转为小写归一化集合。
     *
     * @param list 原始字符串列表
     * @return 归一化标识集合
     */
    private Set<String> toNormalizedSet(List<String> list) {
        if (list == null || list.isEmpty()) {
            return Set.of();
        }
        Set<String> set = new HashSet<>(list.size() * 2);
        for (String item : list) {
            if (item != null && !item.isBlank()) {
                set.add(normalizeKey(item));
            }
        }
        return set;
    }

    /**
     * 将匹配键执行去空格与小写归一化处理。
     *
     * @param raw 原始字符串
     * @return 归一化结果（入参为 null 时返回空串）
     */
    private String normalizeKey(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 按顺序返回首个非空且非空白的字符串。
     *
     * @param values 候选字符串数组
     * @return 首个有效字符串，均为空白时返回 {@code null}
     */
    private String firstNonNull(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    /**
     * 获取评测明细当前生效的错因分类（人工复核归因优先于自动归因）。
     *
     * @param r 评测明细实体
     * @return 生效的错因分类编码
     */
    private String effectiveErrorType(RagEvalResultEntity r) {
        return (r.getHumanErrorType() != null && !r.getHumanErrorType().isBlank())
                ? r.getHumanErrorType()
                : r.getAutoErrorType();
    }

    /**
     * 返回对比差异类型的排序优先级（退化优先展示，其次提升，最后持平）。
     *
     * @param changeType 差异类型编码
     * @return 排序优先级数值（越小越靠前）
     */
    private int changePriority(String changeType) {
        if (EvalDiffChangeType.REGRESSED.name().equals(changeType)) {
            return 0;
        }
        if (EvalDiffChangeType.IMPROVED.name().equals(changeType)) {
            return 1;
        }
        return 2;
    }

    /**
     * 计算耗时样本列表的指定分位数（如 P50、P95）。
     *
     * @param values 耗时样本列表
     * @param p      分位比例（0~1）
     * @return 对应分位数值，样本为空时返回 0
     */
    private long percentile(List<Long> values, double p) {
        if (values.isEmpty()) {
            return 0L;
        }
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int idx = (int) Math.ceil(p * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
    }

    /**
     * 将可空 {@link Double} 安全转换为基础类型 {@code double}（空值按 0 处理）。
     *
     * @param d 可空双精度数值
     * @return 非空双精度数值
     */
    private double safeDouble(Double d) {
        return d != null ? d : 0D;
    }

    /**
     * 对指标分值执行四舍五入保留 4 位小数。
     *
     * @param val 原始指标值
     * @return 保留 4 位小数后的指标值
     */
    private double round4(double val) {
        return Math.round(val * 10000D) / 10000D;
    }
}
