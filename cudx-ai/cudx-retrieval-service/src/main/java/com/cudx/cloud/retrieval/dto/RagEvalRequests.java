package com.cudx.cloud.retrieval.dto;

import java.util.List;
import java.util.UUID;

/**
 * RAG 检索评测与错误分析请求契约集合。
 */
public final class RagEvalRequests {

    /** 禁止外部实例化请求契约集合类。 */
    private RagEvalRequests() {
    }

    /**
     * 新建或更新评测集请求体。
     *
     * @param kbId        关联知识库 ID
     * @param name        评测集名称
     * @param description 评测集描述
     */
    public record SaveDatasetRequest(
            UUID kbId,
            String name,
            String description
    ) {}

    /**
     * 单条评测 Query 导入项。
     *
     * @param queryText    评测问句
     * @param ood          是否域外拒答题
     * @param goldDocIds   标注正例文档 ID 列表
     * @param goldDocNames 标注正例文档名列表
     * @param goldChunkIds 标注正例切片 ID 列表
     * @param tags         自定义标签列表
     * @param remark       备注说明
     */
    public record ImportQueryItem(
            String queryText,
            Boolean ood,
            List<String> goldDocIds,
            List<String> goldDocNames,
            List<String> goldChunkIds,
            List<String> tags,
            String remark
    ) {}

    /**
     * 批量导入评测 Query 请求体。
     *
     * @param replaceExisting 是否清空原评测集条目后全量替换（默认 false 追加）
     * @param items           导入条目列表
     */
    public record ImportQueriesRequest(
            Boolean replaceExisting,
            List<ImportQueryItem> items
    ) {}

    /**
     * 发起异步评测实验请求体（支持单次临时覆写检索参数做消融实验）。
     *
     * @param datasetId         评测集 ID
     * @param kbId              目标知识库 ID（可选，默认取评测集绑定知识库）
     * @param runName           实验名称（可选，默认自动生成）
     * @param topK              最终评估截断 Top-K（默认取知识库配置或 10）
     * @param traceTopN         采样保存的候选条数（默认 20，最大 50）
     * @param enableRerank      是否启用精排（可覆写）
     * @param vectorWeight      向量路融合权重（可覆写）
     * @param keywordWeight     词法路融合权重（可覆写）
     * @param minScoreThreshold 相关性过滤阈值（可覆写）
     * @param adjacentWindow    邻接上下文扩展窗口（可覆写）
     * @param rerankTopN        精排候选池大小 Top-N（可覆写，0 表示自动）
     * @param maxChunksPerDoc   单文档主切片配额（可覆写，0 表示不限）
     */
    public record StartEvalRunRequest(
            UUID datasetId,
            UUID kbId,
            String runName,
            Integer topK,
            Integer traceTopN,
            Boolean enableRerank,
            Double vectorWeight,
            Double keywordWeight,
            Double minScoreThreshold,
            Integer adjacentWindow,
            Integer rerankTopN,
            Integer maxChunksPerDoc
    ) {}

    /**
     * 候选相关性人工改标项。
     *
     * @param chunkId             目标候选切片 ID
     * @param humanRelevanceLabel 新的人工相关性标签（0=不相关，1=相关，null=恢复原始标注）
     */
    public record CandidateLabelUpdate(
            String chunkId,
            Integer humanRelevanceLabel
    ) {}

    /**
     * 单条 Query 评测明细人工复核与改标请求体。
     *
     * @param humanErrorType   人工确认归因类型（可为空表示沿用重算后的自动归因）
     * @param humanNote        人工分析备注
     * @param reviewed         是否标记为已复核（默认 true）
     * @param candidateUpdates Top-20 候选人工改标列表
     * @param syncToDataset    是否将人工新增/移除的正例同步回写至评测集原始标注（默认 false）
     */
    public record ReviewEvalResultRequest(
            String humanErrorType,
            String humanNote,
            Boolean reviewed,
            List<CandidateLabelUpdate> candidateUpdates,
            Boolean syncToDataset
    ) {}
}
