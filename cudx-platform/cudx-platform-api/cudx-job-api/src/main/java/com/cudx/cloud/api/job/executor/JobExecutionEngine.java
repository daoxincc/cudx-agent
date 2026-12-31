package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.api.job.dto.JobExecuteRequest;
import com.cudx.cloud.api.job.enums.JobBlockStrategy;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobLogText;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.common.security.UserContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.util.StringUtils;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;

/**
 * 定时任务执行器运行引擎。
 * <p>
 * 基于 Java 21 虚拟线程异步执行 {@code @CudxJob} 任务，内置：
 * <ul>
 *     <li>三种阻塞策略：{@code DISCARD_LATER}（丢弃后续）、{@code SERIAL}（单机串行）、{@code COVER_EARLY}（覆盖前序）</li>
 *     <li>基于 {@code logId} 的同实例幂等防重、执行超时自动中断与手动 {@code kill} 中断</li>
 *     <li>任务启动前取消/提交失败的原子占位清理与单次终态回调保障</li>
 * </ul>
 */
public class JobExecutionEngine {

    private static final Logger log = LoggerFactory.getLogger(JobExecutionEngine.class);
    private static final String TRACE_ID_KEY = "traceId";
    /** 每个任务独立限制串行待执行数，另允许一个队首运行。 */
    static final int MAX_SERIAL_WAITERS = 256;
    /** 未指定执行超时时的排队上限秒数。 */
    private static final int DEFAULT_QUEUE_SECONDS = 60;
    private static final int MAX_MSG_CHARS = 32_000;
    /** 单实例保存的最近完成日志编号上限。 */
    static final int MAX_RECENT_LOG_IDS = 4096;

    /** 停机排空时长，单位秒。 */
    private static final long DRAIN_SECONDS = 20;
    /** 关闭入口后仅处理已受理任务。 */
    private final AtomicBoolean draining = new AtomicBoolean();
    private final JobHandlerRegistry registry;
    private final JobCallbackSink callbackSink;
    private final ExecutorService virtualExecutor;
    private final ScheduledThreadPoolExecutor timeoutScheduler = createTimeoutScheduler();

    /**
     * 创建执行超时计时器。任务提前结束时立即移除已取消的计时记录。
     *
     * @return 单线程超时计时器
     */
    static ScheduledThreadPoolExecutor createTimeoutScheduler() {
        var timer = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().daemon().name("cudx-job-timeout-watcher").factory());
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    /** 正在运行或排队中的任务句柄（logId -> RunningTask） */
    private final Map<UUID, RunningTask> runningByLogId = new ConcurrentHashMap<>();
    /** 同一任务全部运行及排队记录，仅在按任务编号原子更新时访问组内集合。 */
    private final Map<UUID, ActiveGroup> activeByJobId = new ConcurrentHashMap<>();
    /** 受理中和运行中的日志编号，避免长任务被滑动窗口提前淘汰。 */
    private final Set<UUID> pendingLogIds = new HashSet<>();
    /** 仅保留最近结束的日志编号，与活动编号共用同一把锁。 */
    private final LinkedHashSet<UUID> recentCompletedLogIds = new LinkedHashSet<>();

    /**
     * 构造执行器运行引擎（默认使用虚拟线程执行器）。
     *
     * @param registry     处理器注册表
     * @param callbackSink 回调接收器
     */
    public JobExecutionEngine(JobHandlerRegistry registry, JobCallbackSink callbackSink) {
        this(registry, callbackSink, Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * 构造执行器运行引擎（允许注入自定义执行器用于测试或受控调度）。
     *
     * @param registry        处理器注册表
     * @param callbackSink    回调接收器
     * @param virtualExecutor 任务异步执行器
     */
    public JobExecutionEngine(
            JobHandlerRegistry registry,
            JobCallbackSink callbackSink,
            ExecutorService virtualExecutor
    ) {
        this.registry = registry;
        this.callbackSink = callbackSink;
        this.virtualExecutor = virtualExecutor;
    }

    /**
     * 受理一次任务调度请求并异步执行。
     *
     * @param request 调度请求
     * @return 受理结果说明
     */
    public String submit(JobExecuteRequest request) {
        if (request == null || request.jobId() == null || request.logId() == null || !StringUtils.hasText(request.handlerName())) {
            throw new IllegalArgumentException("无效的任务执行请求：jobId、logId 与 handlerName 不能为空");
        }
        JobHandlerRegistry.RegisteredJobHandler handler = registry.get(request.handlerName());
        if (handler == null) {
            throw new IllegalArgumentException("当前服务未注册 @CudxJob 处理器：" + request.handlerName());
        }

        // 基于 logId 的同实例幂等防重：避免执行器已受理但 HTTP 回执丢失后同实例重投造成重复执行
        if (!markLogIdAccepted(request.logId())) {
            return "重复调度请求(logId=" + request.logId() + ")已幂等忽略";
        }

        if (draining.get()) {
            completeLogId(request.logId());
            OffsetDateTime now = OffsetDateTime.now();
            String message = "执行器正在停机，任务未执行";
            reportQuietly(new JobCallbackRequest(request.logId(), JobHandleStatus.FAILED, message, null, now, 0L));
            return message;
        }
        JobBlockStrategy blockStrategy = request.blockStrategy() != null
                ? request.blockStrategy()
                : JobBlockStrategy.DISCARD_LATER;

        JobContext context = new JobContext(
                request.jobId(),
                request.logId(),
                request.jobCode(),
                request.handlerName(),
                request.param(),
                request.shardIndex(),
                request.shardTotal(),
                request.traceId()
        );
        RunningTask newTask = new RunningTask(request.jobId(), request.logId(), context);

        AtomicReference<RunningTask> discardedByRef = new AtomicReference<>();
        List<RunningTask> coveredTasks = new ArrayList<>();
        activeByJobId.compute(request.jobId(), (k, existing) -> {
            ActiveGroup group = existing == null ? new ActiveGroup() : existing;
            if (blockStrategy == JobBlockStrategy.DISCARD_LATER) {
                for (RunningTask active : group.tasks) {
                    if (!active.isDone()) {
                        discardedByRef.set(active);
                        return group;
                    }
                }
            } else if (blockStrategy == JobBlockStrategy.COVER_EARLY) {
                // 仅在锁内采集快照，取消会清理同一个任务组，必须移到锁外执行。
                group.tasks.stream().filter(active -> !active.isDone()).forEach(coveredTasks::add);
            }
            if (blockStrategy == JobBlockStrategy.SERIAL && group.tasks.size() > MAX_SERIAL_WAITERS) {
                discardedByRef.set(group.tasks.getFirst());
                return group;
            }
            // 在同一任务的原子受理区间内排队，不依赖虚拟线程实际启动顺序。
            if (group.tasks.isEmpty() || blockStrategy != JobBlockStrategy.SERIAL) {
                newTask.turn.countDown();
            }
            group.tasks.add(newTask);
            runningByLogId.put(request.logId(), newTask);
            return group;
        });

        RunningTask blockingTask = discardedByRef.get();
        if (blockingTask != null) {
            completeLogId(request.logId());
            String msg = blockStrategy == JobBlockStrategy.SERIAL
                    ? "串行等待队列已满，本次调度未执行"
                    : "命中阻塞策略 DISCARD_LATER：前序任务(logId=" + blockingTask.logId + ")仍在运行，本次调度已丢弃";
            reportQuietly(new JobCallbackRequest(
                    request.logId(), JobHandleStatus.FAILED, msg, null, OffsetDateTime.now(), 0L));
            return msg;
        }

        for (RunningTask coveredOld : coveredTasks) {
            cancelTask(coveredOld, "被新调度(logId=" + request.logId() + ")按 COVER_EARLY 策略覆盖终止");
        }

        try {
            Future<?> future = virtualExecutor.submit(UserContextHolder.wrap(
                    () -> executeTask(request, handler, newTask, blockStrategy)));
            newTask.bindFuture(future);
            return "任务已受理并提交至虚拟线程异步执行";
        } catch (RuntimeException ex) {
            // 线程池拒绝或提交失败：按启动前失败原子清理两处占位并保障最多上报一次终态
            boolean won = newTask.tryCancelBeforeStart("任务提交执行器失败：" + ex.getMessage());
            cleanupTaskHolders(newTask);
            if (won) {
                OffsetDateTime now = OffsetDateTime.now();
                reportTerminalOnce(newTask, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.FAILED,
                        "任务提交执行器失败：" + ex.getMessage(), null, now, 0L));
            }
            throw ex;
        }
    }

    /**
     * 中止指定执行日志对应的正在运行或排队中的任务。
     *
     * @param logId 执行日志主键
     * @return 若命中并触发中断返回 {@code true}
     */
    public boolean kill(UUID logId) {
        return kill(null, logId);
    }

    /**
     * 按同一份执行记录核对任务归属并终止，避免查验与取消之间切换目标。
     *
     * @param jobId 预期任务编号，仅本地按日志终止时可为空
     * @param logId 本次执行日志编号
     * @return 是否成功发起取消
     */
    boolean kill(UUID jobId, UUID logId) {
        if (logId == null) {
            return false;
        }
        RunningTask task = runningByLogId.get(logId);
        if (task == null || task.isDone() || (jobId != null && !jobId.equals(task.jobId))) {
            return false;
        }
        return cancelTask(task, "已被管理员/调度中心手动终止");
    }

    /**
     * 检查当前是否有活跃占位（仅用于同包单元测试断言）。
     */
    boolean hasActiveJob(UUID jobId) {
        return activeByJobId.containsKey(jobId);
    }

    /**
     * 检查指定日志是否仍在运行占位表中（仅用于同包单元测试断言）。
     */
    boolean hasRunningLog(UUID logId) {
        return runningByLogId.containsKey(logId);
    }

    /**
     * 以有界滑动窗口记录已受理的 {@code logId}，防止重复投递触发并发重入。
     *
     * @param logId 调度日志 ID
     * @return 首次受理返回 {@code true}，重复受理返回 {@code false}
     */
    private boolean markLogIdAccepted(UUID logId) {
        synchronized (pendingLogIds) {
            return !recentCompletedLogIds.contains(logId) && pendingLogIds.add(logId);
        }
    }

    /**
     * 原子地将活动编号移入有界完成窗口，避免重复投递在切换期间穿透。
     *
     * @param logId 已结束或已丢弃的日志编号
     */
    private void completeLogId(UUID logId) {
        synchronized (pendingLogIds) {
            if (pendingLogIds.remove(logId)) {
                recentCompletedLogIds.add(logId);
                if (recentCompletedLogIds.size() > MAX_RECENT_LOG_IDS) {
                    recentCompletedLogIds.removeFirst();
                }
            }
        }
    }

    /**
     * 取消指定运行任务（未启动前直接清理占位并上报终态，运行中则置取消标志并中断执行线程）。
     *
     * @param task   目标任务实例
     * @param reason 取消原因
     * @return 是否成功发起取消
     */
    private boolean cancelTask(RunningTask task, String reason) {
        if (task.tryCancelBeforeStart(reason)) {
            // 任务体尚未开始，executeTask 的 finally 不会运行，必须在此立即清理两处占位并仅上报一次终态
            cleanupTaskHolders(task);
            OffsetDateTime now = OffsetDateTime.now();
            reportTerminalOnce(task, new JobCallbackRequest(
                    task.logId, JobHandleStatus.KILLED, buildFinalMessage(task, reason), null, now, 0L));
            return true;
        }
        return task.cancelRunning(reason);
    }

    /**
     * 从运行中日志表与活跃任务表中精确移除当前任务占位。
     *
     * @param task 目标任务实例
     */
    private void cleanupTaskHolders(RunningTask task) {
        if (!runningByLogId.remove(task.logId, task)) {
            return;
        }
        activeByJobId.computeIfPresent(task.jobId, (id, group) -> {
            group.tasks.remove(task);
            if (group.tasks.isEmpty()) {
                return null;
            }
            group.tasks.getFirst().turn.countDown();
            return group;
        });
        completeLogId(task.logId);
    }

    /**
     * 确保同一任务实例仅向调度中心上报一次终态回调。
     *
     * @param task     目标任务实例
     * @param callback 终态回调请求
     */
    private void reportTerminalOnce(RunningTask task, JobCallbackRequest callback) {
        if (task.claimTerminalReport()) {
            reportQuietly(callback);
        }
    }

    /**
     * 在虚拟线程中执行定时任务处理器，负责串行队列控制、超时监控、状态回调与资源清理。
     *
     * @param request       任务执行请求
     * @param handler       已注册处理器
     * @param task          运行态任务句柄
     * @param blockStrategy 阻塞处理策略
     */
    private void executeTask(
            JobExecuteRequest request,
            JobHandlerRegistry.RegisteredJobHandler handler,
            RunningTask task,
            JobBlockStrategy blockStrategy
    ) {
        // 若任务在启动前已被取消或提交失败标记，直接退出避免重复执行与重复回调
        if (!task.tryStart()) {
            cleanupTaskHolders(task);
            return;
        }

        OffsetDateTime startTime = null;
        ScheduledFuture<?> timeoutWatcher = null;
        if (StringUtils.hasText(request.traceId())) {
            MDC.put(TRACE_ID_KEY, request.traceId());
        }
        try {
            if (blockStrategy == JobBlockStrategy.SERIAL) {
                long budget = TimeUnit.SECONDS.toNanos(request.timeoutSeconds() > 0
                        ? request.timeoutSeconds() : DEFAULT_QUEUE_SECONDS);
                long remaining = budget - (System.nanoTime() - task.acceptedAt);
                if (remaining <= 0 || !task.turn.await(remaining, TimeUnit.NANOSECONDS)) {
                    task.markFinished();
                    OffsetDateTime end = OffsetDateTime.now();
                    reportTerminalOnce(task, new JobCallbackRequest(request.logId(),
                            task.cancelled ? JobHandleStatus.KILLED : JobHandleStatus.TIMEOUT,
                            task.cancelled ? task.cancelReason : "串行排队超时，未进入处理器", null, end, 0L));
                    return;
                }
            }
            if (task.cancelled) {
                throw new InterruptedException(task.cancelReason);
            }
            // 仅在获得执行资格后开始计时，排队期间中断没有执行开始时间。
            startTime = OffsetDateTime.now();
            // 调度中心从开始时间计算超时，同步上报耗时也应计入执行窗口。
            if (request.timeoutSeconds() > 0) {
                timeoutWatcher = timeoutScheduler.schedule(
                        () -> task.timeout("执行超过设定超时时间 " + request.timeoutSeconds() + " 秒，已强制中断"),
                        request.timeoutSeconds(),
                        TimeUnit.SECONDS
                );
            }

            // 运行通知可能阻塞，返回后再次核对取消和超时标记。
            reportQuietly(new JobCallbackRequest(
                    request.logId(), JobHandleStatus.RUNNING, "执行器已开始运行处理器 " + request.handlerName(), startTime, null, null));

            if (task.cancelled || task.timedOut) {
                throw new InterruptedException(task.cancelReason);
            }
            JobResult result = handler.invoke(task.context);
            // 先与超时、终止竞争确定处理器结果，再执行可能阻塞的回调。
            task.markFinished();
            OffsetDateTime endTime = OffsetDateTime.now();
            long durationMs = Math.max(0L, Duration.between(startTime, endTime).toMillis());

            if (task.timedOut) {
                reportTerminalOnce(task, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.TIMEOUT, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else if (task.cancelled) {
                reportTerminalOnce(task, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.KILLED, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else if (result != null && result.ok()) {
                reportTerminalOnce(task, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.SUCCESS, buildFinalMessage(task, result.message()), startTime, endTime, durationMs));
            } else {
                String failMsg = result != null ? result.message() : "处理器返回失败结果";
                reportTerminalOnce(task, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.FAILED, buildFinalMessage(task, failMsg), startTime, endTime, durationMs));
            }
        } catch (Exception | AssertionError | LinkageError ex) {
            // 断言和类链接错误也会被异步执行句柄捕获，需在此上报，避免被误判为超时。
            task.markFinished();
            OffsetDateTime endTime = OffsetDateTime.now();
            long durationMs = startTime == null ? 0L : Math.max(0L, Duration.between(startTime, endTime).toMillis());
            if (task.timedOut) {
                reportTerminalOnce(task, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.TIMEOUT, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else if (task.cancelled) {
                reportTerminalOnce(task, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.KILLED, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else {
                log.error("定时任务处理器 '{}' 执行失败（logId={}）：{}",
                        request.handlerName(), request.logId(), ex.getMessage(), ex);
                String errText = formatStackTrace(ex);
                reportTerminalOnce(task, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.FAILED, buildFinalMessage(task, errText), startTime, endTime, durationMs));
            }
        } finally {
            if (timeoutWatcher != null) {
                timeoutWatcher.cancel(false);
            }
            task.markFinished();
            cleanupTaskHolders(task);
            MDC.remove(TRACE_ID_KEY);
        }
    }

    /**
     * 合并执行摘要与任务上下文采集的业务日志，按最大长度截断后用于终态回调。
     *
     * @param task    目标任务实例
     * @param summary 执行结果摘要或异常说明
     * @return 合并并长度受控的最终回调消息
     */
    private String buildFinalMessage(RunningTask task, String summary) {
        String logs = task.context.getLogContent();
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(summary)) {
            sb.append(summary.trim());
        }
        if (StringUtils.hasText(logs)) {
            if (!sb.isEmpty()) {
                sb.append("\n--- 执行日志 ---\n");
            }
            sb.append(logs);
        }
        String combined = sb.toString();
        if (combined.length() > MAX_MSG_CHARS) {
            return JobLogText.prefix(combined, MAX_MSG_CHARS) + "\n... [内容已截断]";
        }
        return combined;
    }

    /**
     * 将异常堆栈格式化为受控长度字符串（最多保留 8000 字符）。
     *
     * @param ex 异常对象
     * @return 格式化后的堆栈文本
     */
    private String formatStackTrace(Throwable ex) {
        StringWriter sw = new StringWriter();
        ex.printStackTrace(new PrintWriter(sw));
        String full = sw.toString();
        return full.length() > 8000 ? JobLogText.prefix(full, 8000) + "\n... [堆栈已截断]" : full;
    }

    /**
     * 静默上报任务状态回调，异常时仅记录错误日志不中断任务收尾流程。
     *
     * @param callback 回调请求体
     */
    private void reportQuietly(JobCallbackRequest callback) {
        try {
            callbackSink.report(callback);
        } catch (Exception ex) {
            log.error("上报定时任务回调失败（logId={}，status={}）：{}",
                    callback.logId(), callback.handleStatus(), ex.getMessage());
        }
    }

    /** 活动任务组，插入顺序即受理顺序。 */
    private static final class ActiveGroup {
        /** 已受理且尚未清理的执行记录。 */
        private final LinkedHashSet<RunningTask> tasks = new LinkedHashSet<>();
    }

    /**
     * 优雅关闭内部线程池。
     */
    public void shutdown() {
        if (!draining.compareAndSet(false, true)) {
            return;
        }
        // 排空期间仍需监控执行超时，不能先关闭监控线程。
        virtualExecutor.shutdown();
        try {
            if (!virtualExecutor.awaitTermination(DRAIN_SECONDS, TimeUnit.SECONDS)) {
                log.warn("执行器停机等待超时，剩余任务数={}", runningByLogId.size());
                interruptRemaining();
            }
        } catch (InterruptedException ex) {
            log.warn("执行器停机等待被中断", ex);
            interruptRemaining();
            Thread.currentThread().interrupt();
        } finally {
            timeoutScheduler.shutdownNow();
        }
    }

    /** 先标记取消并处理尚未启动的任务，再中断工作线程。 */
    private void interruptRemaining() {
        runningByLogId.values().forEach(task -> cancelTask(task, "执行器停机等待超时，任务终止"));
        virtualExecutor.shutdownNow();
    }

    private static final class RunningTask {
        private static final int STATE_PENDING = 0;
        private static final int STATE_RUNNING = 1;
        private static final int STATE_FINISHED = 2;
        private static final int STATE_CANCELLED_BEFORE_START = 3;

        private final UUID jobId;
        private final UUID logId;
        private final JobContext context;
        /** 单调时钟记录受理时刻。 */
        private final long acceptedAt = System.nanoTime();
        /** 仅队首或无需串行的记录可以进入处理器。 */
        private final CountDownLatch turn = new CountDownLatch(1);
        private final AtomicInteger state = new AtomicInteger(STATE_PENDING);
        private final AtomicBoolean terminalReported = new AtomicBoolean(false);
        private volatile Future<?> future;
        private volatile boolean cancelled;
        private volatile boolean timedOut;
        private volatile String cancelReason;

        /**
         * 构造运行态任务句柄。
         *
         * @param jobId   任务配置 ID
         * @param logId   本次调度日志 ID
         * @param context 任务执行上下文
         */
        private RunningTask(UUID jobId, UUID logId, JobContext context) {
            this.jobId = jobId;
            this.logId = logId;
            this.context = context;
        }

        /**
         * 绑定异步执行句柄，若在绑定前已被标记取消或超时则立即中断。
         *
         * @param future 提交执行器返回的 Future
         */
        private synchronized void bindFuture(Future<?> future) {
            this.future = future;
            // 若在 bindFuture 前已被取消或超时，立即取消已绑定的 Future
            if (!isDone() && (this.cancelled || this.timedOut) && future != null) {
                future.cancel(true);
            }
        }

        /**
         * 原子尝试将任务状态从待执行切换为运行中。
         *
         * @return 切换成功返回 {@code true}
         */
        private boolean tryStart() {
            return state.compareAndSet(STATE_PENDING, STATE_RUNNING);
        }

        /**
         * 原子尝试在任务正式启动前将其取消，避免已取消任务继续进入执行体。
         *
         * @param reason 取消原因
         * @return 启动前取消成功返回 {@code true}
         */
        private boolean tryCancelBeforeStart(String reason) {
            if (!state.compareAndSet(STATE_PENDING, STATE_CANCELLED_BEFORE_START)) {
                return false;
            }
            this.cancelled = true;
            this.cancelReason = reason;
            this.context.markCancelled();
            Future<?> f = this.future;
            if (f != null) {
                f.cancel(false);
            }
            return true;
        }

        /**
         * 取消已在运行中的任务并向工作线程发送中断信号。
         *
         * @param reason 取消原因
         * @return 是否首次发起运行中取消
         */
        private synchronized boolean cancelRunning(String reason) {
            if (isDone() || cancelled || timedOut) {
                return false;
            }
            this.cancelled = true;
            this.cancelReason = reason;
            this.context.markCancelled();
            Future<?> f = this.future;
            if (f != null) {
                f.cancel(true);
            }
            return true;
        }

        /**
         * 标记任务已超时并中断运行中的执行线程。
         *
         * @param reason 超时原因
         */
        private synchronized void timeout(String reason) {
            if (isDone() || cancelled || timedOut) {
                return;
            }
            this.timedOut = true;
            this.cancelReason = reason;
            this.context.markCancelled();
            Future<?> f = this.future;
            if (f != null) {
                f.cancel(true);
            }
        }

        /**
         * 将任务状态标记为已完成。
         */
        private synchronized void markFinished() {
            state.set(STATE_FINISHED);
        }

        /**
         * 判断任务是否已到达已完成或启动前取消的终态。
         *
         * @return 已结束返回 {@code true}
         */
        private boolean isDone() {
            int cur = state.get();
            return cur == STATE_FINISHED || cur == STATE_CANCELLED_BEFORE_START;
        }

        /**
         * 原子抢占终态回调上报权，确保同一任务最多回调一次终态。
         *
         * @return 首次抢占成功返回 {@code true}
         */
        private boolean claimTerminalReport() {
            return terminalReported.compareAndSet(false, true);
        }
    }
}
