package com.cudx.cloud.job.scheduler;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.enums.JobTriggerType;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.job.constant.JobStatusConstants;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.enums.JobMisfireStrategy;
import com.cudx.cloud.job.enums.JobScheduleType;
import com.cudx.cloud.job.enums.JobTriggerStatus;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobLogMapper;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 定时任务高可用分布式调度内核。
 * <p>
 * 包含两大后台守护循环：
 * <ul>
 *     <li><b>主预读调度循环</b>：基于数据库权威时钟 {@code CURRENT_TIMESTAMP} 与行级锁
 *         {@code FOR UPDATE SKIP LOCKED} 抢占未来 N 秒到期任务，局部更新下一轮触发时间，
 *         并结合空闲期自适应休眠与变更事件即时唤醒机制降低空查库开销</li>
 *     <li><b>超时巡检循环</b>：基于 {@code FOR UPDATE OF l SKIP LOCKED} 并发认领超时日志，
 *         通过带终态 CAS 条件的局部更新标记 {@code TIMEOUT}，事务提交后异步发送站内信告警</li>
 * </ul>
 */
@Component
public class JobSchedulerEngine {

    private static final Logger log = LoggerFactory.getLogger(JobSchedulerEngine.class);
    private static final long MIN_SCAN_DELAY_MS = 1000L;
    private static final int STALE_DISPATCHING_SECONDS = 30;
    private static final String TIMEOUT_HANDLE_MSG = "调度中心巡检超时：执行器在设定超时时间窗口内未回报结果";
    private static final String STALE_DISPATCHING_MSG = "调度中心巡检发现未完成投递记录（认领日志已提交但未收到投递回执），已标记投递结果待确认并停止自动补投，请人工核查";

    private final CudxJobSchedulerProperties properties;
    private final JobInfoMapper jobInfoMapper;
    private final JobLogMapper jobLogMapper;
    private final ScheduleTimeCalculator timeCalculator;
    private final JobDispatcher dispatcher;
    private final JobAlarmService alarmService;
    private final TransactionTemplate transactionTemplate;

    private final String instanceId;
    private final ScheduledExecutorService loopExecutor;
    private final ScheduledExecutorService triggerWheel;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean scanInProgress = new AtomicBoolean(false);
    private final AtomicReference<ScheduledFuture<?>> nextScanFuture = new AtomicReference<>();
    private final ConcurrentMap<UUID, Set<ScheduledFuture<?>>> plannedFutures = new ConcurrentHashMap<>();

    /**
     * 构造高可用分布式调度引擎。
     *
     * @param properties          调度配置属性
     * @param jobInfoMapper       任务定义 Mapper
     * @param jobLogMapper        任务日志 Mapper
     * @param timeCalculator      触发时间计算器
     * @param dispatcher          任务分发器
     * @param alarmService        失败告警服务
     * @param transactionTemplate 编程式事务模板
     */
    public JobSchedulerEngine(
            CudxJobSchedulerProperties properties,
            JobInfoMapper jobInfoMapper,
            JobLogMapper jobLogMapper,
            ScheduleTimeCalculator timeCalculator,
            JobDispatcher dispatcher,
            JobAlarmService alarmService,
            TransactionTemplate transactionTemplate
    ) {
        this.properties = properties;
        this.jobInfoMapper = jobInfoMapper;
        this.jobLogMapper = jobLogMapper;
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
        running.set(true);
        scheduleNextScan(3000L);
        int checkSec = Math.max(10, properties.getTimeoutCheckSeconds());
        loopExecutor.scheduleWithFixedDelay(this::scanTimedOutLogs, checkSec, checkSec, TimeUnit.SECONDS);
        log.info("CUDX Job Scheduler started (instanceId={}, preReadSeconds={}s, maxIdleSleepSeconds={}s, timeoutCheckSeconds={}s)",
                instanceId, properties.getPreReadSeconds(), properties.getMaxIdleSleepSeconds(), checkSec);
    }

    /**
     * 优雅关闭调度器线程池：先停止抢占新任务，再排空已预读入时间轮的待触发任务。
     */
    @PreDestroy
    public void stop() {
        running.set(false);
        ScheduledFuture<?> pending = nextScanFuture.getAndSet(null);
        if (pending != null) {
            pending.cancel(false);
        }
        loopExecutor.shutdown();
        try {
            if (!loopExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                loopExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            loopExecutor.shutdownNow();
        }

        triggerWheel.shutdown();
        long drainSeconds = Math.max(1L, properties.getPreReadSeconds()) + 5L;
        try {
            if (!triggerWheel.awaitTermination(drainSeconds, TimeUnit.SECONDS)) {
                log.warn("Trigger wheel did not drain within {}s, forcing shutdown.", drainSeconds);
                triggerWheel.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            triggerWheel.shutdownNow();
        }
    }

    /**
     * 立即唤醒处于空闲休眠状态的调度扫描循环（在新增、修改或启动任务时调用）。
     */
    public void wakeUp() {
        if (!running.get() || loopExecutor.isShutdown()) {
            return;
        }
        ScheduledFuture<?> existing = nextScanFuture.getAndSet(null);
        if (existing != null) {
            existing.cancel(false);
        }
        scheduleNextScan(0L);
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
        if (triggerWheel.isShutdown()) {
            log.warn("Skip retry schedule for jobCode={} because scheduler is shutting down.", job.getJobCode());
            return;
        }
        triggerWheel.schedule(() -> {
            try {
                dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.RETRY, param, null, nextAttempt));
            } catch (Exception ex) {
                log.error("Retry dispatch failed for jobCode={}: {}", job.getJobCode(), ex.getMessage(), ex);
            }
        }, Math.max(1L, delaySeconds), TimeUnit.SECONDS);
    }

    /**
     * 计算下一次扫描的自适应休眠时长（毫秒）。
     *
     * @param hasClaimedJobs         本轮是否抢占到到期任务
     * @param secondsUntilNextDue    距离最早到期任务的剩余秒数（无运行中任务时为 {@code null}）
     * @param preReadSeconds         预读窗口（秒）
     * @param maxIdleSleepSeconds    最大空闲休眠时长（秒）
     * @return 下一次扫描延迟毫秒数
     */
    static long computeNextScanDelayMs(
            boolean hasClaimedJobs,
            Long secondsUntilNextDue,
            int preReadSeconds,
            int maxIdleSleepSeconds
    ) {
        if (hasClaimedJobs) {
            return MIN_SCAN_DELAY_MS;
        }
        long maxSleepMs = Math.max(1L, maxIdleSleepSeconds) * 1000L;
        if (secondsUntilNextDue == null) {
            return maxSleepMs;
        }
        long waitSeconds = secondsUntilNextDue - Math.max(1, preReadSeconds);
        if (waitSeconds <= 1L) {
            return MIN_SCAN_DELAY_MS;
        }
        return Math.min(waitSeconds * 1000L, maxSleepMs);
    }

    private void scheduleNextScan(long delayMs) {
        if (!running.get() || loopExecutor.isShutdown()) {
            return;
        }
        long safeDelay = Math.max(0L, delayMs);
        ScheduledFuture<?> future = loopExecutor.schedule(this::scanAndScheduleOnce, safeDelay, TimeUnit.MILLISECONDS);
        ScheduledFuture<?> previous = nextScanFuture.getAndSet(future);
        if (previous != null && previous != future && !previous.isDone()) {
            previous.cancel(false);
        }
    }

    private void scanAndScheduleOnce() {
        if (!running.get() || !scanInProgress.compareAndSet(false, true)) {
            return;
        }
        long nextDelayMs = MIN_SCAN_DELAY_MS;
        try {
            List<PlannedTrigger> planned = transactionTemplate.execute(status -> claimDueJobsInTx());
            boolean hasClaimed = planned != null && !planned.isEmpty();
            if (hasClaimed) {
                for (PlannedTrigger item : planned) {
                    if (triggerWheel.isShutdown()) {
                        break;
                    }
                    schedulePlannedTrigger(item);
                }
            }
            Long secondsUntilNext = hasClaimed ? null : jobInfoMapper.selectSecondsUntilNextTrigger();
            nextDelayMs = computeNextScanDelayMs(
                    hasClaimed,
                    secondsUntilNext,
                    properties.getPreReadSeconds(),
                    properties.getMaxIdleSleepSeconds()
            );
        } catch (Exception ex) {
            log.warn("Job scheduler scan tick error: {}", ex.getMessage());
            nextDelayMs = MIN_SCAN_DELAY_MS;
        } finally {
            scanInProgress.set(false);
            if (running.get()) {
                scheduleNextScan(nextDelayMs);
            }
        }
    }

    private List<PlannedTrigger> claimDueJobsInTx() {
        int preReadSec = Math.max(1, properties.getPreReadSeconds());
        List<JobInfoEntity> dueJobs = jobInfoMapper.lockDueJobs(preReadSec, Math.max(10, properties.getBatchSize()));
        if (dueJobs == null || dueJobs.isEmpty()) {
            return List.of();
        }
        OffsetDateTime dbNow = jobInfoMapper.selectDbNow();
        if (dbNow == null) {
            dbNow = OffsetDateTime.now();
        }
        List<PlannedTrigger> planned = new ArrayList<>(dueJobs.size());
        for (JobInfoEntity job : dueJobs) {
            OffsetDateTime scheduledAt = job.getNextTriggerTime();
            boolean isMisfire = scheduledAt != null && scheduledAt.isBefore(dbNow.minusSeconds(preReadSec));

            boolean shouldFire = !isMisfire
                    || JobMisfireStrategy.FIRE_ONCE_NOW.name().equalsIgnoreCase(job.getMisfireStrategy());

            LambdaUpdateWrapper<JobInfoEntity> uw = new LambdaUpdateWrapper<JobInfoEntity>()
                    .eq(JobInfoEntity::getId, job.getId())
                    .set(JobInfoEntity::getUpdatedAt, dbNow);

            boolean onceSchedule = JobScheduleType.ONCE.name().equalsIgnoreCase(job.getScheduleType());
            int claimedScheduleVersion = job.getScheduleVersion() != null ? job.getScheduleVersion() : 0;
            if (shouldFire) {
                long delayMs = scheduledAt != null ? Math.max(0L, Duration.between(dbNow, scheduledAt).toMillis()) : 0L;
                planned.add(new PlannedTrigger(job, delayMs, dbNow, onceSchedule, claimedScheduleVersion));
                job.setLastTriggerTime(dbNow);
                uw.set(JobInfoEntity::getLastTriggerTime, dbNow);
            }

            if (onceSchedule) {
                job.setStatus(JobStatusConstants.STATUS_STOPPED);
                job.setNextTriggerTime(null);
                uw.set(JobInfoEntity::getStatus, JobStatusConstants.STATUS_STOPPED)
                        .set(JobInfoEntity::getNextTriggerTime, null);
            } else {
                OffsetDateTime base = isMisfire ? dbNow : (scheduledAt != null ? scheduledAt : dbNow);
                OffsetDateTime nextTime = timeCalculator.computeNext(job.getScheduleType(), job.getScheduleConf(), base);
                job.setNextTriggerTime(nextTime);
                uw.set(JobInfoEntity::getNextTriggerTime, nextTime);
                if (nextTime == null) {
                    job.setStatus(JobStatusConstants.STATUS_STOPPED);
                    uw.set(JobInfoEntity::getStatus, JobStatusConstants.STATUS_STOPPED);
                }
            }
            // 定向局部更新调度时间与状态字段，支持显式置 NULL 且不覆盖管理端并发修改的配置字段
            jobInfoMapper.update(uw);
        }
        return planned;
    }

    private void scanTimedOutLogs() {
        if (!running.get()) {
            return;
        }
        reconcileStaleDispatchingLogs();
        try {
            List<JobLogEntity> confirmed = transactionTemplate.execute(status -> claimTimedOutLogsInTx());
            if (confirmed == null || confirmed.isEmpty()) {
                return;
            }
            for (JobLogEntity item : confirmed) {
                try {
                    JobInfoEntity job = jobInfoMapper.selectById(item.getJobId());
                    alarmService.sendFailureAlarm(job, item, item.getHandleMsg());
                } catch (Exception ex) {
                    log.warn("Send timeout alarm failed for logId={}: {}", item.getId(), ex.getMessage());
                }
            }
            log.warn("Marked {} timed-out job log(s) as TIMEOUT", confirmed.size());
        } catch (Exception ex) {
            log.warn("Timeout log monitor tick error: {}", ex.getMessage());
        }
    }

    /**
     * 巡检并收敛滞留超时的 {@code DISPATCHING} 未投递日志（首期仅标 {@code UNKNOWN} 并告警，不自动改投）。
     */
    void reconcileStaleDispatchingLogs() {
        try {
            List<JobLogEntity> stale = transactionTemplate.execute(status -> claimStaleDispatchingLogsInTx());
            if (stale == null || stale.isEmpty()) {
                return;
            }
            for (JobLogEntity item : stale) {
                try {
                    JobInfoEntity job = jobInfoMapper.selectById(item.getJobId());
                    alarmService.sendFailureAlarm(job, item, STALE_DISPATCHING_MSG);
                } catch (Exception ex) {
                    log.warn("Send stale dispatching alarm failed for logId={}: {}", item.getId(), ex.getMessage());
                }
            }
            log.warn("Marked {} stale DISPATCHING job log(s) as UNKNOWN", stale.size());
        } catch (Exception ex) {
            log.warn("Stale dispatching log monitor tick error: {}", ex.getMessage());
        }
    }

    private List<JobLogEntity> claimStaleDispatchingLogsInTx() {
        List<JobLogEntity> staleLogs = jobLogMapper.lockStaleDispatchingLogs(STALE_DISPATCHING_SECONDS);
        if (staleLogs == null || staleLogs.isEmpty()) {
            return List.of();
        }
        List<JobLogEntity> marked = new ArrayList<>(staleLogs.size());
        for (JobLogEntity item : staleLogs) {
            int updated = jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                    .eq(JobLogEntity::getId, item.getId())
                    .eq(JobLogEntity::getTriggerStatus, JobTriggerStatus.DISPATCHING.name())
                    .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.UNKNOWN.name())
                    .set(JobLogEntity::getTriggerMsg, STALE_DISPATCHING_MSG));
            if (updated > 0) {
                item.setTriggerStatus(JobTriggerStatus.UNKNOWN.name());
                item.setTriggerMsg(STALE_DISPATCHING_MSG);
                marked.add(item);
            }
        }
        return marked;
    }

    private List<JobLogEntity> claimTimedOutLogsInTx() {
        List<JobLogEntity> timedOut = jobLogMapper.lockTimedOutLogs();
        if (timedOut == null || timedOut.isEmpty()) {
            return List.of();
        }
        OffsetDateTime dbNow = jobInfoMapper.selectDbNow();
        if (dbNow == null) {
            dbNow = OffsetDateTime.now();
        }
        List<JobLogEntity> confirmed = new ArrayList<>(timedOut.size());
        for (JobLogEntity item : timedOut) {
            long durationMs = item.getTriggerTime() != null
                    ? Math.max(0L, Duration.between(item.getTriggerTime(), dbNow).toMillis()) : 0L;
            // 带前置非终态 CAS 条件的局部更新，严禁覆盖执行器并发回调已写入的终态及 trigger_status
            int updated = jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                    .eq(JobLogEntity::getId, item.getId())
                    .in(JobLogEntity::getHandleStatus, JobHandleStatus.WAITING.name(), JobHandleStatus.RUNNING.name())
                    .set(JobLogEntity::getHandleStatus, JobHandleStatus.TIMEOUT.name())
                    .set(JobLogEntity::getHandleEndTime, dbNow)
                    .set(JobLogEntity::getDurationMs, durationMs)
                    .set(JobLogEntity::getHandleMsg, TIMEOUT_HANDLE_MSG));
            if (updated > 0) {
                item.setHandleStatus(JobHandleStatus.TIMEOUT.name());
                item.setHandleEndTime(dbNow);
                item.setDurationMs(durationMs);
                item.setHandleMsg(TIMEOUT_HANDLE_MSG);
                confirmed.add(item);
            }
        }
        return confirmed;
    }

    private String resolveInstanceId() {
        try {
            return InetAddress.getLocalHost().getHostName() + "-" + UUID.randomUUID().toString().substring(0, 8);
        } catch (Exception ex) {
            return "scheduler-" + UUID.randomUUID().toString().substring(0, 8);
        }
    }

    /**
     * 取消本实例时间轮中指定任务尚未执行的预读计划（用于任务暂停或删除时即时撤回）。
     *
     * @param jobId 任务 ID
     */
    public void cancelPlanned(UUID jobId) {
        if (jobId == null) {
            return;
        }
        Set<ScheduledFuture<?>> futures = plannedFutures.remove(jobId);
        if (futures != null) {
            for (ScheduledFuture<?> future : futures) {
                if (future != null && !future.isDone()) {
                    future.cancel(false);
                }
            }
        }
    }

    private void schedulePlannedTrigger(PlannedTrigger item) {
        UUID jobId = item.job().getId();
        AtomicReference<ScheduledFuture<?>> futureRef = new AtomicReference<>();
        ScheduledFuture<?> future = triggerWheel.schedule(() -> {
            try {
                ClaimedDispatch claimed = transactionTemplate.execute(status -> claimDispatchInTx(item));
                if (claimed == null) {
                    log.info("Skip planned dispatch because job was paused, modified or removed: jobId={}, jobCode={}",
                            jobId, item.job().getJobCode());
                    return;
                }
                dispatcher.dispatch(new JobDispatcher.DispatchCommand(
                        claimed.job(), JobTriggerType.CRON, null, null, 0, claimed.log()));
            } catch (Exception ex) {
                log.error("Scheduled dispatch failed for jobCode={}: {}",
                        item.job().getJobCode(), ex.getMessage(), ex);
            } finally {
                removePlannedFuture(jobId, futureRef.get());
            }
        }, Math.max(0L, item.delayMs()), TimeUnit.MILLISECONDS);
        futureRef.set(future);
        plannedFutures.computeIfAbsent(jobId, k -> ConcurrentHashMap.newKeySet()).add(future);
        if (future.isDone()) {
            removePlannedFuture(jobId, future);
        }
    }

    private void removePlannedFuture(UUID jobId, ScheduledFuture<?> future) {
        if (jobId == null || future == null) {
            return;
        }
        plannedFutures.computeIfPresent(jobId, (k, set) -> {
            set.remove(future);
            return set.isEmpty() ? null : set;
        });
    }

    /**
     * 以 {@code job_info} 行级排他锁作为暂停与派发的唯一原子裁决点：
     * 校验 {@code schedule_version} 与运行状态通过后，在同一事务内落库 {@code DISPATCHING} 日志并返回。
     *
     * @param item 预读计划项
     * @return 裁决通过返回最新任务实体与已认领日志，否则返回 {@code null}
     */
    ClaimedDispatch claimDispatchInTx(PlannedTrigger item) {
        JobInfoEntity latest = jobInfoMapper.lockByIdForUpdate(item.job().getId());
        if (latest == null) {
            return null;
        }
        int latestVersion = latest.getScheduleVersion() != null ? latest.getScheduleVersion() : 0;
        if (latestVersion != item.claimedScheduleVersion()) {
            return null;
        }
        if (item.onceSchedule()) {
            if (latest.getUpdatedAt() != null && item.claimedUpdatedAt() != null
                    && latest.getUpdatedAt().isAfter(item.claimedUpdatedAt())) {
                return null;
            }
        } else if (latest.getStatus() == null || latest.getStatus() != JobStatusConstants.STATUS_RUNNING) {
            return null;
        }
        OffsetDateTime now = OffsetDateTime.now();
        JobLogEntity logEntity = new JobLogEntity();
        logEntity.setId(UuidV7Util.nextId());
        logEntity.setTenantId(latest.getTenantId());
        logEntity.setJobId(latest.getId());
        logEntity.setJobCode(latest.getJobCode());
        logEntity.setJobName(latest.getJobName());
        logEntity.setTriggerType(JobTriggerType.CRON.name());
        logEntity.setTraceId(UUID.randomUUID().toString().replace("-", ""));
        logEntity.setHandlerName(latest.getHandlerName());
        logEntity.setJobParam(latest.getJobParam());
        logEntity.setShardIndex(0);
        logEntity.setShardTotal(1);
        logEntity.setRetryAttempt(0);
        logEntity.setTriggerTime(now);
        logEntity.setTriggerStatus(JobTriggerStatus.DISPATCHING.name());
        logEntity.setHandleStatus(JobHandleStatus.WAITING.name());
        jobLogMapper.insert(logEntity);
        return new ClaimedDispatch(latest, logEntity);
    }

    record ClaimedDispatch(JobInfoEntity job, JobLogEntity log) {
    }

    record PlannedTrigger(
            JobInfoEntity job,
            long delayMs,
            OffsetDateTime claimedUpdatedAt,
            boolean onceSchedule,
            int claimedScheduleVersion
    ) {
    }
}
