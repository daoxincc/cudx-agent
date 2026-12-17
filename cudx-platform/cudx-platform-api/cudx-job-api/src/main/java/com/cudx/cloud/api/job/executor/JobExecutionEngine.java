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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 定时任务执行器运行引擎。
 * <p>
 * 基于 Java 21 虚拟线程异步执行 {@code @CudxJob} 任务，内置：
 * <ul>
 *     <li>三种阻塞策略：{@code DISCARD_LATER}（丢弃后续）、{@code SERIAL}（单机串行）、{@code COVER_EARLY}（覆盖前序）</li>
 *     <li>执行超时自动中断与手动 {@code kill} 中断</li>
 *     <li>执行状态与日志采集回传（通过 {@link JobCallbackSink}）</li>
 * </ul>
 */
public class JobExecutionEngine {

    private static final Logger log = LoggerFactory.getLogger(JobExecutionEngine.class);
    private static final String TRACE_ID_KEY = "traceId";
    private static final int MAX_MSG_CHARS = 32_000;

    private final JobHandlerRegistry registry;
    private final JobCallbackSink callbackSink;
    private final ExecutorService virtualExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService timeoutScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "cudx-job-timeout-watcher");
        t.setDaemon(true);
        return t;
    });

    /** 正在运行中的任务句柄（logId -> RunningTask） */
    private final Map<UUID, RunningTask> runningByLogId = new ConcurrentHashMap<>();
    /** 同 jobId 当前活跃任务（用于 DISCARD_LATER / COVER_EARLY 阻塞策略） */
    private final Map<UUID, RunningTask> activeByJobId = new ConcurrentHashMap<>();
    /** 同 jobId 串行锁（用于 SERIAL 阻塞策略） */
    private final Map<UUID, ReentrantLock> serialLocks = new ConcurrentHashMap<>();

    /**
     * 构造执行器运行引擎。
     *
     * @param registry     处理器注册表
     * @param callbackSink 回调接收器
     */
    public JobExecutionEngine(JobHandlerRegistry registry, JobCallbackSink callbackSink) {
        this.registry = registry;
        this.callbackSink = callbackSink;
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

        JobBlockStrategy blockStrategy = request.blockStrategy() != null
                ? request.blockStrategy()
                : JobBlockStrategy.DISCARD_LATER;

        if (blockStrategy == JobBlockStrategy.DISCARD_LATER) {
            RunningTask existing = activeByJobId.get(request.jobId());
            if (existing != null && !existing.isDone()) {
                String msg = "命中阻塞策略 DISCARD_LATER：前序任务(logId=" + existing.logId + ")仍在运行，本次调度已丢弃";
                reportQuietly(new JobCallbackRequest(
                        request.logId(), JobHandleStatus.FAILED, msg, OffsetDateTime.now(), OffsetDateTime.now(), 0L));
                return msg;
            }
        } else if (blockStrategy == JobBlockStrategy.COVER_EARLY) {
            RunningTask existing = activeByJobId.get(request.jobId());
            if (existing != null && !existing.isDone()) {
                existing.cancel("被新调度(logId=" + request.logId() + ")按 COVER_EARLY 策略覆盖终止");
            }
        }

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
        RunningTask task = new RunningTask(request.jobId(), request.logId(), context);
        runningByLogId.put(request.logId(), task);
        activeByJobId.put(request.jobId(), task);

        Future<?> future = virtualExecutor.submit(() -> executeTask(request, handler, task, blockStrategy));
        task.bindFuture(future);
        return "任务已受理并提交至虚拟线程异步执行";
    }

    /**
     * 中止指定执行日志对应的正在运行的任务。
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
        task.cancel("已被管理员/调度中心手动终止");
        return true;
    }

    private void executeTask(
            JobExecuteRequest request,
            JobHandlerRegistry.RegisteredJobHandler handler,
            RunningTask task,
            JobBlockStrategy blockStrategy
    ) {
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
            // 通知调度中心任务已进入 RUNNING 状态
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
                reportQuietly(new JobCallbackRequest(
                        request.logId(), JobHandleStatus.TIMEOUT, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else if (task.cancelled) {
                reportQuietly(new JobCallbackRequest(
                        request.logId(), JobHandleStatus.KILLED, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else if (result != null && result.ok()) {
                reportQuietly(new JobCallbackRequest(
                        request.logId(), JobHandleStatus.SUCCESS, buildFinalMessage(task, result.message()), startTime, endTime, durationMs));
            } else {
                String failMsg = result != null ? result.message() : "处理器返回失败结果";
                reportQuietly(new JobCallbackRequest(
                        request.logId(), JobHandleStatus.FAILED, buildFinalMessage(task, failMsg), startTime, endTime, durationMs));
            }
        } catch (Exception ex) {
            OffsetDateTime endTime = OffsetDateTime.now();
            long durationMs = Math.max(0L, Duration.between(startTime, endTime).toMillis());
            if (task.timedOut) {
                reportQuietly(new JobCallbackRequest(
                        request.logId(), JobHandleStatus.TIMEOUT, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else if (task.cancelled) {
                reportQuietly(new JobCallbackRequest(
                        request.logId(), JobHandleStatus.KILLED, buildFinalMessage(task, task.cancelReason), startTime, endTime, durationMs));
            } else {
                log.error("Job handler '{}' execution failed (logId={}): {}",
                        request.handlerName(), request.logId(), ex.getMessage(), ex);
                String errText = formatStackTrace(ex);
                reportQuietly(new JobCallbackRequest(
                        request.logId(), JobHandleStatus.FAILED, buildFinalMessage(task, errText), startTime, endTime, durationMs));
            }
        } finally {
            if (timeoutWatcher != null) {
                timeoutWatcher.cancel(false);
            }
            task.markDone();
            runningByLogId.remove(request.logId(), task);
            activeByJobId.remove(request.jobId(), task);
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
        private final UUID jobId;
        private final UUID logId;
        private final JobContext context;
        private volatile Future<?> future;
        private volatile boolean done;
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
        }

        private void cancel(String reason) {
            this.cancelled = true;
            this.cancelReason = reason;
            this.context.markCancelled();
            Future<?> f = this.future;
            if (f != null) {
                f.cancel(true);
            }
        }

        private void timeout(String reason) {
            if (this.done) {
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

        private void markDone() {
            this.done = true;
        }

        private boolean isDone() {
            return this.done;
        }
    }
}
