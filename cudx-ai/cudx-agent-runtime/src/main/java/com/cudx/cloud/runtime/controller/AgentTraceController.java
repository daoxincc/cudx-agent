package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.runtime.dto.AgentTraceDtos;
import com.cudx.cloud.runtime.dto.AgentTraceRunQuery;
import com.cudx.cloud.runtime.service.AgentTraceQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 全链路可观测性（Trace Explorer）查询与监控指标接口。
 */
@Tag(name = "Agent 全链路可观测", description = "提供层级化 Span 树追踪、TTFT/成功率大盘指标与评测用例导出")
@RestController
@RequestMapping("/traces")
public class AgentTraceController {

    private final AgentTraceQueryService traceQueryService;

    /**
     * 构造 Agent Trace 控制器。
     *
     * @param traceQueryService Trace 查询与聚合服务
     */
    public AgentTraceController(AgentTraceQueryService traceQueryService) {
        this.traceQueryService = traceQueryService;
    }

    /**
     * 多条件分页查询 Agent 运行轨迹列表。
     *
     * @param query 筛选与分页参数
     * @return 运行轨迹分页列表
     */
    @Operation(summary = "分页查询 Agent 运行轨迹列表")
    @RequirePermission("ai:trace:view")
    @GetMapping("/runs")
    public R<PageResult<AgentTraceDtos.TraceRunSummary>> pageRuns(@ModelAttribute AgentTraceRunQuery query) {
        return R.ok(traceQueryService.pageRuns(query));
    }

    /**
     * 获取单次运行轨迹详情及层级化 Span 瀑布树。
     *
     * @param runId 运行 ID
     * @return Run 详情与 Span 树
     */
    @Operation(summary = "查询单次 Run 详情与 Span 瀑布树")
    @RequirePermission("ai:trace:view")
    @GetMapping("/runs/{runId}")
    public R<AgentTraceDtos.TraceRunDetail> getRunDetail(@PathVariable String runId) {
        return R.ok(traceQueryService.getRunDetail(runId));
    }

    /**
     * 查询指定时间窗口内的运行监控大盘核心指标与趋势序列。
     *
     * @param hours     回溯小时数（默认 24）
     * @param agentCode 可选 Agent 编码过滤
     * @return 监控指标总览
     */
    @Operation(summary = "查询运行监控大盘聚合指标与趋势")
    @RequirePermission("ai:trace:view")
    @GetMapping("/metrics")
    public R<AgentTraceDtos.TraceMetricsOverview> getMetricsOverview(
            @RequestParam(required = false) Integer hours,
            @RequestParam(required = false) String agentCode
    ) {
        return R.ok(traceQueryService.getMetricsOverview(hours, agentCode));
    }

    /**
     * 将单次运行轨迹一键转化为标准 Eval 评测用例（含 JSONL 行）。
     *
     * @param runId 运行 ID
     * @return 标准化评测用例与 JSONL 文本
     */
    @Operation(summary = "将运行轨迹一键转化为 Eval 评测用例")
    @RequirePermission("ai:trace:export")
    @PostMapping("/runs/{runId}/export-eval-case")
    public R<AgentTraceDtos.TraceEvalCaseExport> exportEvalCase(@PathVariable String runId) {
        return R.ok(traceQueryService.exportEvalCase(runId));
    }
}
