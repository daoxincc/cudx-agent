package com.cudx.cloud.api.job.model;

import com.cudx.cloud.api.job.dto.JobExecuteRequest;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 定时任务执行上下文。
 * <p>
 * 封装本次调度的任务元信息、执行参数、分片信息与取消状态，并提供 {@link #log(String, Object...)}
 * 用于采集业务执行日志，任务结束后统一回传至调度中心持久化展示。
 */
public class JobContext {

    private static final DateTimeFormatter LOG_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final int MAX_LOG_CHARS = 32_000;

    private final UUID jobId;
    private final UUID logId;
    private final String jobCode;
    private final String handlerName;
    private final String param;
    private final int shardIndex;
    private final int shardTotal;
    private final String traceId;
    /** 调度端提供的任务所属租户。 */
    private final String tenantId;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final ReentrantLock logLock = new ReentrantLock();
    private final StringBuilder logBuffer = new StringBuilder();

    /**
     * 构造任务执行上下文。
     *
     * @param jobId       任务主键
     * @param logId       本次执行日志主键
     * @param jobCode     任务编码
     * @param handlerName 处理器名称
     * @param param       执行参数（通常为 JSON）
     * @param shardIndex  当前分片索引（从 0 开始）
     * @param shardTotal  分片总数
     * @param traceId     链路追踪 ID
     */
    public JobContext(UUID jobId, UUID logId, String jobCode, String handlerName,
                      String param, int shardIndex, int shardTotal, String traceId) {
        this(new JobExecuteRequest(jobId, logId, jobCode, handlerName, param, shardIndex, shardTotal,
                0, null, null, traceId));
    }

    /**
     * 从执行请求提取任务身份与执行参数。
     * @param request 调度请求
     */
    public JobContext(JobExecuteRequest request) {
        this.jobId = request.jobId();
        this.logId = request.logId();
        this.jobCode = request.jobCode();
        this.handlerName = request.handlerName();
        this.param = request.param();
        this.shardIndex = request.shardIndex();
        this.shardTotal = request.shardTotal();
        this.traceId = request.traceId();
        this.tenantId = request.tenantId();
    }

    /**
     * 获取调度任务所属租户。
     * @return 租户编号，旧调度端未传递时为空
     */
    public String getTenantId() {
        return tenantId;
    }

    public UUID getJobId() {
        return jobId;
    }

    public UUID getLogId() {
        return logId;
    }

    public String getJobCode() {
        return jobCode;
    }

    public String getHandlerName() {
        return handlerName;
    }

    public String getParam() {
        return param;
    }

    public int getShardIndex() {
        return shardIndex;
    }

    public int getShardTotal() {
        return shardTotal;
    }

    public String getTraceId() {
        return traceId;
    }

    /**
     * 判断当前任务是否已被调度中心终止或超时中断。
     *
     * @return 若已取消返回 {@code true}
     */
    public boolean isCancelled() {
        return cancelled.get() || Thread.currentThread().isInterrupted();
    }

    /**
     * 标记当前任务已被取消。
     */
    public void markCancelled() {
        cancelled.set(true);
    }

    /**
     * 追加一条带时间戳的执行日志（支持 SLF4J 风格的 {@code {}} 占位符，使用 {@link ReentrantLock} 避免虚拟线程 pinning）。
     *
     * @param pattern 日志模板
     * @param args    模板参数
     */
    public void log(String pattern, Object... args) {
        logLock.lock();
        try {
            if (logBuffer.length() >= MAX_LOG_CHARS) {
                return;
            }
            String formatted = formatMessage(pattern, args);
            logBuffer.append('[')
                    .append(OffsetDateTime.now().format(LOG_TIME_FMT))
                    .append("] ")
                    .append(formatted)
                    .append('\n');
            if (logBuffer.length() > MAX_LOG_CHARS) {
                logBuffer.setLength(JobLogText.prefixLength(logBuffer, MAX_LOG_CHARS));
                logBuffer.append("\n... [日志已截断]");
            }
        } finally {
            logLock.unlock();
        }
    }

    /**
     * 获取当前已采集的完整执行日志文本。
     *
     * @return 日志内容
     */
    public String getLogContent() {
        logLock.lock();
        try {
            return logBuffer.toString();
        } finally {
            logLock.unlock();
        }
    }

    /**
     * 按 SLF4J 风格的 {@code {}} 占位符顺序格式化任务执行日志消息。
     *
     * @param pattern 消息模板
     * @param args    占位符参数
     * @return 格式化后的日志字符串
     */
    private String formatMessage(String pattern, Object... args) {
        if (pattern == null) {
            return "";
        }
        if (args == null || args.length == 0) {
            return pattern;
        }
        StringBuilder sb = new StringBuilder(pattern.length() + 32);
        int argIdx = 0;
        int cursor = 0;
        while (cursor < pattern.length()) {
            int placeholder = pattern.indexOf("{}", cursor);
            if (placeholder < 0 || argIdx >= args.length) {
                sb.append(pattern, cursor, pattern.length());
                break;
            }
            sb.append(pattern, cursor, placeholder);
            sb.append(args[argIdx++]);
            cursor = placeholder + 2;
        }
        return sb.toString();
    }
}
