package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.common.security.UserContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 未确认回调的本地持久化与退避补偿，每个执行器实例独占一个目录。 */
public final class JobCallbackOutbox implements AutoCloseable {
    /** 仅扫描日志编号与回调状态组成的文件，避免移动目录中的其他配置。 */
    private static final String CALLBACK_FILE_GLOB = "????????-????-????-????-????????????-*.json";
    private static final Logger log = LoggerFactory.getLogger(JobCallbackOutbox.class);
    private static final int MAX_RETRIES = 12;
    private final JobCallbackSink sink;
    private final ObjectMapper mapper;
    private final Path directory;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("cudx-job-callback").factory());

    /**
     * 创建回调补偿器。
     *
     * @param sink 实际投递入口
     * @param mapper 消息转换器
     * @param directory 实例独占的持久目录
     */
    public JobCallbackOutbox(JobCallbackSink sink, ObjectMapper mapper, Path directory) {
        this.sink = sink;
        this.mapper = mapper;
        this.directory = directory;
    }

    /** 恢复上次运行遗留的回调。 */
    public void start() {
        worker.scheduleWithFixedDelay(UserContextHolder.wrap(() -> replay(System.currentTimeMillis())),
                0, 1, TimeUnit.SECONDS);
    }

    /**
     * 同步尝试一次，失败后持久化并由后台补偿。
     *
     * @param request 执行结果
     */
    public void report(JobCallbackRequest request) {
        try {
            sink.report(request);
        } catch (RuntimeException ex) {
            log.warn("任务回调失败，转入补偿队列，日志编号={}", request.logId(), ex);
            boolean interrupted = Thread.interrupted();
            try {
                Files.createDirectories(directory);
                Path target = directory.resolve(fileName(request));
                store(target, new Pending(request, 0, System.currentTimeMillis()));
            } catch (IOException | RuntimeException failure) {
                log.error("任务回调无法持久化，需人工核查，日志编号={}", request.logId(), failure);
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /**
     * 临时文件写完后原子替换，避免扫描到不完整消息。
     *
     * @param target 目标文件
     * @param pending 待补偿消息
     * @throws IOException 写入失败
     */
    private void store(Path target, Pending pending) throws IOException {
        Path temp = Files.createTempFile(directory, "callback-", ".tmp");
        try {
            Files.write(temp, mapper.writeValueAsBytes(pending));
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * 逐条隔离异常，避免单条故障停止整个补偿线程。
     *
     * @param now 当前毫秒时间
     */
    void replay(long now) {
        try {
            if (!Files.isDirectory(directory)) {
                return;
            }
            try (var files = Files.newDirectoryStream(directory, CALLBACK_FILE_GLOB)) {
                for (Path file : files) {
                    if (worker.isShutdown()) {
                        break;
                    }
                    try {
                        retry(file, now);
                    } catch (IOException | RuntimeException ex) {
                        log.error("任务回调文件处理失败，文件={}", file.getFileName(), ex);
                    }
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.error("扫描任务回调目录失败", ex);
        }
    }

    /**
     * 仅成功后删除，耗尽次数后保留文件并告警。
     *
     * @param file 回调文件
     * @param now 当前毫秒时间
     * @throws IOException 回调文件读写失败
     */
    private void retry(Path file, long now) throws IOException {
        Pending pending;
        try {
            pending = mapper.readValue(Files.readAllBytes(file), Pending.class);
        } catch (JacksonException ex) {
            // 仅隔离无法反序列化的记录，临时读写异常仍留待下轮恢复。
            log.error("任务回调文件解析失败，文件={}", file.getFileName(), ex);
            isolateInvalid(file);
            return;
        }
        if (pending == null || pending.request() == null || pending.request().logId() == null
                || pending.request().handleStatus() == null || pending.attempt() < 0 || pending.attempt() >= MAX_RETRIES
                || !file.getFileName().toString().equals(fileName(pending.request()))) {
            isolateInvalid(file);
            return;
        }
        if (pending.due() > now) {
            return;
        }
        try {
            sink.report(pending.request());
        } catch (RuntimeException ex) {
            int attempt = pending.attempt() + 1;
            if (attempt >= MAX_RETRIES) {
                Files.move(file, file.resolveSibling(file.getFileName() + ".failed"), StandardCopyOption.REPLACE_EXISTING);
                log.error("任务回调补偿耗尽，需人工处理，日志编号={}", pending.request().logId(), ex);
            } else {
                log.warn("任务回调补偿失败，日志编号={}，次数={}", pending.request().logId(), attempt, ex);
                store(file, new Pending(pending.request(), attempt, now + TimeUnit.SECONDS.toMillis(1L << attempt)));
            }
            return;
        }
        Files.deleteIfExists(file);
    }

    /** 停止扫描，未确认消息留待重启恢复。 */
    @Override
    public void close() {
        worker.shutdownNow();
    }

    /** 持久化的请求、已补偿次数和下次可投递时间。 */
    private record Pending(JobCallbackRequest request, int attempt, long due) {
    }

    /**
     * 生成回调文件名，重放时用同一规则核对记录归属。
     *
     * @param request 回调请求
     * @return 文件名
     */
    private String fileName(JobCallbackRequest request) {
        return request.logId() + "-" + request.handleStatus() + ".json";
    }

    /**
     * 将损坏的记录移出扫描范围，保留原始内容供人工核查。
     *
     * @param file 回调文件
     * @throws IOException 移动失败
     */
    private void isolateInvalid(Path file) throws IOException {
        Path target = file.resolveSibling(file.getFileName() + ".invalid");
        if (Files.exists(target)) {
            target = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".invalid");
        }
        Files.move(file, target);
        log.error("已隔离无效任务回调记录，需人工核查，文件={}", target.getFileName());
    }
}
