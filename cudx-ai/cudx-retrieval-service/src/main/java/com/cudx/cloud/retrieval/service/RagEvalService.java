package com.cudx.cloud.retrieval.service;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.retrieval.dto.EvalDatasetPageQuery;
import com.cudx.cloud.retrieval.dto.EvalQueryPageQuery;
import com.cudx.cloud.retrieval.dto.EvalResultPageQuery;
import com.cudx.cloud.retrieval.dto.EvalRunPageQuery;
import com.cudx.cloud.retrieval.dto.RagEvalRequests;

import java.util.Map;
import java.util.UUID;

/**
 * RAG 检索评测集、实验执行与 Top-20 错误归因分析应用服务接口。
 */
public interface RagEvalService {

    /**
     * 分页查询当前租户可见的评测集列表。
     *
     * @param query 分页与过滤条件
     * @return 评测集分页结果
     */
    PageResult<Map<String, Object>> pageDatasets(EvalDatasetPageQuery query);

    /**
     * 新建评测集。
     *
     * @param req 评测集创建参数
     * @return 新建评测集视图
     */
    Map<String, Object> createDataset(RagEvalRequests.SaveDatasetRequest req);

    /**
     * 删除评测集及其关联的评测条目、实验记录与明细。
     *
     * @param datasetId 评测集 ID
     */
    void deleteDataset(UUID datasetId);

    /**
     * 分页查询评测集下的 Query 标注条目。
     *
     * @param datasetId 评测集 ID
     * @param query     分页与过滤条件
     * @return Query 标注分页结果
     */
    PageResult<Map<String, Object>> pageQueries(UUID datasetId, EvalQueryPageQuery query);

    /**
     * 批量导入评测 Query 条目。
     *
     * @param datasetId 评测集 ID
     * @param req       导入参数与条目列表
     * @return 导入统计信息
     */
    Map<String, Object> importQueries(UUID datasetId, RagEvalRequests.ImportQueriesRequest req);

    /**
     * 删除单条评测 Query 标注条目。
     *
     * @param datasetId 评测集 ID
     * @param queryId   条目 ID
     */
    void deleteQuery(UUID datasetId, UUID queryId);

    /**
     * 分页查询评测实验运行批次列表。
     *
     * @param query 分页与过滤条件
     * @return 实验批次分页结果
     */
    PageResult<Map<String, Object>> pageRuns(EvalRunPageQuery query);

    /**
     * 获取单次评测实验的完整概览、配置快照与汇总指标。
     *
     * @param runId 实验批次 ID
     * @return 实验详情视图
     */
    Map<String, Object> getRunDetail(UUID runId);

    /**
     * 发起异步评测实验（后台虚拟线程受控并发执行）。
     *
     * @param req 实验启动参数
     * @return 新建实验批次视图
     */
    Map<String, Object> startRun(RagEvalRequests.StartEvalRunRequest req);

    /**
     * 取消正在排队或运行中的评测实验。
     *
     * @param runId 实验批次 ID
     * @return 更新后的实验状态视图
     */
    Map<String, Object> cancelRun(UUID runId);

    /**
     * 删除单次评测实验及其全部 Query 明细。
     *
     * @param runId 实验批次 ID
     */
    void deleteRun(UUID runId);

    /**
     * 分页查询单次实验的 Query 评测与归因明细列表（不含完整 Top-20 正文以降低列表负载）。
     *
     * @param runId 实验批次 ID
     * @param query 分页与错因过滤条件
     * @return Query 评测明细分页结果
     */
    PageResult<Map<String, Object>> pageResults(UUID runId, EvalResultPageQuery query);

    /**
     * 获取单条 Query 的完整错误归因详情（含 Gold 阶段追踪与 Top-20 候选全链路打分）。
     *
     * @param resultId 明细 ID
     * @return 单条 Query 归因透视详情
     */
    Map<String, Object> getResultDetail(UUID resultId);

    /**
     * 提交人工复核归因与 Top-20 候选相关性改标，实时重算本条与本轮指标；
     * 若勾选 {@code syncToDataset} 则同步回写至评测集原始标注。
     *
     * @param resultId 明细 ID
     * @param req      人工复核与改标请求
     * @return 重算后的明细与本轮汇总指标
     */
    Map<String, Object> reviewResult(UUID resultId, RagEvalRequests.ReviewEvalResultRequest req);

    /**
     * 对比两次评测实验的指标与 Query 级差异（A/B Diff）。
     *
     * @param baseRunId   基准实验 ID
     * @param targetRunId 目标实验 ID
     * @return 汇总差值与改进/退化 Query 列表
     */
    Map<String, Object> diffRuns(UUID baseRunId, UUID targetRunId);

    /**
     * 导出指定评测实验的完整错误分析 JSONL 字符串（每行一条 Query 含 Top-20 候选）。
     *
     * @param runId 实验批次 ID
     * @return JSONL 文本内容
     */
    String exportRunJsonl(UUID runId);
}
