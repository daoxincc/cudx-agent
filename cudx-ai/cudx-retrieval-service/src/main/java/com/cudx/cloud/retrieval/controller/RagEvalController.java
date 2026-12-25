package com.cudx.cloud.retrieval.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.retrieval.dto.EvalDatasetPageQuery;
import com.cudx.cloud.retrieval.dto.EvalQueryPageQuery;
import com.cudx.cloud.retrieval.dto.EvalResultPageQuery;
import com.cudx.cloud.retrieval.dto.EvalRunPageQuery;
import com.cudx.cloud.retrieval.dto.RagEvalRequests;
import com.cudx.cloud.retrieval.service.RagEvalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

/**
 * RAG 检索评测与错误归因分析 REST 控制器。
 * <p>
 * 提供评测集管理、Query 批量导入、异步评测实验执行、Top-20 候选全链路打分透视、
 * 人工改标复核重算、A/B Diff 对比及 JSONL 导出能力。
 */
@Tag(name = "检索评测与归因", description = "RAG 评测集维护、实验运行、Top-20 候选全链路错误归因与 A/B 对比")
@RestController
@RequestMapping("/rag/eval")
public class RagEvalController {

    private final RagEvalService evalService;

    /**
     * 构造检索评测与归因控制器。
     *
     * @param evalService 检索评测与归因应用服务
     */
    public RagEvalController(RagEvalService evalService) {
        this.evalService = evalService;
    }

    /** 分页查询评测集列表 */
    @Operation(summary = "分页查询评测集")
    @RequirePermission({"kb:eval:view", "kb:eval:manage", "kb:manage"})
    @GetMapping("/datasets")
    public R<PageResult<Map<String, Object>>> pageDatasets(@ModelAttribute EvalDatasetPageQuery query) {
        return R.ok(evalService.pageDatasets(query));
    }

    /** 新建评测集 */
    @Operation(summary = "新建评测集")
    @RequirePermission({"kb:eval:manage", "kb:manage"})
    @PostMapping("/datasets")
    public R<Map<String, Object>> createDataset(@RequestBody RagEvalRequests.SaveDatasetRequest req) {
        return R.ok(evalService.createDataset(req));
    }

    /** 删除评测集 */
    @Operation(summary = "删除评测集")
    @RequirePermission({"kb:eval:manage", "kb:manage"})
    @DeleteMapping("/datasets/{datasetId}")
    public R<Void> deleteDataset(@PathVariable UUID datasetId) {
        evalService.deleteDataset(datasetId);
        return R.ok(null);
    }

    /** 分页查询评测集 Query 条目 */
    @Operation(summary = "分页查询评测集 Query 条目")
    @RequirePermission({"kb:eval:view", "kb:eval:manage", "kb:manage"})
    @GetMapping("/datasets/{datasetId}/queries")
    public R<PageResult<Map<String, Object>>> pageQueries(@PathVariable UUID datasetId,
                                                          @ModelAttribute EvalQueryPageQuery query) {
        return R.ok(evalService.pageQueries(datasetId, query));
    }

    /** 批量导入评测 Query 条目 */
    @Operation(summary = "批量导入评测 Query 条目")
    @RequirePermission({"kb:eval:manage", "kb:manage"})
    @PostMapping("/datasets/{datasetId}/queries/import")
    public R<Map<String, Object>> importQueries(@PathVariable UUID datasetId,
                                                @RequestBody RagEvalRequests.ImportQueriesRequest req) {
        return R.ok(evalService.importQueries(datasetId, req));
    }

    /** 删除单条评测 Query 条目 */
    @Operation(summary = "删除单条评测 Query 条目")
    @RequirePermission({"kb:eval:manage", "kb:manage"})
    @DeleteMapping("/datasets/{datasetId}/queries/{queryId}")
    public R<Void> deleteQuery(@PathVariable UUID datasetId, @PathVariable UUID queryId) {
        evalService.deleteQuery(datasetId, queryId);
        return R.ok(null);
    }

    /** 分页查询评测实验运行批次 */
    @Operation(summary = "分页查询评测实验批次")
    @RequirePermission({"kb:eval:view", "kb:eval:run", "kb:eval:manage", "kb:manage"})
    @GetMapping("/runs")
    public R<PageResult<Map<String, Object>>> pageRuns(@ModelAttribute EvalRunPageQuery query) {
        return R.ok(evalService.pageRuns(query));
    }

    /** 查询单次评测实验详情 */
    @Operation(summary = "查询评测实验详情")
    @RequirePermission({"kb:eval:view", "kb:eval:run", "kb:eval:manage", "kb:manage"})
    @GetMapping("/runs/{runId}")
    public R<Map<String, Object>> getRunDetail(@PathVariable UUID runId) {
        return R.ok(evalService.getRunDetail(runId));
    }

    /** 发起异步评测实验 */
    @Operation(summary = "发起异步评测实验")
    @RequirePermission({"kb:eval:run", "kb:eval:manage", "kb:manage"})
    @PostMapping("/runs")
    public R<Map<String, Object>> startRun(@RequestBody RagEvalRequests.StartEvalRunRequest req) {
        return R.ok(evalService.startRun(req));
    }

    /** 取消正在运行的评测实验 */
    @Operation(summary = "取消评测实验")
    @RequirePermission({"kb:eval:run", "kb:eval:manage", "kb:manage"})
    @PostMapping("/runs/{runId}/cancel")
    public R<Map<String, Object>> cancelRun(@PathVariable UUID runId) {
        return R.ok(evalService.cancelRun(runId));
    }

    /** 删除单次评测实验 */
    @Operation(summary = "删除评测实验")
    @RequirePermission({"kb:eval:manage", "kb:manage"})
    @DeleteMapping("/runs/{runId}")
    public R<Void> deleteRun(@PathVariable UUID runId) {
        evalService.deleteRun(runId);
        return R.ok(null);
    }

    /** 分页查询单次实验的 Query 评测与归因明细 */
    @Operation(summary = "分页查询实验 Query 评测明细")
    @RequirePermission({"kb:eval:view", "kb:eval:run", "kb:eval:manage", "kb:manage"})
    @GetMapping("/runs/{runId}/results")
    public R<PageResult<Map<String, Object>>> pageResults(@PathVariable UUID runId,
                                                          @ModelAttribute EvalResultPageQuery query) {
        return R.ok(evalService.pageResults(runId, query));
    }

    /** 获取单条 Query 的完整归因详情与 Top-20 候选打分 */
    @Operation(summary = "查询单条 Query 归因透视详情")
    @RequirePermission({"kb:eval:view", "kb:eval:manage", "kb:manage"})
    @GetMapping("/results/{resultId}")
    public R<Map<String, Object>> getResultDetail(@PathVariable UUID resultId) {
        return R.ok(evalService.getResultDetail(resultId));
    }

    /** 提交人工复核归因与 Top-20 候选改标并实时重算指标 */
    @Operation(summary = "人工复核归因与改标重算")
    @RequirePermission({"kb:eval:manage", "kb:manage"})
    @PutMapping("/results/{resultId}/review")
    public R<Map<String, Object>> reviewResult(@PathVariable UUID resultId,
                                               @RequestBody RagEvalRequests.ReviewEvalResultRequest req) {
        return R.ok(evalService.reviewResult(resultId, req));
    }

    /** 对比两次评测实验的指标与 Query 级差异（A/B Diff） */
    @Operation(summary = "两次评测实验 A/B 差异对比")
    @RequirePermission({"kb:eval:view", "kb:eval:run", "kb:eval:manage", "kb:manage"})
    @GetMapping("/runs/diff")
    public R<Map<String, Object>> diffRuns(@RequestParam UUID baseRunId, @RequestParam UUID targetRunId) {
        return R.ok(evalService.diffRuns(baseRunId, targetRunId));
    }

    /** 导出指定评测实验的完整错误分析 JSONL 文件 */
    @Operation(summary = "导出评测错误分析 JSONL")
    @RequirePermission({"kb:eval:view", "kb:eval:manage", "kb:manage"})
    @GetMapping("/runs/{runId}/export")
    public ResponseEntity<byte[]> exportRunJsonl(@PathVariable UUID runId) {
        String jsonl = evalService.exportRunJsonl(runId);
        byte[] bytes = jsonl.getBytes(StandardCharsets.UTF_8);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("application", "x-ndjson", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("rag-eval-" + runId + ".jsonl", StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }
}
