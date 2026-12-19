package com.cudx.cloud.job.scheduler;

import com.cudx.cloud.job.constant.JobStatusConstants;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.enums.JobTriggerType;
import com.cudx.cloud.job.enums.JobMisfireStrategy;
import com.cudx.cloud.job.enums.JobScheduleType;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobLogMapper;
import com.cudx.cloud.job.mapper.JobSchedulerLockMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetAddress;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 定时任务高可用分布式调度内核。
 * <p>
 * 包含两大后台守护循环：
 * <ul>
 *     <li><b>主预读调度循环</b>：每秒在数据库事务内通过 {@code FOR UPDATE SKIP LOCKED} 抢占未来 N 秒到期任务，
 *         计算下一轮触发时间并交由延时调度器精准投递至 {@link JobDispatcher}</li>
 *     <li><b>超时巡检循环</b>：通过 {@code job_scheduler_lock} 互斥抢锁，定期标记超时未回调日志为 {@code TIMEOUT} 并发送站内信告警</li>
 * </ul>
 */
@Component
public class JobSchedulerEngine {

    private static final Logger log = LoggerFactory.getLogger(JobSchedulerEngine.class);
    private static final String TIMEOUT_LOCK_NAME = "job-timeout-monitor";

    private final CudxJobSchedulerProperties properties;
    private final JobInfoMapper jobInfoMapper;
    private final JobLogMapper jobLogMapper;
    private final JobSchedulerLockMapper lockMapper;
    private final ScheduleTimeCalculator timeCalculator;
    private final JobDispatcher dispatcher;
    private final JobAlarmService alarmService;
    private final TransactionTemplate transactionTemplate;

    private final String instanceId;
    private final ScheduledExecutorService loopExecutor;
    private final ScheduledExecutorService triggerWheel;

    /**
     * 构造高可用分布式调度引擎。
     *
     * @param properties          调度配置属性
     * @param jobInfoMapper       任务定义 Mapper
     * @param jobLogMapper        任务日志 Mapper
     * @param lockMapper          守护锁 Mapper
     * @param timeCalculator      触发时间计算器
     * @param dispatcher          任务分发器
     * @param alarmService        失败告警服务
     * @param transactionTemplate 编程式事务模板
     */
    public JobSchedulerEngine(
            CudxJobSchedulerProperties properties,
            JobInfoMapper jobInfoMapper,
            JobLogMapper jobLogMapper,
            JobSchedulerLockMapper lockMapper,
            ScheduleTimeCalculator timeCalculator,
            JobDispatcher dispatcher,
            JobAlarmService alarmService,
            TransactionTemplate transactionTemplate
    ) {
        this.properties = properties;
        this.jobInfoMapper = jobInfoMapper;
        this.jobLogMapper = jobLogMapper;
        this.lockMapper = lockMapper;
        this.timeCalculator = timeCalculator;
        this.dispatcher = dispatcher;
        this.alarmService = alarmService;
        this.transactionTemplate = transactionTemplate;
        this.instanceId = resolveInstanceId();
        this.loopExecutor = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "cudx-job-scheduler-loop");
            t.setDaemon(true);
            return t;
        });
        this.triggerWheel = Executors.newScheduledThreadPool(4, r -> {
            Thread t = new Thread(r, "cudx-job-trigger-wheel");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * 启动后台调度扫描与超时巡检循环。
     */
    @PostConstruct
    public void start() {
        if (!properties.isEnabled()) {
            log.info("CUDX Job Scheduler is disabled by configuration.");
            return;
        }
        loopExecutor.scheduleWithFixedDelay(this::scanAndScheduleOnce, 3, 1, TimeUnit.SECONDS);
        int checkSec = Math.max(10, properties.getTimeoutCheckSeconds());
        loopExecutor.scheduleWithFixedDelay(this::scanTimedOutLogs, checkSec, checkSec, TimeUnit.SECONDS);
        log.info("CUDX Job Scheduler started (instanceId={}, preReadSeconds={}s, timeoutCheckSeconds={}s)",
                instanceId, properties.getPreReadSeconds(), checkSec);
    }

    /**
     * 优雅关闭调度器线程池。
     */
    @PreDestroy
    public void stop() {
        loopExecutor.shutdownNow();
        triggerWheel.shutdownNow();
    }

    /**
     * 提交一次延迟重试调度。
     *
     * @param job          任务定义
     * @param delaySeconds 延迟秒数
     * @param nextAttempt  下一次重试序号
     * @param param        执行参数
     */
    public void scheduleRetry(JobInfoEntity job, long delaySeconds, int nextAttempt, String param) {
        triggerWheel.schedule(() -> {
            try {
                dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.RETRY, param, null, nextAttempt));
            } catch (Exception ex) {
                log.error("Retry dispatch failed for jobCode={}: {}", job.getJobCode(), ex.getMessage(), ex);
            }
        }, Math.max(1L, delaySeconds), TimeUnit.SECONDS);
    }

    private void scanAndScheduleOnce() {
        try {
            List<PlannedTrigger> planned = transactionTemplate.execute(status -> claimDueJobsInTx());
            if (planned == null || planned.isEmpty()) {
                return;
            }
            for (PlannedTrigger item : planned) {
                triggerWheel.schedule(() -> {
                    try {
                        dispatcher.dispatch(new JobDispatcher.DispatchCommand(item.job(), JobTriggerType.CRON, null, null, 0));
                    } catch (Exception ex) {
                        log.error("Scheduled dispatch failed for jobCode={}: {}",
                                item.job().getJobCode(), ex.getMessage(), ex);
                    }
                }, Math.max(0L, item.delayMs()), TimeUnit.MILLISECONDS);
            }
        } catch (Exception ex) {
            log.warn("Job scheduler scan tick error: {}", ex.getMessage());
        }
    }

    private List<PlannedTrigger> claimDueJobsInTx() {
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime deadline = now.plusSeconds(Math.max(1, properties.getPreReadSeconds()));
        List<JobInfoEntity> dueJobs = jobInfoMapper.lockDueJobs(deadline, Math.max(10, properties.getBatchSize()));
        if (dueJobs == null || dueJobs.isEmpty()) {
            return List.of();
        }
        List<PlannedTrigger> planned = new ArrayList<>(dueJobs.size());
        for (JobInfoEntity job : dueJobs) {
            OffsetDateTime scheduledAt = job.getNextTriggerTime();
            boolean isMisfire = scheduledAt != null && scheduledAt.isBefore(now.minusSeconds(properties.getPreReadSeconds()));

            boolean shouldFire = !isMisfire
                    || JobMisfireStrategy.FIRE_ONCE_NOW.name().equalsIgnoreCase(job.getMisfireStrategy());

            if (shouldFire) {
                long delayMs = scheduledAt != null ? Math.max(0L, Duration.between(now, scheduledAt).toMillis()) : 0L;
                planned.add(new PlannedTrigger(job, delayMs));
                job.setLastTriggerTime(now);
            }

            if (JobScheduleType.ONCE.name().equalsIgnoreCase(job.getScheduleType())) {
                job.setStatus(JobStatusConstants.STATUS_STOPPED);
                job.setNextTriggerTime(null);
            } else {
                OffsetDateTime base = isMisfire ? now : (scheduledAt != null ? scheduledAt : now);
                OffsetDateTime nextTime = timeCalculator.computeNext(job.getScheduleType(), job.getScheduleConf(), base);
                job.setNextTriggerTime(nextTime);
                if (nextTime == null) {
                    job.setStatus(JobStatusConstants.STATUS_STOPPED);
                }
            }
            job.setUpdatedAt(now);
            jobInfoMapper.updateById(job);
        }
        return planned;
    }

    private void scanTimedOutLogs() {
        try {
            OffsetDateTime now = OffsetDateTime.now();
            int acquired = lockMapper.tryAcquire(
                    TIMEOUT_LOCK_NAME,
                    now.plusSeconds(Math.max(15, properties.getTimeoutCheckSeconds() - 2L)),
                    instanceId,
                    now
            );
            if (acquired <= 0) {
                return;
            }
            List<JobLogEntity> timedOut = jobLogMapper.selectTimedOutLogs(now);
            if (timedOut == null || timedOut.isEmpty()) {
                return;
            }
            for (JobLogEntity item : timedOut) {
                item.setHandleStatus(JobHandleStatus.TIMEOUT.name());
                item.setHandleEndTime(now);
                item.setDurationMs(Math.max(0L, Duration.between(item.getTriggerTime(), now).toMillis()));
                item.setHandleMsg("调度中心巡检超时：执行器在设定超时时间窗口内未回报结果");
                jobLogMapper.updateById(item);
                JobInfoEntity job = jobInfoMapper.selectById(item.getJobId());
                alarmService.sendFailureAlarm(job, item, item.getHandleMsg());
            }
            log.warn("Marked {} timed-out job log(s) as TIMEOUT", timedOut.size());
        } catch (Exception ex) {
            log.warn("Timeout log monitor tick error: {}", ex.getMessage());
        }
    }

    private String resolveInstanceId() {
        try {
            return InetAddress.getLocalHost().getHostName() + "-" + UUID.randomUUID().toString().substring(0, 8);
        } catch (Exception ex) {
            return "scheduler-" + UUID.randomUUID().toString().substring(0, 8);
        }
    }

    private record PlannedTrigger(JobInfoEntity job, long delayMs) {
    }
}
