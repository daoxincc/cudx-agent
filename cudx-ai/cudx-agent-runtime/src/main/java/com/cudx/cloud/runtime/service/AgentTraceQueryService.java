package com.cudx.cloud.runtime.service;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.runtime.dto.AgentTraceDtos;
import com.cudx.cloud.runtime.dto.AgentTraceRunQuery;

/**
 * Agent Trace Explorer 查询、指标聚合与评测用例转换服务接口。
 */
public interface AgentTraceQueryService {

    /**
     * 多条件分页查询 Agent 运行轨迹列表（自动隔离租户与数据权限）。
     *
     * @param query 筛选条件与分页参数
     * @return 分页结果
     */
    PageResult<AgentTraceDtos.TraceRunSummary> pageRuns(AgentTraceRunQuery query);

    /**
     * 查询单次 Run 完整详情及层级化 Span 树（含瀑布流时间轴偏移）。
     *
     * @param runId 运行 ID
     * @return Run 详情与 Span 树
     */
    AgentTraceDtos.TraceRunDetail getRunDetail(String runId);

    /**
     * 聚合查询指定时间窗口内的运行监控大盘指标与时间序列趋势。
     *
     * @param hours     回溯小时数（默认 24，最大 720）
     * @param agentCode 可选 Agent 编码过滤
     * @return 运行监控指标总览
     */
    AgentTraceDtos.TraceMetricsOverview getMetricsOverview(Integer hours, String agentCode);

    /**
     * 将指定运行轨迹一键转化为标准 Eval 评测用例结构（含 JSONL 行，供评测中心导入）。
     *
     * @param runId 运行 ID
     * @return 评测用例结构与 JSONL 文本
     */
    AgentTraceDtos.TraceEvalCaseExport exportEvalCase(String runId);
}
