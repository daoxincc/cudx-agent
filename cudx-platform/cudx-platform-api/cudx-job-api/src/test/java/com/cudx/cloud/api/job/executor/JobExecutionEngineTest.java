package com.cudx.cloud.api.job.executor;

import com.cudx.cloud.api.job.annotation.CudxJob;
import com.cudx.cloud.api.job.config.CudxJobExecutorProperties;
import com.cudx.cloud.api.job.dto.JobKillRequest;
import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.api.job.dto.JobExecuteRequest;
import com.cudx.cloud.api.job.enums.JobBlockStrategy;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JobExecutionEngine} 并发阻塞策略、启动前取消与提交失败清理测试（覆盖 SDK-01）。
 */
class JobExecutionEngineTest {

    public static class SampleHandler {
        private final CountDownLatch entered;
        private final CountDownLatch release;
        private final AtomicInteger invokeCount;

        public SampleHandler(CountDownLatch entered, CountDownLatch release, AtomicInteger invokeCount) {
            this.entered = entered;
            this.release = release;
            this.invokeCount = invokeCount;
        }

        @CudxJob(value = "sampleHandler", description = "测试处理器")
        public JobResult handle(JobContext ctx) throws InterruptedException {
            assertEquals("tenant-a", ctx.getTenantId());
            invokeCount.incrementAndGet();
            if (entered != null) {
                entered.countDown();
            }
            if (release != null) {
                release.await(5, TimeUnit.SECONDS);
            }
            return JobResult.success("ok");
        }
    }

    private JobHandlerRegistry registerSample(SampleHandler bean) {
        GenericApplicationContext ctx = new GenericApplicationContext();
        ctx.registerBean("sampleHandlerBean", SampleHandler.class, () -> bean);
        ctx.refresh();
        JobHandlerRegistry registry = new JobHandlerRegistry();
        registry.setApplicationContext(ctx);
        registry.afterSingletonsInstantiated();
        return registry;
    }

    private JobExecuteRequest buildRequest(UUID jobId, UUID logId, JobBlockStrategy strategy) {
        return new JobExecuteRequest(
                jobId, logId, "job-code", "sampleHandler", "{}", 0, 1, 60, strategy, "tenant-a", "trace-1");
    }

    @Test
    void shouldAllowOnlyOneExecutionOnConcurrentDiscardLater() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger invokeCount = new AtomicInteger(0);
        JobHandlerRegistry registry = registerSample(new SampleHandler(entered, release, invokeCount));

        List<JobCallbackRequest> callbacks = Collections.synchronizedList(new ArrayList<>());
        JobExecutionEngine engine = new JobExecutionEngine(registry, callbacks::add);

        UUID jobId = UUID.randomUUID();
        UUID log1 = UUID.randomUUID();
        UUID log2 = UUID.randomUUID();
        CyclicBarrier barrier = new CyclicBarrier(2);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> f1 = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return engine.submit(buildRequest(jobId, log1, JobBlockStrategy.DISCARD_LATER));
            });
            Future<String> f2 = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return engine.submit(buildRequest(jobId, log2, JobBlockStrategy.DISCARD_LATER));
            });

            String r1 = f1.get(5, TimeUnit.SECONDS);
            String r2 = f2.get(5, TimeUnit.SECONDS);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            release.countDown();

            // 等待执行完成清理占位
            long deadline = System.currentTimeMillis() + 5000;
            while (engine.hasActiveJob(jobId) && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }

            assertEquals(1, invokeCount.get(), "DISCARD_LATER 并发到达只允许一个任务执行");
            assertTrue(r1.contains("丢弃") ^ r2.contains("丢弃"), "两条调度中应恰好有一条被丢弃");
            long failedDiscardCount = callbacks.stream()
                    .filter(c -> c.handleStatus() == JobHandleStatus.FAILED && c.handleMsg().contains("DISCARD_LATER"))
                    .count();
            assertEquals(1, failedDiscardCount, "被丢弃的调度应上报一次明确丢弃回调");
        } finally {
            pool.shutdownNow();
            engine.shutdown();
        }
    }

    @Test
    void shouldCleanHoldersAndReportSingleTerminalWhenCancelledBeforeTaskStarts() throws Exception {
        AtomicInteger invokeCount = new AtomicInteger(0);
        JobHandlerRegistry registry = registerSample(new SampleHandler(null, null, invokeCount));
        List<JobCallbackRequest> callbacks = Collections.synchronizedList(new ArrayList<>());

        // 可控队列执行器：仅缓存 Runnable，暂不真正运行，确保任务体确实尚未启动
        List<Runnable> queued = Collections.synchronizedList(new ArrayList<>());
        ExecutorService manualExecutor = manualExecutor(queued);
        JobExecutionEngine engine = new JobExecutionEngine(registry, callbacks::add, manualExecutor);
        try {
            UUID jobId = UUID.randomUUID();
            UUID logId = UUID.randomUUID();
            engine.submit(buildRequest(jobId, logId, JobBlockStrategy.DISCARD_LATER));
            assertEquals(1, queued.size());
            assertTrue(engine.hasActiveJob(jobId));
            assertTrue(engine.hasRunningLog(logId));

            // 任务体尚未启动前直接 kill
            assertTrue(engine.kill(logId));
            assertFalse(engine.hasActiveJob(jobId), "启动前取消必须清理 activeByJobId 占位");
            assertFalse(engine.hasRunningLog(logId), "启动前取消必须清理 runningByLogId 占位");

            // 即便后续队列里的 Runnable 意外被执行，也不能再运行处理器或重复上报终态
            queued.get(0).run();
            assertEquals(0, invokeCount.get());
            long terminalCount = callbacks.stream()
                    .filter(c -> c.logId().equals(logId) && c.handleStatus() != JobHandleStatus.RUNNING)
                    .count();
            assertEquals(1, terminalCount, "启动前取消应精确上报一次终态回调");
            assertEquals(JobHandleStatus.KILLED, callbacks.get(0).handleStatus());
        } finally {
            engine.shutdown();
        }
    }

    @Test
    void shouldCleanHoldersAndReportSingleTerminalWhenCancelledConcurrentlyWithSubmitRejection() throws Exception {
        AtomicInteger invokeCount = new AtomicInteger(0);
        JobHandlerRegistry registry = registerSample(new SampleHandler(null, null, invokeCount));
        List<JobCallbackRequest> callbacks = Collections.synchronizedList(new ArrayList<>());

        UUID jobId = UUID.randomUUID();
        UUID logId = UUID.randomUUID();
        final JobExecutionEngine[] engineHolder = new JobExecutionEngine[1];

        // 模拟提交过程中并发收到 kill 后线程池再抛出 RejectedExecutionException
        ExecutorService rejectingExecutor = new AbstractExecutorService() {
            @Override
            public void shutdown() {}
            @Override
            public List<Runnable> shutdownNow() { return List.of(); }
            @Override
            public boolean isShutdown() { return false; }
            @Override
            public boolean isTerminated() { return false; }
            @Override
            public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
            @Override
            public void execute(Runnable command) {
                engineHolder[0].kill(logId);
                throw new RejectedExecutionException("pool saturated");
            }
        };

        JobExecutionEngine engine = new JobExecutionEngine(registry, callbacks::add, rejectingExecutor);
        engineHolder[0] = engine;
        try {
            assertThrows(RejectedExecutionException.class,
                    () -> engine.submit(buildRequest(jobId, logId, JobBlockStrategy.DISCARD_LATER)));
            assertFalse(engine.hasActiveJob(jobId), "提交失败必须清理 activeByJobId 占位");
            assertFalse(engine.hasRunningLog(logId), "提交失败必须清理 runningByLogId 占位");

            long terminalCount = callbacks.stream()
                    .filter(c -> c.logId().equals(logId) && c.handleStatus() != JobHandleStatus.RUNNING)
                    .count();
            assertEquals(1, terminalCount, "取消与线程池拒绝提交同时发生时也只能上报一次终态");
        } finally {
            engine.shutdown();
        }
    }

    @Test
    void shouldDeduplicateRepeatedLogIdOnSameExecutor() throws Exception {
        AtomicInteger invokeCount = new AtomicInteger(0);
        JobHandlerRegistry registry = registerSample(new SampleHandler(null, null, invokeCount));
        List<JobCallbackRequest> callbacks = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch completed = new CountDownLatch(1);
        JobExecutionEngine engine = new JobExecutionEngine(registry, event -> {
            callbacks.add(event);
            if (event.handleStatus() == JobHandleStatus.SUCCESS) {
                completed.countDown();
            }
        });
        try {
            UUID jobId = UUID.randomUUID();
            UUID logId = UUID.randomUUID();
            String first = engine.submit(buildRequest(jobId, logId, JobBlockStrategy.DISCARD_LATER));
            String second = engine.submit(buildRequest(jobId, logId, JobBlockStrategy.DISCARD_LATER));
            assertTrue(first.contains("已受理"));
            assertTrue(second.contains("幂等忽略"));
            assertTrue(completed.await(2, TimeUnit.SECONDS));
            assertEquals(1, invokeCount.get());
        } finally {
            engine.shutdown();
        }
    }

    /** 运行通知期间收到终止指令后，禁止再进入业务处理器。 */
    @Test
    void shouldSkipHandlerWhenKilledDuringRunningCallback() throws Exception {
        UUID logId = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch killed = new CountDownLatch(1);
        JobExecutionEngine engine = new JobExecutionEngine(registerSample(new SampleHandler(null, null, calls)), event -> {
            if (event.handleStatus() == JobHandleStatus.RUNNING) {
                running.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    org.slf4j.LoggerFactory.getLogger(getClass()).debug("运行通知被终止指令打断", ex);
                    Thread.currentThread().interrupt();
                }
            } else if (event.handleStatus() == JobHandleStatus.KILLED) {
                killed.countDown();
            }
        });
        try {
            engine.submit(buildRequest(UUID.randomUUID(), logId, JobBlockStrategy.SERIAL));
            assertTrue(running.await(2, TimeUnit.SECONDS));
            assertTrue(engine.kill(logId));
            release.countDown();
            assertTrue(killed.await(2, TimeUnit.SECONDS));
            assertEquals(0, calls.get());
        } finally {
            release.countDown();
            engine.shutdown();
        }
    }

    /** 串行排队任务应在前序处理器释放前响应终止。 */
    @Test
    void shouldCancelSerialWaiterWithoutWaitingForPredecessor() throws Exception {
        UUID jobId = UUID.randomUUID();
        UUID queuedId = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch killed = new CountDownLatch(1);
        List<JobCallbackRequest> cancellations = Collections.synchronizedList(new ArrayList<>());
        JobExecutionEngine engine = new JobExecutionEngine(registerSample(new SampleHandler(entered, release, calls)), event -> {
            if (queuedId.equals(event.logId()) && event.handleStatus() == JobHandleStatus.KILLED) {
                cancellations.add(event);
                killed.countDown();
            }
        });
        try {
            engine.submit(buildRequest(jobId, UUID.randomUUID(), JobBlockStrategy.SERIAL));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            engine.submit(buildRequest(jobId, queuedId, JobBlockStrategy.SERIAL));
            assertTrue(engine.kill(queuedId));
            assertTrue(killed.await(2, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
            assertNull(cancellations.getFirst().handleStartTime());
            assertEquals(0L, cancellations.getFirst().durationMs());
        } finally {
            release.countDown();
            engine.shutdown();
        }
    }

    /** 取消队尾不能移除正在执行的队首占位，否则丢弃策略会放行新任务。 */
    @Test
    void shouldRetainActivePredecessorAfterCancellingQueueTail() throws Exception {
        UUID jobId = UUID.randomUUID();
        UUID queuedId = UUID.randomUUID();
        UUID laterId = UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<JobCallbackRequest> callbacks = Collections.synchronizedList(new ArrayList<>());
        JobExecutionEngine engine = new JobExecutionEngine(
                registerSample(new SampleHandler(entered, release, new AtomicInteger())),
                callbacks::add, Executors.newSingleThreadExecutor());
        try {
            engine.submit(buildRequest(jobId, UUID.randomUUID(), JobBlockStrategy.SERIAL));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            engine.submit(buildRequest(jobId, queuedId, JobBlockStrategy.SERIAL));
            assertTrue(engine.kill(queuedId));
            assertTrue(engine.hasActiveJob(jobId));
            engine.submit(buildRequest(jobId, laterId, JobBlockStrategy.DISCARD_LATER));
            assertFalse(engine.hasRunningLog(laterId));
            assertTrue(callbacks.stream().anyMatch(event -> laterId.equals(event.logId())
                    && event.handleStatus() == JobHandleStatus.FAILED));
        } finally {
            release.countDown();
            engine.shutdown();
        }
    }

    /** 无效任务编号不能占用幂等键，修正后的原日志应能受理。 */
    @Test
    void shouldValidateJobIdBeforeAcceptingLogId() throws Exception {
        UUID logId = UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        JobExecutionEngine engine = new JobExecutionEngine(
                registerSample(new SampleHandler(entered, null, new AtomicInteger())), event -> { });
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> engine.submit(buildRequest(null, logId, JobBlockStrategy.SERIAL)));
            engine.submit(buildRequest(UUID.randomUUID(), logId, JobBlockStrategy.SERIAL));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
        } finally {
            engine.shutdown();
        }
    }

    /** 长时间排队跨越整个去重窗口时，运行期防重和完成后的淘汰均应生效。 */
    @Test
    void shouldEvictLongLivedLogOnlyAfterItsCompletionWindow() throws Exception {
        UUID jobId = UUID.randomUUID();
        UUID queuedId = UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobExecutionEngine engine = new JobExecutionEngine(
                registerSample(new SampleHandler(entered, release, new AtomicInteger())),
                event -> { }, Executors.newSingleThreadExecutor());
        try {
            engine.submit(buildRequest(jobId, UUID.randomUUID(), JobBlockStrategy.SERIAL));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            JobExecuteRequest queued = buildRequest(jobId, queuedId, JobBlockStrategy.SERIAL);
            engine.submit(queued);
            fillCompletionWindow(engine, jobId);
            assertTrue(engine.submit(queued).contains("幂等忽略"));
            assertTrue(engine.kill(queuedId));
            assertTrue(engine.submit(queued).contains("幂等忽略"));
            fillCompletionWindow(engine, jobId);
            assertTrue(engine.submit(queued).contains("已受理"));
            assertTrue(engine.kill(queuedId));
        } finally {
            release.countDown();
            engine.shutdown();
        }
    }

    /**
     * 以同步丢弃的执行记录填满完成窗口。
     *
     * @param engine 执行引擎
     * @param jobId 运行中的任务编号
     */
    private void fillCompletionWindow(JobExecutionEngine engine, UUID jobId) {
        for (int index = 0; index < JobExecutionEngine.MAX_RECENT_LOG_IDS; index++) {
            engine.submit(buildRequest(jobId, UUID.randomUUID(), JobBlockStrategy.DISCARD_LATER));
        }
    }

    /**
     * 构造可指定启动顺序的执行器。
     *
     * @param queued 等待测试启动的任务
     * @return 可控执行器
     */
    private ExecutorService manualExecutor(List<Runnable> queued) {
        return new AbstractExecutorService() {
            @Override
            public void shutdown() {}
            @Override
            public List<Runnable> shutdownNow() { return List.of(); }
            @Override
            public boolean isShutdown() { return false; }
            @Override
            public boolean isTerminated() { return false; }
            @Override
            public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
            @Override
            public void execute(Runnable command) { queued.add(command); }
        };

    }

    /** 即使后受理任务的线程先启动，仍按受理顺序进入处理器。 */
    @Test
    void serialFollowsAcceptanceOrderAndSkipsCancelledMiddle() throws Exception {
        List<Runnable> queued = new ArrayList<>();
        List<UUID> order = Collections.synchronizedList(new ArrayList<>());
        var engine = new JobExecutionEngine(registerSample(new SampleHandler(null, null, new AtomicInteger())),
                event -> {
                    if (event.handleStatus() == JobHandleStatus.RUNNING) {
                        order.add(event.logId());
                    }
                }, manualExecutor(queued));
        UUID job = UUID.randomUUID();
        List<UUID> ids = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            ids.forEach(id -> engine.submit(buildRequest(job, id, JobBlockStrategy.SERIAL)));
            assertTrue(engine.kill(ids.get(1)));
            var tail = threads.submit(queued.getLast());
            assertThrows(java.util.concurrent.TimeoutException.class, () -> tail.get(150, TimeUnit.MILLISECONDS));
            queued.getFirst().run();
            tail.get(3, TimeUnit.SECONDS);
            assertEquals(List.of(ids.getFirst(), ids.getLast()), order);
        } finally {
            engine.shutdown();
        }
    }

    /** 超时的等待者不能进入处理器。 */
    @Test
    void serialQueueTimeoutDoesNotInvokeHandler() {
        List<Runnable> queued = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        List<JobCallbackRequest> results = new ArrayList<>();
        var engine = new JobExecutionEngine(registerSample(new SampleHandler(null, null, calls)),
                results::add, manualExecutor(queued));
        UUID job = UUID.randomUUID();
        try {
            engine.submit(buildRequest(job, UUID.randomUUID(), JobBlockStrategy.SERIAL));
            engine.submit(new JobExecuteRequest(job, UUID.randomUUID(), "job", "sampleHandler", "{}", 0, 1,
                    1, JobBlockStrategy.SERIAL, "tenant-a", "trace"));
            queued.getLast().run();
            assertEquals(JobHandleStatus.TIMEOUT, results.getFirst().handleStatus());
            assertEquals(0, calls.get());
            queued.getFirst().run();
        } finally {
            engine.shutdown();
        }
    }

    /** 模拟滚动发布：存量任务成功完成，排空后不再进入业务处理器。 */
    @Test
    void drainsWorkBeforeStoppingTimeoutWatcher() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        List<JobCallbackRequest> results = Collections.synchronizedList(new ArrayList<>());
        var pool = Executors.newVirtualThreadPerTaskExecutor();
        var engine = new JobExecutionEngine(registerSample(new SampleHandler(entered, release, calls)), results::add, pool);
        UUID job = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID late = UUID.randomUUID();
        try (var closer = Executors.newSingleThreadExecutor()) {
            engine.submit(buildRequest(job, first, JobBlockStrategy.SERIAL));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var shutdown = closer.submit(engine::shutdown);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!pool.isShutdown() && System.nanoTime() < end) {
                Thread.onSpinWait();
            }
            assertTrue(pool.isShutdown());
            assertFalse(shutdown.isDone());
            engine.submit(buildRequest(job, late, JobBlockStrategy.SERIAL));
            release.countDown();
            shutdown.get(3, TimeUnit.SECONDS);
            assertEquals(1, calls.get());
            assertTrue(results.stream().anyMatch(r -> first.equals(r.logId()) && r.handleStatus() == JobHandleStatus.SUCCESS));
            assertTrue(results.stream().anyMatch(r -> late.equals(r.logId()) && r.handleStatus() == JobHandleStatus.FAILED));
        } finally {
            release.countDown();
            engine.shutdown();
        }
    }

    /** 处理器已经返回后，迟到的终止请求不能中断终态回调。 */
    @Test
    void shouldRejectKillDuringTerminalReport() throws Exception {
        CountDownLatch reporting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        UUID id = UUID.randomUUID();
        var engine = new JobExecutionEngine(registerSample(new SampleHandler(null, null, new AtomicInteger())), result -> {
            if (result.handleStatus() == JobHandleStatus.SUCCESS) {
                reporting.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }
        });
        try {
            engine.submit(buildRequest(UUID.randomUUID(), id, JobBlockStrategy.SERIAL));
            assertTrue(reporting.await(3, TimeUnit.SECONDS));
            assertFalse(engine.kill(id));
        } finally {
            release.countDown();
            engine.shutdown();
        }
    }

    /** 长超时任务提前结束后，取消的定时器不应一直占用队列。 */
    @Test
    void shouldRemoveCancelledTimeoutImmediately() {
        try (var timer = JobExecutionEngine.createTimeoutScheduler()) {
            var watcher = timer.schedule(() -> true, 1, TimeUnit.HOURS);
            assertTrue(watcher.cancel(false));
            assertTrue(timer.getQueue().isEmpty());
        }
    }

    /** 业务断言失败必须产生失败回调，不能等巡检误判为超时。 */
    @Test
    void shouldReportAssertionFailure() {
        List<Runnable> queued = new ArrayList<>();
        List<JobCallbackRequest> results = new ArrayList<>();
        var handler = new SampleHandler(null, null, new AtomicInteger()) {
            @Override
            @CudxJob("sampleHandler")
            public JobResult handle(JobContext ctx) {
                throw new AssertionError("任务结果校验失败");
            }
        };
        var engine = new JobExecutionEngine(registerSample(handler), results::add, manualExecutor(queued));
        try {
            engine.submit(buildRequest(UUID.randomUUID(), UUID.randomUUID(), JobBlockStrategy.SERIAL));
            queued.getFirst().run();
            assertEquals(List.of(JobHandleStatus.RUNNING, JobHandleStatus.FAILED),
                    results.stream().map(JobCallbackRequest::handleStatus).toList());
        } finally {
            engine.shutdown();
        }
    }

    /** 远程终止请求必须同时命中任务与执行日志。 */
    @Test
    void remoteKillRequiresMatchingJobAndLog() {
        var registry = registerSample(new SampleHandler(null, null, new AtomicInteger()));
        List<JobCallbackRequest> results = new ArrayList<>();
        var engine = new JobExecutionEngine(registry, results::add, manualExecutor(new ArrayList<>()));
        var props = new CudxJobExecutorProperties();
        props.setAccessToken("test");
        var controller = new CudxJobExecutorController(engine, registry, props);
        UUID job = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        try {
            engine.submit(buildRequest(job, id, JobBlockStrategy.SERIAL));
            assertFalse(controller.kill("test", new JobKillRequest(UUID.randomUUID(), id)).data());
            assertFalse(controller.kill("test", new JobKillRequest(null, id)).data());
            assertTrue(results.isEmpty());
            assertTrue(controller.kill("test", new JobKillRequest(job, id)).data());
            assertEquals(JobHandleStatus.KILLED, results.getFirst().handleStatus());
        } finally {
            engine.shutdown();
        }
    }

    /** 开始通知阻塞期间也要消耗执行预算，不能超时后才调用处理器。 */
    @Test
    void shouldTimeOutWhileReportingRunning() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        List<JobHandleStatus> results = new ArrayList<>();
        JobExecutionEngine engine = new JobExecutionEngine(registerSample(new SampleHandler(null, null, calls)), event -> {
            if (event.handleStatus() == JobHandleStatus.RUNNING) {
                try {
                    release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    org.slf4j.LoggerFactory.getLogger(getClass()).debug("开始通知因任务超时而中断", ex);
                    Thread.currentThread().interrupt();
                }
            } else {
                results.add(event.handleStatus());
                terminal.countDown();
            }
        });
        try {
            engine.submit(new JobExecuteRequest(UUID.randomUUID(), UUID.randomUUID(), "job", "sampleHandler",
                    "{}", 0, 1, 1, JobBlockStrategy.DISCARD_LATER, "tenant-a", "trace"));
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            assertEquals(List.of(JobHandleStatus.TIMEOUT), results);
            assertEquals(0, calls.get());
        } finally {
            release.countDown();
            engine.shutdown();
        }
    }
}
