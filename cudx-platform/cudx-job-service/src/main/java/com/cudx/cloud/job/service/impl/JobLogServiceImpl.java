package com.cudx.cloud.job.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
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
import com.cudx.cloud.job.enums.JobTriggerStatus;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobLogMapper;
import com.cudx.cloud.job.scheduler.JobAlarmService;
import com.cudx.cloud.job.scheduler.JobDispatcher;
import com.cudx.cloud.job.scheduler.JobSchedulerEngine;
import com.cudx.cloud.job.service.JobLogService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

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
        List<UUID> authorizedJobIds = authorizedJobs(user, tenantId);
        if (authorizedJobIds != null && authorizedJobIds.isEmpty()) {
            return PageResult.empty(current, size);
        }

        LambdaQueryWrapper<JobLogEntity> wrapper = new LambdaQueryWrapper<JobLogEntity>()
                .eq(JobLogEntity::getTenantId, tenantId)
                .in(authorizedJobIds != null, JobLogEntity::getJobId, authorizedJobIds)
                .eq(q.getJobId() != null, JobLogEntity::getJobId, q.getJobId())
                .like(StringUtils.hasText(q.getJobCode()), JobLogEntity::getJobCode,
                        q.getJobCode() != null ? q.getJobCode().trim() : null)
                .eq(StringUtils.hasText(q.getTriggerType()), JobLogEntity::getTriggerType, q.getTriggerType())
                .eq(StringUtils.hasText(q.getHandleStatus()), JobLogEntity::getHandleStatus, q.getHandleStatus())
                .orderByDesc(JobLogEntity::getTriggerTime)
                .orderByDesc(JobLogEntity::getId);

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
            // 有效回调即为送达证明。按数据库当前状态保留先到的正式回执，避免读取后并发覆盖。
            uw.set(JobLogEntity::getHandleStatus, request.handleStatus().name())
                    .setSql("trigger_msg = CASE WHEN trigger_status = {0} THEN trigger_msg ELSE {1} END",
                            JobTriggerStatus.SUCCESS.name(), "执行器回调已确认送达")
                    .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.SUCCESS.name());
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
            // 执行器输出可能含空字符，直接写入文本列会导致回调反复回滚。
            String message = request.handleMsg().replace('\0', '\uFFFD');
            logEntity.setHandleMsg(message);
            uw.set(JobLogEntity::getHandleMsg, message);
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
            // 仅允许原版本的执行失败触发重试。旧日志没有快照时保留失败告警。
            if (currentAttempt < maxRetry && logEntity.getScheduleVersion() != null
                    && logEntity.getScheduleVersion().equals(job.getScheduleVersion())) {
                long delaySec = Math.min(60L, 5L * (currentAttempt + 1));
                // 同事务持久化，防止提交成功后进程退出造成重试丢失。
                schedulerEngine.scheduleRetry(job, delaySec, logEntity);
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
        int changed = jobLogMapper.update(activeLog(entity.getId())
                .set(JobLogEntity::getHandleStatus, JobHandleStatus.KILLED.name())
                // 使用更新时的行值，避免漏掉并发到达的开始回调；尚未开始的任务执行耗时为零。
                .setSql("handle_end_time = statement_timestamp()")
                .setSql("duration_ms = GREATEST(0, FLOOR(EXTRACT(EPOCH FROM "
                        + "(statement_timestamp() - handle_start_time)) * 1000))::bigint")
                .set(JobLogEntity::getHandleMsg, "已人工标记为终止，尚未收到执行器确认"));
        if (changed == 0) {
            return false;
        }
        // 鉴权后可能发生故障转移。终止成功后派发线程不能再变更目标，重新读取最终地址。
        JobLogEntity latest = jobLogMapper.selectOne(new LambdaQueryWrapper<JobLogEntity>()
                .select(JobLogEntity::getId, JobLogEntity::getJobId,
                        JobLogEntity::getHandlerName, JobLogEntity::getExecutorAddress)
                .eq(JobLogEntity::getTenantId, currentTenant())
                .eq(JobLogEntity::getId, entity.getId()));
        if (latest == null || !dispatcher.killRemote(latest)) {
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
    @DataChangeAudit("清理历史任务日志")
    public int cleanBeforeDays(int retentionDays) {
        UserContext user = UserContextHolder.requireUser();
        String tenantId = currentTenant();
        return deleteFinished(tenantId, authorizedJobs(user, tenantId), retentionDays);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("定时清理历史任务日志")
    public int cleanForExecution(UUID logId, int retentionDays) {
        // 后台执行器没有登录态，租户只能取自调度中心写入的执行记录。
        JobLogEntity execution = logId == null ? null : jobLogMapper.selectById(logId);
        if (execution == null || !StringUtils.hasText(execution.getTenantId())
                || isTerminal(execution.getHandleStatus()) || !CLEAN_HANDLER.equals(execution.getHandlerName())) {
            // 无权访问该任务执行日志
            throw BusinessException.of(JobErrorCode.JOB_LOG_ACCESS_DENIED);
        }
        return deleteFinished(execution.getTenantId(), null, retentionDays);
    }

    /**
     * 分页和手动清理共用任务数据范围。
     *
     * @param user 当前用户
     * @param tenantId 租户标识
     * @return 可见任务标识，空列表表示无权限，null 表示租户内全部可见
     */
    private List<UUID> authorizedJobs(UserContext user, String tenantId) {
        if (user.canAccessAllOrgs()) {
            return null;
        }
        return jobInfoMapper.selectList(new LambdaQueryWrapper<JobInfoEntity>()
                        .select(JobInfoEntity::getId, JobInfoEntity::getOrgId,
                                JobInfoEntity::getOwnerUserId, JobInfoEntity::getCreatedBy)
                        .eq(JobInfoEntity::getTenantId, tenantId))
                .stream()
                .filter(job -> DataScopeValidator.canAccess(user, job.getOrgId(), resolveJobCreator(job)))
                .map(JobInfoEntity::getId)
                .toList();
    }

    /**
     * 清理授权范围内的历史终态日志，保留排队中和执行中的记录。
     *
     * @param tenantId 租户标识
     * @param jobs 授权任务标识，null 表示整个租户
     * @param retentionDays 保留天数
     * @return 清理条数
     */
    private int deleteFinished(String tenantId, List<UUID> jobs, int retentionDays) {
        if (jobs != null && jobs.isEmpty()) {
            return 0;
        }
        return jobLogMapper.delete(new LambdaQueryWrapper<JobLogEntity>()
                .eq(JobLogEntity::getTenantId, tenantId)
                .in(jobs != null, JobLogEntity::getJobId, jobs)
                .in(JobLogEntity::getHandleStatus, JobHandleStatus.SUCCESS.name(), JobHandleStatus.FAILED.name(),
                        JobHandleStatus.TIMEOUT.name(), JobHandleStatus.KILLED.name())
                .notInSql(JobLogEntity::getId,
                        "SELECT source_log_id FROM job_center.job_plan WHERE source_log_id IS NOT NULL")
                .lt(JobLogEntity::getTriggerTime, OffsetDateTime.now().minusDays(Math.max(1, retentionDays))));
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
