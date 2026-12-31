package com.cudx.cloud.job.service;

import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.job.dto.JobLogQuery;
import com.cudx.cloud.job.entity.JobLogEntity;

import java.util.UUID;

/**
 * 定时任务执行日志业务接口。
 */
public interface JobLogService {

    /** 内置历史日志清理处理器标识。 */
    String CLEAN_HANDLER = "jobLogCleanJob";

    /** 清理任务日志的功能权限。 */
    String CLEAN_PERMISSION = "job:log:clean";

    /**
     * 分页查询任务执行日志。
     *
     * @param query 查询参数
     * @return 分页结果
     */
    PageResult<JobLogEntity> page(JobLogQuery query);

    /**
     * 查询单条执行日志详情。
     *
     * @param id 日志主键
     * @return 日志实体
     */
    JobLogEntity getById(UUID id);

    /**
     * 处理来自执行器的结果回调（更新状态、触发自动重试或发送失败告警）。
     *
     * @param request 回调请求体
     */
    void handleCallback(JobCallbackRequest request);

    /**
     * 人工终止正在运行的任务实例。
     *
     * @param logId 执行日志主键
     * @return 远端是否确认中断
     */
    boolean kill(UUID logId);

    /**
     * 清理指定天数之前的历史执行日志。
     *
     * @param retentionDays 保留天数（默认 30，最小 1）
     * @return 清理的日志条数
     */
    int cleanBeforeDays(int retentionDays);

    /**
     * 根据清理任务的执行日志确定租户，仅清理该租户已结束的日志。
     *
     * @param logId 清理任务本次执行日志
     * @param retentionDays 保留天数
     * @return 删除条数
     */
    int cleanForExecution(UUID logId, int retentionDays);
}
