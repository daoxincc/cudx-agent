package com.cudx.cloud.job.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.job.dto.ExecutorServiceVO;
import com.cudx.cloud.job.dto.JobInfoQuery;
import com.cudx.cloud.job.dto.JobInfoSaveRequest;
import com.cudx.cloud.job.dto.JobTriggerRequest;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.service.JobInfoService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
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

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 定时任务定义管理控制器。
 */
@Tag(name = "定时任务管理")
@RestController
@RequestMapping("/api/v1/jobs")
public class JobInfoController {

    private final JobInfoService jobInfoService;

    /**
     * 构造定时任务定义管理控制器。
     *
     * @param jobInfoService 定时任务定义服务
     */
    public JobInfoController(JobInfoService jobInfoService) {
        this.jobInfoService = jobInfoService;
    }

    /**
     * 分页查询定时任务列表。
     *
     * @param query 查询参数
     * @return 任务分页结果
     */
    @Operation(summary = "分页查询定时任务列表")
    @RequirePermission("menu:jobs:list")
    @GetMapping
    public R<PageResult<JobInfoEntity>> page(@ModelAttribute JobInfoQuery query) {
        return R.ok(jobInfoService.page(query));
    }

    /**
     * 查询单个定时任务详情。
     *
     * @param id 任务主键
     * @return 任务定义实体
     */
    @Operation(summary = "查询定时任务详情")
    @RequirePermission("menu:jobs:list")
    @GetMapping("/{id}")
    public R<JobInfoEntity> getById(@PathVariable("id") UUID id) {
        return R.ok(jobInfoService.getById(id));
    }

    /**
     * 新增定时任务。
     *
     * @param request 任务保存请求体
     * @return 新增后的任务实体
     */
    @Operation(summary = "新增定时任务")
    @RequirePermission("job:info:create")
    @PostMapping
    public R<JobInfoEntity> create(@Valid @RequestBody JobInfoSaveRequest request) {
        return R.ok(jobInfoService.create(request));
    }

    /**
     * 编辑定时任务。
     *
     * @param id      任务主键
     * @param request 任务保存请求体
     * @return 更新后的任务实体
     */
    @Operation(summary = "编辑定时任务")
    @RequirePermission("job:info:update")
    @PutMapping("/{id}")
    public R<JobInfoEntity> update(
            @PathVariable("id") UUID id,
            @Valid @RequestBody JobInfoSaveRequest request
    ) {
        return R.ok(jobInfoService.update(id, request));
    }

    /**
     * 删除定时任务（逻辑删除）。
     *
     * @param id 任务主键
     * @return 统一响应结果
     */
    @Operation(summary = "删除定时任务")
    @RequirePermission("job:info:delete")
    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable("id") UUID id) {
        jobInfoService.delete(id);
        return R.ok();
    }

    /**
     * 启动定时任务。
     *
     * @param id 任务主键
     * @return 更新后的任务实体
     */
    @Operation(summary = "启动定时任务")
    @RequirePermission("job:info:toggle")
    @PostMapping("/{id}/start")
    public R<JobInfoEntity> start(@PathVariable("id") UUID id) {
        return R.ok(jobInfoService.start(id));
    }

    /**
     * 暂停定时任务。
     *
     * @param id 任务主键
     * @return 更新后的任务实体
     */
    @Operation(summary = "暂停定时任务")
    @RequirePermission("job:info:toggle")
    @PostMapping("/{id}/stop")
    public R<JobInfoEntity> stop(@PathVariable("id") UUID id) {
        return R.ok(jobInfoService.stop(id));
    }

    /**
     * 手动立即触发一次定时任务。
     *
     * @param id      任务主键
     * @param request 可选的临时覆盖参数
     * @return 本次触发生成的执行日志 ID
     */
    @Operation(summary = "手动触发一次定时任务")
    @RequirePermission("job:info:trigger")
    @PostMapping("/{id}/trigger")
    public R<UUID> trigger(
            @PathVariable("id") UUID id,
            @RequestBody(required = false) JobTriggerRequest request
    ) {
        String overrideParam = request != null ? request.getParam() : null;
        return R.ok(jobInfoService.triggerOnce(id, overrideParam));
    }

    /**
     * 预览未来若干次触发时间（供前端表单校验 Cron / 固定频率表达式）。
     *
     * @param scheduleType 调度类型（CRON / FIX_RATE / ONCE）
     * @param scheduleConf 调度配置
     * @param count        预览条数（默认 5）
     * @return 未来触发时间列表
     */
    @Operation(summary = "预览未来触发时间")
    @RequirePermission("menu:jobs:list")
    @GetMapping("/next-trigger-times")
    public R<List<OffsetDateTime>> previewNextTimes(
            @RequestParam("scheduleType") String scheduleType,
            @RequestParam("scheduleConf") String scheduleConf,
            @RequestParam(value = "count", defaultValue = "5") int count
    ) {
        return R.ok(jobInfoService.previewNextTimes(scheduleType, scheduleConf, count));
    }

    /**
     * 获取当前 Nacos 在线的微服务执行器与已注册处理器清单。
     *
     * @return 执行器服务列表
     */
    @Operation(summary = "查询在线执行器与处理器清单")
    @RequirePermission("menu:jobs:list")
    @GetMapping("/executors")
    public R<List<ExecutorServiceVO>> listExecutors() {
        return R.ok(jobInfoService.listExecutors());
    }
}
