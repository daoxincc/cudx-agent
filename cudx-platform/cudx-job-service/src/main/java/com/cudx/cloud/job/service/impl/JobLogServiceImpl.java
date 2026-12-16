package com.cudx.cloud.job.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.job.dto.JobLogQuery;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.enums.JobHandleStatus;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobLogMapper;
import com.cudx.cloud.job.scheduler.JobAlarmService;
import com.cudx.cloud.job.scheduler.JobDispatcher;
import com.cudx.cloud.job.scheduler.JobSchedulerEngine;
import com.cudx.cloud.job.service.JobLogService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 定时任务执行日志业务实现。
 */
@Service
public class JobLogServiceImpl implements JobLogService {

    private final JobLogMapper jobLogMapper;
    private final JobInfoMapper jobInfoMapper;
    private final JobDispatcher dispatcher;
    private final JobSchedulerEngine schedulerEngine;
    private final JobAlarmService alarmService;

    /**
     * 构造执行日志业务服务。
     *
     * @param jobLogMapper    执行日志 Mapper
     * @param jobInfoMapper   任务定义 Mapper
     * @param dispatcher      任务分发器
     * @param schedulerEngine 调度引擎
     * @param alarmService    失败告警服务
     */
    public JobLogServiceImpl(
            JobLogMapper jobLogMapper,
            JobInfoMapper jobInfoMapper,
            JobDispatcher dispatcher,
            JobSchedulerEngine schedulerEngine,
            JobAlarmService alarmService
    ) {
        this.jobLogMapper = jobLogMapper;
        this.jobInfoMapper = jobInfoMapper;
        this.dispatcher = dispatcher;
        this.schedulerEngine = schedulerEngine;
        this.alarmService = alarmService;
    }

    @Override
    public PageResult<JobLogEntity> page(JobLogQuery query) {
        JobLogQuery q = query != null ? query : new JobLogQuery();
        long current = Math.max(1L, q.getPage());
        long size = Math.min(100L, Math.max(1L, q.getSize()));

        LambdaQueryWrapper<JobLogEntity> wrapper = new LambdaQueryWrapper<JobLogEntity>()
                .eq(JobLogEntity::getTenantId, currentTenant())
                .eq(q.getJobId() != null, JobLogEntity::getJobId, q.getJobId())
                .like(StringUtils.hasText(q.getJobCode()), JobLogEntity::getJobCode,
                        q.getJobCode() != null ? q.getJobCode().trim() : null)
                .eq(StringUtils.hasText(q.getTriggerType()), JobLogEntity::getTriggerType, q.getTriggerType())
                .eq(StringUtils.hasText(q.getHandleStatus()), JobLogEntity::getHandleStatus, q.getHandleStatus())
                .orderByDesc(JobLogEntity::getTriggerTime);

        Page<JobLogEntity> page = jobLogMapper.selectPage(new Page<>(current, size), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), current, size);
    }

    @Override
    public JobLogEntity getById(UUID id) {
        JobLogEntity entity = jobLogMapper.selectById(id);
        if (entity == null) {
            throw BusinessException.notFound("任务执行日志不存在");
        }
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void handleCallback(JobCallbackRequest request) {
        if (request == null || request.logId() == null) {
            return;
        }
        JobLogEntity logEntity = jobLogMapper.selectById(request.logId());
        if (logEntity == null) {
            return;
        }
        // 已是终态（SUCCESS/FAILED/TIMEOUT/KILLED）则不再被旧的 RUNNING 回调覆盖
        if (isTerminal(logEntity.getHandleStatus())
                && JobHandleStatus.RUNNING.name().equalsIgnoreCase(request.handleStatus())) {
            return;
        }

        if (StringUtils.hasText(request.handleStatus())) {
            logEntity.setHandleStatus(request.handleStatus().trim().toUpperCase());
        }
        if (request.handleStartTime() != null) {
            logEntity.setHandleStartTime(request.handleStartTime());
        }
        if (request.handleEndTime() != null) {
            logEntity.setHandleEndTime(request.handleEndTime());
        }
        if (request.durationMs() != null) {
            logEntity.setDurationMs(request.durationMs());
        }
        if (request.handleMsg() != null) {
            logEntity.setHandleMsg(request.handleMsg());
        }
        jobLogMapper.updateById(logEntity);

        // 失败或超时：优先判断是否仍有剩余重试次数，重试耗尽后发送站内信告警
        if (JobHandleStatus.FAILED.name().equals(logEntity.getHandleStatus())
                || JobHandleStatus.TIMEOUT.name().equals(logEntity.getHandleStatus())) {
            JobInfoEntity job = jobInfoMapper.selectById(logEntity.getJobId());
            if (job == null) {
                return;
            }
            int maxRetry = job.getRetryCount() != null ? job.getRetryCount() : 0;
            int currentAttempt = logEntity.getRetryAttempt() != null ? logEntity.getRetryAttempt() : 0;
            if (currentAttempt < maxRetry) {
                long delaySec = Math.min(60L, 5L * (currentAttempt + 1));
                schedulerEngine.scheduleRetry(job, delaySec, currentAttempt + 1, logEntity.getJobParam());
            } else {
                alarmService.sendFailureAlarm(job, logEntity, logEntity.getHandleMsg());
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean kill(UUID logId) {
        JobLogEntity entity = getById(logId);
        if (isTerminal(entity.getHandleStatus())) {
            return false;
        }
        boolean killed = dispatcher.killRemote(entity);
        OffsetDateTime now = OffsetDateTime.now();
        entity.setHandleStatus(JobHandleStatus.KILLED.name());
        entity.setHandleEndTime(now);
        if (entity.getTriggerTime() != null) {
            entity.setDurationMs(Math.max(0L, Duration.between(entity.getTriggerTime(), now).toMillis()));
        }
        entity.setHandleMsg(killed ? "已向执行器下发终止指令并中断执行" : "已人工标记为终止（执行器未响应或任务已结束）");
        jobLogMapper.updateById(entity);
        return killed;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int cleanBeforeDays(int retentionDays) {
        int days = Math.max(1, retentionDays);
        OffsetDateTime cutoff = OffsetDateTime.now().minusDays(days);
        return jobLogMapper.deleteBefore(cutoff);
    }

    private boolean isTerminal(String status) {
        if (!StringUtils.hasText(status)) {
            return false;
        }
        return JobHandleStatus.SUCCESS.name().equalsIgnoreCase(status)
                || JobHandleStatus.FAILED.name().equalsIgnoreCase(status)
                || JobHandleStatus.TIMEOUT.name().equalsIgnoreCase(status)
                || JobHandleStatus.KILLED.name().equalsIgnoreCase(status);
    }

    private String currentTenant() {
        UserContext user = UserContextHolder.get();
        return user != null && StringUtils.hasText(user.tenantId()) ? user.tenantId() : TenantConstants.DEFAULT_TENANT;
    }
}
