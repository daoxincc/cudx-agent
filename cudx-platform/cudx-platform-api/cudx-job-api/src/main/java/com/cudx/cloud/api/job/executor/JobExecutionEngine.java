package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.api.job.dto.JobExecuteRequest;
import com.cudx.cloud.api.job.enums.JobBlockStrategy;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.util.StringUtils;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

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
    private static final int MAX_MSG_CHARS = 32_000;
    private static final int MAX_RECENT_LOG_IDS = 4096;

    private final JobHandlerRegistry registry;
    private final JobCallbackSink callbackSink;
    private final ExecutorService virtualExecutor;
    private final ScheduledExecutorService timeoutScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "cudx-job-timeout-watcher");
        t.setDaemon(true);
        return t;
    });

    /** 正在运行或排队中的任务句柄（logId -> RunningTask） */
    private final Map<UUID, RunningTask> runningByLogId = new ConcurrentHashMap<>();
    /** 同 jobId 当前活跃任务（用于 DISCARD_LATER / COVER_EARLY 阻塞策略） */
    private final Map<UUID, RunningTask> activeByJobId = new ConcurrentHashMap<>();
    /** 同 jobId 串行锁（用于 SERIAL 阻塞策略） */
    private final Map<UUID, ReentrantLock> serialLocks = new ConcurrentHashMap<>();
    /** 有界已受理 logId 集合（用于同实例 HTTP 回执丢失重投时的幂等防重） */
    private final Set<UUID> recentAcceptedLogIds = ConcurrentHashMap.newKeySet();
    private final Queue<UUID> recentAcceptedOrder = new ConcurrentLinkedQueue<>();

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
        if (request == null || request.logId() == null || !StringUtils.hasText(request.handlerName())) {
            throw new IllegalArgumentException("无效的任务执行请求：logId 与 handlerName 不能为空");
        }
        JobHandlerRegistry.RegisteredJobHandler handler = registry.get(request.handlerName());
        if (handler == null) {
            throw new IllegalArgumentException("当前服务未注册 @CudxJob 处理器：" + request.handlerName());
        }

        // 基于 logId 的同实例幂等防重：避免执行器已受理但 HTTP 回执丢失后同实例重投造成重复执行
        if (!markLogIdAccepted(request.logId())) {
            return "重复调度请求(logId=" + request.logId() + ")已幂等忽略";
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
        AtomicReference<RunningTask> coveredOldRef = new AtomicReference<>();

        activeByJobId.compute(request.jobId(), (k, existing) -> {
            if (blockStrategy == JobBlockStrategy.DISCARD_LATER) {
                if (existing != null && !existing.isDone()) {
                    discardedByRef.set(existing);
                    return existing;
                }
                runningByLogId.put(request.logId(), newTask);
                return newTask;
            }
            if (blockStrategy == JobBlockStrategy.COVER_EARLY && existing != null && !existing.isDone()) {
                coveredOldRef.set(existing);
            }
            runningByLogId.put(request.logId(), newTask);
            return newTask;
        });

        RunningTask blockingTask = discardedByRef.get();
        if (blockingTask != null) {
            String msg = "命中阻塞策略 DISCARD_LATER：前序任务(logId=" + blockingTask.logId + ")仍在运行，本次调度已丢弃";
            reportQuietly(new JobCallbackRequest(
                    request.logId(), JobHandleStatus.FAILED, msg, OffsetDateTime.now(), OffsetDateTime.now(), 0L));
            return msg;
        }

        RunningTask coveredOld = coveredOldRef.get();
        if (coveredOld != null) {
            cancelTask(coveredOld, "被新调度(logId=" + request.logId() + ")按 COVER_EARLY 策略覆盖终止");
        }

        try {
            Future<?> future = virtualExecutor.submit(() -> executeTask(request, handler, newTask, blockStrategy));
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
                        "任务提交执行器失败：" + ex.getMessage(), now, now, 0L));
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
        if (logId == null) {
            return false;
        }
        RunningTask task = runningByLogId.get(logId);
        if (task == null || task.isDone()) {
            return false;
        }
        cancelTask(task, "已被管理员/调度中心手动终止");
        return true;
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

    private boolean markLogIdAccepted(UUID logId) {
        if (!recentAcceptedLogIds.add(logId)) {
            return false;
        }
        recentAcceptedOrder.add(logId);
        while (recentAcceptedOrder.size() > MAX_RECENT_LOG_IDS) {
            UUID oldest = recentAcceptedOrder.poll();
            if (oldest != null && !runningByLogId.containsKey(oldest)) {
                recentAcceptedLogIds.remove(oldest);
            }
        }
        return true;
    }

    private void cancelTask(RunningTask task, String reason) {
        if (task.tryCancelBeforeStart(reason)) {
            // 任务体尚未开始，executeTask 的 finally 不会运行，必须在此立即清理两处占位并仅上报一次终态
            cleanupTaskHolders(task);
            OffsetDateTime now = OffsetDateTime.now();
            reportTerminalOnce(task, new JobCallbackRequest(
                    task.logId, JobHandleStatus.KILLED, buildFinalMessage(task, reason), now, now, 0L));
            return;
        }
        task.cancelRunning(reason);
    }

    private void cleanupTaskHolders(RunningTask task) {
        runningByLogId.remove(task.logId, task);
        activeByJobId.remove(task.jobId, task);
    }

    private void reportTerminalOnce(RunningTask task, JobCallbackRequest callback) {
        if (task.claimTerminalReport()) {
            reportQuietly(callback);
        }
    }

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

        ReentrantLock serialLock = blockStrategy == JobBlockStrategy.SERIAL
                ? serialLocks.computeIfAbsent(request.jobId(), k -> new ReentrantLock())
                : null;
        if (serialLock != null) {
            serialLock.lock();
        }
        OffsetDateTime startTime = OffsetDateTime.now();
        ScheduledFuture<?> timeoutWatcher = null;
        if (StringUtils.hasText(request.traceId())) {
            MDC.put(TRACE_ID_KEY, request.traceId());
        }
        try {
            reportQuietly(new JobCallbackRequest(
                    request.logId(), JobHandleStatus.RUNNING, "执行器已开始运行处理器 " + request.handlerName(), startTime, null, null));

            if (request.timeoutSeconds() > 0) {
                timeoutWatcher = timeoutScheduler.schedule(
                        () -> task.timeout("执行超过设定超时时间 " + request.timeoutSeconds() + " 秒，已强制中断"),
                        request.timeoutSeconds(),
                        TimeUnit.SECONDS
                );
            }

            JobResult result = handler.invoke(task.context);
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
        } catch (Exception ex) {
            OffsetDateTime endTime = OffsetDateTime.now();
            long durationMs = Math.max(0L, Duration.between(startTime, endTime).toMillis());
            if (task.timedOut) {
                reportTerminalOnce(task, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.TIMEOUT, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else if (task.cancelled) {
                reportTerminalOnce(task, new JobCallbackRequest(
                        request.logId(), JobHandleStatus.KILLED, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else {
                log.error("Job handler '{}' execution failed (logId={}): {}",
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
            if (serialLock != null) {
                serialLock.unlock();
            }
            MDC.remove(TRACE_ID_KEY);
        }
    }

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
            return combined.substring(0, MAX_MSG_CHARS) + "\n... [内容已截断]";
        }
        return combined;
    }

    private String formatStackTrace(Throwable ex) {
        StringWriter sw = new StringWriter();
        ex.printStackTrace(new PrintWriter(sw));
        String full = sw.toString();
        return full.length() > 8000 ? full.substring(0, 8000) + "\n... [堆栈已截断]" : full;
    }

    private void reportQuietly(JobCallbackRequest callback) {
        try {
            callbackSink.report(callback);
        } catch (Exception ex) {
            log.error("Failed to report job callback (logId={}, status={}): {}",
                    callback.logId(), callback.handleStatus(), ex.getMessage());
        }
    }

    /**
     * 优雅关闭内部线程池。
     */
    public void shutdown() {
        timeoutScheduler.shutdownNow();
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
        private final AtomicInteger state = new AtomicInteger(STATE_PENDING);
        private final AtomicBoolean terminalReported = new AtomicBoolean(false);
        private volatile Future<?> future;
        private volatile boolean cancelled;
        private volatile boolean timedOut;
        private volatile String cancelReason;

        private RunningTask(UUID jobId, UUID logId, JobContext context) {
            this.jobId = jobId;
            this.logId = logId;
            this.context = context;
        }

        private void bindFuture(Future<?> future) {
            this.future = future;
            // 若在 bindFuture 前已被取消或超时，立即取消已绑定的 Future
            if ((this.cancelled || this.timedOut) && future != null) {
                future.cancel(true);
            }
        }

        private boolean tryStart() {
            return state.compareAndSet(STATE_PENDING, STATE_RUNNING);
        }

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

        private void cancelRunning(String reason) {
            this.cancelled = true;
            this.cancelReason = reason;
            this.context.markCancelled();
            Future<?> f = this.future;
            if (f != null) {
                f.cancel(true);
            }
        }

        private void timeout(String reason) {
            if (isDone()) {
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

        private void markFinished() {
            state.set(STATE_FINISHED);
        }

        private boolean isDone() {
            int cur = state.get();
            return cur == STATE_FINISHED || cur == STATE_CANCELLED_BEFORE_START;
        }

        private boolean claimTerminalReport() {
            return terminalReported.compareAndSet(false, true);
        }
    }
}
