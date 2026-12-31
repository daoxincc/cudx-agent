package com.cudx.cloud.job.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.job.dto.JobLogQuery;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.job.enums.JobErrorCode;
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
import java.util.List;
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
        UserContext user = UserContextHolder.get();
        JobLogQuery q = query != null ? query : new JobLogQuery();
        long current = Math.max(1L, q.getPage());
        long size = Math.min(100L, Math.max(1L, q.getSize()));
        if (user == null || !user.isAuthenticated()) {
            return PageResult.empty(current, size);
        }

        String tenantId = currentTenant();
        List<UUID> authorizedJobIds = null;
        if (!user.canAccessAllOrgs()) {
            List<JobInfoEntity> tenantJobs = jobInfoMapper.selectList(
                    new LambdaQueryWrapper<JobInfoEntity>()
                            .select(JobInfoEntity::getId, JobInfoEntity::getOrgId,
                                    JobInfoEntity::getOwnerUserId, JobInfoEntity::getCreatedBy)
                            .eq(JobInfoEntity::getTenantId, tenantId)
            );
            authorizedJobIds = tenantJobs.stream()
                    .filter(job -> DataScopeValidator.canAccess(user, job.getOrgId(), resolveJobCreator(job)))
                    .map(JobInfoEntity::getId)
                    .toList();
            if (authorizedJobIds.isEmpty()) {
                return PageResult.empty(current, size);
            }
        }

        LambdaQueryWrapper<JobLogEntity> wrapper = new LambdaQueryWrapper<JobLogEntity>()
                .eq(JobLogEntity::getTenantId, tenantId)
                .in(authorizedJobIds != null, JobLogEntity::getJobId, authorizedJobIds)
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
        UserContext user = UserContextHolder.requireUser();
        String tenantId = currentTenant();
        JobLogEntity entity = jobLogMapper.selectOne(new LambdaQueryWrapper<JobLogEntity>()
                .eq(JobLogEntity::getTenantId, tenantId)
                .eq(JobLogEntity::getId, id));
        if (entity == null) {
            // 任务执行日志不存在
            throw BusinessException.of(JobErrorCode.JOB_LOG_NOT_FOUND);
        }
        if (!user.canAccessAllOrgs()) {
            JobInfoEntity job = entity.getJobId() != null
                    ? jobInfoMapper.selectOne(new LambdaQueryWrapper<JobInfoEntity>()
                            .eq(JobInfoEntity::getTenantId, tenantId)
                            .eq(JobInfoEntity::getId, entity.getJobId()))
                    : null;
            if (job == null) {
                // 无权访问该任务执行日志
                throw BusinessException.of(JobErrorCode.JOB_LOG_ACCESS_DENIED);
            }
            DataScopeValidator.assertCanAccess(user, job.getOrgId(), resolveJobCreator(job));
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
        // 终态不可逆，等待事件不能将运行中的任务回退到排队状态。
        if (isTerminal(logEntity.getHandleStatus()) || request.handleStatus() == JobHandleStatus.WAITING) {
            return;
        }

        LambdaUpdateWrapper<JobLogEntity> uw = activeLog(logEntity.getId());
        boolean hasChanges = false;
        if (request.handleStatus() != null) {
            logEntity.setHandleStatus(request.handleStatus().name());
            uw.set(JobLogEntity::getHandleStatus, request.handleStatus().name());
            hasChanges = true;
        }
        if (request.handleStartTime() != null) {
            logEntity.setHandleStartTime(request.handleStartTime());
            uw.set(JobLogEntity::getHandleStartTime, request.handleStartTime());
            hasChanges = true;
        }
        if (request.handleEndTime() != null) {
            logEntity.setHandleEndTime(request.handleEndTime());
            uw.set(JobLogEntity::getHandleEndTime, request.handleEndTime());
            hasChanges = true;
        }
        if (request.durationMs() != null) {
            logEntity.setDurationMs(request.durationMs());
            uw.set(JobLogEntity::getDurationMs, request.durationMs());
            hasChanges = true;
        }
        if (request.handleMsg() != null) {
            logEntity.setHandleMsg(request.handleMsg());
            uw.set(JobLogEntity::getHandleMsg, request.handleMsg());
            hasChanges = true;
        }
        // 仅局部更新执行阶段字段，严禁覆盖调度器并发写入的 trigger_status / trigger_msg
        if (!hasChanges || jobLogMapper.update(uw) == 0) {
            return;
        }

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
                JobTransactionActions.afterCommit(() ->
                        schedulerEngine.scheduleRetry(job, delaySec, currentAttempt + 1, logEntity.getJobParam()));
            } else {
                JobTransactionActions.afterCommit(() -> alarmService.sendFailureAlarm(job, logEntity, logEntity.getHandleMsg()));
            }
        }
    }

    @Override
    public boolean kill(UUID logId) {
        JobLogEntity entity = getById(logId);
        if (isTerminal(entity.getHandleStatus())) {
            return false;
        }
        OffsetDateTime now = OffsetDateTime.now();
        long durationMs = entity.getTriggerTime() != null
                ? Math.max(0L, Duration.between(entity.getTriggerTime(), now).toMillis()) : 0L;
        // 先用单条自动提交的条件更新取得终止权，避免重复请求和完成回调抢占同一终态。
        int changed = jobLogMapper.update(activeLog(entity.getId())
                .set(JobLogEntity::getHandleStatus, JobHandleStatus.KILLED.name())
                .set(JobLogEntity::getHandleEndTime, now)
                .set(JobLogEntity::getDurationMs, durationMs)
                .set(JobLogEntity::getHandleMsg, "已人工标记为终止，尚未收到执行器确认"));
        if (changed == 0 || !dispatcher.killRemote(entity)) {
            return false;
        }
        jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, entity.getId())
                .eq(JobLogEntity::getHandleStatus, JobHandleStatus.KILLED.name())
                .set(JobLogEntity::getHandleMsg, "已向执行器下发终止指令并中断执行"));
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int cleanBeforeDays(int retentionDays) {
        int days = Math.max(1, retentionDays);
        OffsetDateTime cutoff = OffsetDateTime.now().minusDays(days);
        return jobLogMapper.deleteBefore(cutoff);
    }

    /**
     * 判断执行状态是否已进入不可逆终态（SUCCESS / FAILED / TIMEOUT / KILLED）。
     *
     * @param status 执行状态编码
     * @return 已进入终态返回 {@code true}
     */
    private boolean isTerminal(String status) {
        if (!StringUtils.hasText(status)) {
            return false;
        }
        return JobHandleStatus.SUCCESS.name().equalsIgnoreCase(status)
                || JobHandleStatus.FAILED.name().equalsIgnoreCase(status)
                || JobHandleStatus.TIMEOUT.name().equalsIgnoreCase(status)
                || JobHandleStatus.KILLED.name().equalsIgnoreCase(status);
    }

    /**
     * 获取当前登录用户上下文中的租户标识，缺失时回退默认租户。
     *
     * @return 当前租户标识
     */
    private String currentTenant() {
        UserContext user = UserContextHolder.get();
        return user != null && StringUtils.hasText(user.tenantId()) ? user.tenantId() : TenantConstants.DEFAULT_TENANT;
    }

    /**
     * 提取任务归属人标识（优先返回 UUID 形式的 ownerUserId，其次回退 createdBy）。
     *
     * @param job 定时任务实体
     * @return 创建人标识
     */
    private String resolveJobCreator(JobInfoEntity job) {
        if (job.getOwnerUserId() != null) {
            return job.getOwnerUserId().toString();
        }
        return job.getCreatedBy();
    }

    /**
     * 在数据库写入时复核执行状态，避免晚到的回调和人工终止覆盖已提交的终态。
     *
     * @param id 日志标识
     * @return 仅匹配未完成日志的更新条件
     */
    private LambdaUpdateWrapper<JobLogEntity> activeLog(UUID id) {
        return new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, id)
                .in(JobLogEntity::getHandleStatus, JobHandleStatus.WAITING.name(), JobHandleStatus.RUNNING.name());
    }
}
