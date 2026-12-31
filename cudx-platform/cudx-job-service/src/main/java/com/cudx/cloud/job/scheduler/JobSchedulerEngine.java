package com.cudx.cloud.job.scheduler;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.enums.JobTriggerType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.job.constant.JobStatusConstants;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.dto.JobPlan;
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
import java.time.DateTimeException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.job.enums.JobExecutorType;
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
    /** 所有派发池共用一个停机截止时间。 */
    private static final long DISPATCH_DRAIN_SECONDS = 20;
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
    /** 同步 HTTP、普通执行器和重试分别限流，计时线程不等待网络。 */
    private final ExecutorService normalPool;
    private final ExecutorService httpPool;
    private final ExecutorService retryPool;
    private final AtomicBoolean running = new AtomicBoolean(false);
    /** 扫描开始、结束和唤醒共用短临界区，数据库操作在锁外执行。 */
    private final Object scanLock = new Object();
    private boolean scanInProgress;
    private boolean wakeRequested;
    private final AtomicReference<ScheduledFuture<?>> nextScanFuture = new AtomicReference<>();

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
        normalPool = dispatchPool(properties.getDispatchConcurrency());
        httpPool = dispatchPool(properties.getHttpConcurrency());
        retryPool = dispatchPool(properties.getRetryConcurrency());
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
            log.info("定时任务调度引擎已按配置关闭，跳过启动");
            return;
        }
        int checkSec = Math.max(10, properties.getTimeoutCheckSeconds());
        synchronized (scanLock) {
            // 与停机、唤醒及扫描续约串行，避免重复注册或向已关闭的线程池提交。
            if (loopExecutor.isShutdown() || !running.compareAndSet(false, true)) {
                return;
            }
            scheduleNextScan(3000L);
            loopExecutor.scheduleWithFixedDelay(this::recoverPlans, 0, 1, TimeUnit.SECONDS);
            loopExecutor.scheduleWithFixedDelay(this::scanTimedOutLogs, checkSec, checkSec, TimeUnit.SECONDS);
        }
        log.info("定时任务调度引擎已启动: instanceId={}, preReadSeconds={}s, maxIdleSleepSeconds={}s, timeoutCheckSeconds={}s",
                instanceId, properties.getPreReadSeconds(), properties.getMaxIdleSleepSeconds(), checkSec);
    }

    /**
     * 优雅关闭调度器线程池：停止抢占新任务，保留未消费计划并限时排空派发线程。
     */
    @PreDestroy
    public void stop() {
        synchronized (scanLock) {
            running.set(false);
            ScheduledFuture<?> pending = nextScanFuture.getAndSet(null);
            if (pending != null) {
                pending.cancel(false);
            }
            loopExecutor.shutdown();
        }
        try {
            if (!loopExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                loopExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            log.warn("调度扫描停机等待被中断", ex);
            Thread.currentThread().interrupt();
            loopExecutor.shutdownNow();
        }

        // 未到期计划仍在数据库中，其他调度节点可以恢复，停机节点无需等待远期计划。
        triggerWheel.shutdownNow();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(DISPATCH_DRAIN_SECONDS);
        List<ExecutorService> pools = List.of(normalPool, httpPool, retryPool);
        pools.forEach(ExecutorService::shutdown);
        for (ExecutorService pool : pools) {
            try {
                if (!pool.awaitTermination(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                    log.warn("派发线程池排空超时，未启动数量={}", pool.shutdownNow().size());
                }
            } catch (InterruptedException ex) {
                log.warn("等待派发结束时被中断", ex);
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 立即唤醒处于空闲休眠状态的调度扫描循环（在新增、修改或启动任务时调用）。
     */
    public void wakeUp() {
        if (!running.get() || loopExecutor.isShutdown()) {
            return;
        }
        synchronized (scanLock) {
            if (scanInProgress) {
                wakeRequested = true;
            } else {
                scheduleNextScan(0L);
            }
        }
    }

    /**
     * 在失败日志事务中写入重试计划，调度节点通过数据库时钟接管。
     *
     * @param job 任务定义
     * @param delaySeconds 延迟秒数
     * @param previous 上次执行记录
     */
    public void scheduleRetry(JobInfoEntity job, long delaySeconds, JobLogEntity previous) {
        OffsetDateTime due = jobInfoMapper.selectDbNow().plusSeconds(Math.max(1L, delaySeconds));
        jobInfoMapper.insertPlan(new JobPlan(UuidV7Util.nextId(), job.getTenantId(), job.getId(),
                job.getScheduleVersion(), job.getExecutorType(), due, previous.getId()));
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

    /**
     * 向守护线程池安排下一次扫描任务，若已有未执行的旧定时计划则取消以防重复堆积。
     *
     * @param delayMs 延迟执行毫秒数
     */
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

    /**
     * 执行单轮到期任务预读扫描，将抢占到的任务投入时间轮并计算下一轮自适应休眠时长。
     */
    private void scanAndScheduleOnce() {
        synchronized (scanLock) {
            if (!running.get() || scanInProgress) {
                return;
            }
            scanInProgress = true;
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
            log.warn("定时任务调度扫描轮次执行异常: {}", ex.getMessage());
            nextDelayMs = MIN_SCAN_DELAY_MS;
        } finally {
            synchronized (scanLock) {
                scanInProgress = false;
                scheduleNextScan(wakeRequested ? 0L : nextDelayMs);
                wakeRequested = false;
            }
        }
    }

    /**
     * 在数据库事务内基于 {@code FOR UPDATE SKIP LOCKED} 抢占预读窗口内到期任务，推进下一次触发时间并生成时间轮计划。
     *
     * @return 本轮认领成功的待触发计划列表
     */
    private List<PlannedTrigger> claimDueJobsInTx() {
        int preReadSec = Math.max(1, properties.getPreReadSeconds());
        // 使用行级排他锁跳过已被其他调度节点锁定的任务，实现多副本无中心并发抢占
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
            OffsetDateTime base = isMisfire || scheduledAt == null ? dbNow : scheduledAt;
            OffsetDateTime nextTime = null;
            try {
                if (!onceSchedule) {
                    nextTime = timeCalculator.computeNext(job.getScheduleType(), job.getScheduleConf(), base);
                }
            } catch (BusinessException | IllegalArgumentException | DateTimeException | ArithmeticException ex) {
                // 仅隔离无效配置，数据库故障仍交由事务统一回滚。
                shouldFire = false;
                log.error("任务调度配置无效，已暂停该任务: jobId={}", job.getId(), ex);
            }
            if (shouldFire) {
                long delayMs = scheduledAt != null ? Math.max(0L, Duration.between(dbNow, scheduledAt).toMillis()) : 0L;
                JobPlan plan = new JobPlan(UuidV7Util.nextId(), job.getTenantId(), job.getId(),
                        claimedScheduleVersion, job.getExecutorType(), scheduledAt == null ? dbNow : scheduledAt, null);
                jobInfoMapper.insertPlan(plan);
                planned.add(new PlannedTrigger(plan, delayMs));
            }
            job.setNextTriggerTime(nextTime);
            uw.set(JobInfoEntity::getNextTriggerTime, nextTime);
            if (nextTime == null) {
                job.setStatus(JobStatusConstants.STATUS_STOPPED);
                uw.set(JobInfoEntity::getStatus, JobStatusConstants.STATUS_STOPPED);
            }
            // 定向局部更新调度时间与状态字段，支持显式置 NULL 且不覆盖管理端并发修改的配置字段
            jobInfoMapper.update(uw);
        }
        return planned;
    }

    /**
     * 周期巡检超时未回报的执行日志，先收敛滞留的待确认记录，再批量标记超时并触发告警。
     */
    private void scanTimedOutLogs() {
        if (!running.get()) {
            return;
        }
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
                    log.warn("发送任务超时告警失败: logId={}, reason={}", item.getId(), ex.getMessage());
                }
            }
            log.warn("本轮巡检已标记 {} 条超时任务执行日志为 TIMEOUT", confirmed.size());
        } catch (Exception ex) {
            log.warn("定时任务超时日志巡检异常: {}", ex.getMessage());
        } finally {
            // 先确认执行超时，再处理滞留投递，避免同轮为同一记录发送两种告警。
            reconcileStaleDispatchingLogs();
        }
    }

    /**
     * 巡检并收敛滞留超时的待确认投递日志（首期仅标 {@code UNKNOWN} 并告警，不自动改投）。
     */
    void reconcileStaleDispatchingLogs() {
        try {
            List<JobLogEntity> stale = transactionTemplate.execute(status -> claimStaleDispatchingLogsInTx());
            if (stale == null || stale.isEmpty()) {
                return;
            }
            for (JobLogEntity item : stale) {
                // 滞留投递仍需标记为待确认，已终止或已超时的任务无需再告警。
                if (!JobHandleStatus.WAITING.name().equals(item.getHandleStatus())) {
                    continue;
                }
                try {
                    JobInfoEntity job = jobInfoMapper.selectById(item.getJobId());
                    alarmService.sendFailureAlarm(job, item, STALE_DISPATCHING_MSG);
                } catch (Exception ex) {
                    log.warn("发送滞留未投递任务告警失败: logId={}, reason={}", item.getId(), ex.getMessage());
                }
            }
            log.warn("本轮巡检已标记 {} 条滞留任务日志为 UNKNOWN", stale.size());
        } catch (Exception ex) {
            log.warn("滞留投递日志巡检异常: {}", ex.getMessage());
        }
    }

    /**
     * 在事务内锁行认领滞留超时的 PENDING 或 DISPATCHING 日志，通过 CAS 条件将其收敛为 UNKNOWN。
     *
     * @return 成功标记为 UNKNOWN 的日志列表
     */
    private List<JobLogEntity> claimStaleDispatchingLogsInTx() {
        List<JobLogEntity> staleLogs = jobLogMapper.lockStaleDispatchingLogs(STALE_DISPATCHING_SECONDS);
        if (staleLogs == null || staleLogs.isEmpty()) {
            return List.of();
        }
        List<JobLogEntity> marked = new ArrayList<>(staleLogs.size());
        for (JobLogEntity item : staleLogs) {
            int updated = jobLogMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                    .eq(JobLogEntity::getId, item.getId())
                    .in(JobLogEntity::getTriggerStatus, JobTriggerStatus.PENDING.name(), JobTriggerStatus.DISPATCHING.name())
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

    /**
     * 在事务内锁行认领执行超时的日志，并以非终态 CAS 条件局部更新为 TIMEOUT。
     *
     * @return 成功标记为 TIMEOUT 的日志列表
     */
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
            // 已开始执行的任务从实际开始时间计时，未回报开始时间时再使用触发时间。
            OffsetDateTime start = item.getHandleStartTime() != null ? item.getHandleStartTime() : item.getTriggerTime();
            long durationMs = start != null ? Math.max(0L, Duration.between(start, dbNow).toMillis()) : 0L;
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

    /**
     * 生成当前调度节点唯一实例标识（主机名加 8 位随机后缀）。
     *
     * @return 调度实例标识
     */
    private String resolveInstanceId() {
        try {
            return InetAddress.getLocalHost().getHostName() + "-" + UUID.randomUUID().toString().substring(0, 8);
        } catch (Exception ex) {
            return "scheduler-" + UUID.randomUUID().toString().substring(0, 8);
        }
    }

    /**
     * 将预读认领的触发计划投递至时间轮，到达触发点后先通过数据库行锁二次裁决再下发执行器。
     *
     * @param item 预读触发计划项
     */
    private void schedulePlannedTrigger(PlannedTrigger item) {
        triggerWheel.schedule(() -> submitPlan(item.plan()), item.delayMs(), TimeUnit.MILLISECONDS);
    }

    /** 已提交但尚未消费的计划由任一存活节点接管。 */
    void recoverPlans() {
        if (!running.get()) {
            return;
        }
        try {
            jobInfoMapper.duePlans(Math.max(1, properties.getBatchSize())).forEach(this::submitPlan);
        } catch (Exception ex) {
            log.error("恢复到期调度计划失败", ex);
        }
    }

    /** 本机已排队的计划编号，跨节点以数据库消费结果为准。 */
    private final java.util.Set<UUID> queued = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 派发线程取得执行机会后再消费计划，未开始的任务可由其他节点恢复。
     *
     * @param plan 待消费计划
     */
    void submitPlan(JobPlan plan) {
        if (!queued.add(plan.id())) {
            return;
        }
        try {
            enqueue(plan.executorType(), plan.sourceLogId() != null, () -> {
                try {
                    ClaimedDispatch claimed = transactionTemplate.execute(status -> claimDispatchInTx(plan));
                    if (claimed != null) {
                        JobLogEntity entry = claimed.log();
                        dispatcher.dispatch(new JobDispatcher.DispatchCommand(claimed.job(),
                                JobTriggerType.valueOf(entry.getTriggerType()), entry.getJobParam(),
                                null, entry.getRetryAttempt(), entry));
                    }
                } catch (Exception ex) {
                    log.error("调度计划处理失败，计划编号={}", plan.id(), ex);
                } finally {
                    queued.remove(plan.id());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ex) {
            queued.remove(plan.id());
            log.warn("派发线程池暂不可用，计划留待恢复，计划编号={}", plan.id(), ex);
        }
    }

    /**
     * 以 {@code job_info} 行级排他锁作为暂停与派发的唯一原子裁决点：
     * 校验 {@code schedule_version} 与运行状态通过后，在同一事务内落库 {@code DISPATCHING} 日志并返回。
     *
     * @param item 预读计划项
     * @return 裁决通过返回最新任务实体与已认领日志，否则返回 {@code null}
     */
    ClaimedDispatch claimDispatchInTx(JobPlan item) {
        if (jobInfoMapper.consumePlan(item) != 1) {
            return null;
        }
        JobInfoEntity latest = jobInfoMapper.lockByIdForUpdate(item.jobId());
        if (latest == null || !java.util.Objects.equals(item.tenantId(), latest.getTenantId())
                || !java.util.Objects.equals(latest.getScheduleVersion(), item.scheduleVersion())) {
            return null;
        }
        if (item.sourceLogId() != null) {
            JobLogEntity previous = jobLogMapper.selectById(item.sourceLogId());
            if (previous == null || !item.jobId().equals(previous.getJobId())
                    || !java.util.Objects.equals(item.tenantId(), previous.getTenantId())
                    || !java.util.Objects.equals(previous.getScheduleVersion(), item.scheduleVersion())
                    || !(JobHandleStatus.FAILED.name().equals(previous.getHandleStatus())
                    || JobHandleStatus.TIMEOUT.name().equals(previous.getHandleStatus()))) {
                log.warn("重试来源日志已失效，计划编号={}", item.id());
                return null;
            }
            return insertClaim(latest, previous, previous.getRetryAttempt() + 1);
        }
        // 一次性任务在预读时自动停用，人工启停由版本号区分。
        if (!JobScheduleType.ONCE.name().equalsIgnoreCase(latest.getScheduleType())
                && !Integer.valueOf(JobStatusConstants.STATUS_RUNNING).equals(latest.getStatus())) {
            return null;
        }
        return insertClaim(latest, null, 0);
    }

    /**
     * 在派发前持久化调度意图，重试继承失败分片的执行参数。
     *
     * @param latest 锁定的最新任务
     * @param previous 失败日志，首次派发为空
     * @param attempt 重试序号
     * @return 待派发任务与日志
     */
    private ClaimedDispatch insertClaim(JobInfoEntity latest, JobLogEntity previous, int attempt) {
        OffsetDateTime now = OffsetDateTime.now();
        JobLogEntity logEntity = new JobLogEntity();
        logEntity.setId(UuidV7Util.nextId());
        logEntity.setTenantId(latest.getTenantId());
        logEntity.setJobId(latest.getId());
        logEntity.setJobCode(latest.getJobCode());
        logEntity.setJobName(latest.getJobName());
        logEntity.setTriggerType(previous == null ? JobTriggerType.CRON.name() : JobTriggerType.RETRY.name());
        logEntity.setTraceId(UUID.randomUUID().toString().replace("-", ""));
        logEntity.setHandlerName(latest.getHandlerName());
        logEntity.setJobParam(previous == null ? latest.getJobParam() : previous.getJobParam());
        logEntity.setShardIndex(previous == null ? 0 : previous.getShardIndex());
        logEntity.setShardTotal(previous == null ? 1 : previous.getShardTotal());
        logEntity.setRetryAttempt(attempt);
        logEntity.setScheduleVersion(latest.getScheduleVersion());
        logEntity.setTimeoutSeconds(latest.getTimeoutSeconds());
        logEntity.setTriggerTime(now);
        logEntity.setTriggerStatus(JobTriggerStatus.DISPATCHING.name());
        logEntity.setHandleStatus(JobHandleStatus.WAITING.name());
        jobLogMapper.insert(logEntity);
        // 预读计划可能在到期前作废，只有首次调度认领成功才推进上次触发时间。
        if (previous == null) {
            jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                    .eq(JobInfoEntity::getId, latest.getId())
                    .eq(JobInfoEntity::getTenantId, latest.getTenantId())
                    .set(JobInfoEntity::getLastTriggerTime, now));
            latest.setLastTriggerTime(now);
        }
        return new ClaimedDispatch(latest, logEntity);
    }

    record ClaimedDispatch(JobInfoEntity job, JobLogEntity log) {
    }

    record PlannedTrigger(JobPlan plan, long delayMs) {
    }

    /**
     * 创建独立限流的派发线程池。
     *
     * @param concurrency 最大并发数
     * @return 派发线程池
     */
    private ExecutorService dispatchPool(int concurrency) {
        int workers = Math.max(1, concurrency);
        // 队列满时保留数据库计划，下一轮扫描恢复，禁止在时间轮线程内执行网络调用。
        return new java.util.concurrent.ThreadPoolExecutor(workers, workers, 0L, TimeUnit.MILLISECONDS,
                new java.util.concurrent.ArrayBlockingQueue<>(Math.max(workers, properties.getBatchSize())),
                Thread.ofVirtual().name("cudx-job-dispatch-", 0).factory());
    }

    /**
     * 根据调用方式隔离同步慢请求和重试。
     *
     * @param executorType 执行模式
     * @param retry 是否重试
     * @param action 认领与派发操作
     */
    void enqueue(String executorType, boolean retry, Runnable action) {
        ExecutorService pool = retry ? retryPool
                : JobExecutorType.HTTP.name().equalsIgnoreCase(executorType) ? httpPool : normalPool;
        pool.execute(UserContextHolder.wrap(action));
    }
}
