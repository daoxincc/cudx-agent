package com.cudx.cloud.job.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.job.dto.JobLogQuery;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.service.JobLogService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 定时任务执行日志控制器。
 */
@Tag(name = "定时任务执行日志")
@RestController
@RequestMapping("/jobs/logs")
public class JobLogController {

    private final JobLogService jobLogService;

    /**
     * 构造定时任务执行日志控制器。
     *
     * @param jobLogService 任务执行日志服务
     */
    public JobLogController(JobLogService jobLogService) {
        this.jobLogService = jobLogService;
    }

    /**
     * 分页查询任务执行日志。
     *
     * @param query 查询参数
     * @return 日志分页结果
     */
    @Operation(summary = "分页查询任务执行日志")
    @RequirePermission("menu:jobs:logs")
    @GetMapping
    public R<PageResult<JobLogEntity>> page(@ModelAttribute JobLogQuery query) {
        return R.ok(jobLogService.page(query));
    }

    /**
     * 查询单条执行日志详情。
     *
     * @param id 日志主键
     * @return 日志实体
     */
    @Operation(summary = "查询任务执行日志详情")
    @RequirePermission("menu:jobs:logs")
    @GetMapping("/{id}")
    public R<JobLogEntity> getById(@PathVariable("id") UUID id) {
        return R.ok(jobLogService.getById(id));
    }

    /**
     * 人工终止正在运行的任务实例。
     *
     * @param id 执行日志主键
     * @return 远端是否确认中断
     */
    @Operation(summary = "终止运行中的任务实例")
    @RequirePermission("job:log:kill")
    @PostMapping("/{id}/kill")
    public R<Boolean> kill(@PathVariable("id") UUID id) {
        return R.ok(jobLogService.kill(id));
    }

    /**
     * 清理指定保留天数之前的历史执行日志。
     *
     * @param retentionDays 保留天数（默认 30，最小 1）
     * @return 清理的日志条数
     */
    @Operation(summary = "清理历史执行日志")
    @RequirePermission(JobLogService.CLEAN_PERMISSION)
    @DeleteMapping("/clean")
    public R<Integer> clean(@RequestParam(value = "retentionDays", defaultValue = "30") int retentionDays) {
        return R.ok(jobLogService.cleanBeforeDays(retentionDays));
    }
}
