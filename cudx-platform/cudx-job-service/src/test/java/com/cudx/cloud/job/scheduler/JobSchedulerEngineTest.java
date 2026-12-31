package com.cudx.cloud.job.scheduler;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.job.constant.JobStatusConstants;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.enums.JobMisfireStrategy;
import com.cudx.cloud.job.enums.JobScheduleType;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobLogMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link JobSchedulerEngine} 预读抢占、Misfire 策略、自适应休眠与超时巡检单元测试。
 */
@ExtendWith(MockitoExtension.class)
class JobSchedulerEngineTest {

    @Mock
    private JobInfoMapper jobInfoMapper;
    @Mock
    private JobLogMapper jobLogMapper;
    @Mock
    private ScheduleTimeCalculator timeCalculator;
    @Mock
    private JobDispatcher dispatcher;
    @Mock
    private JobAlarmService alarmService;
    @Mock
    private TransactionTemplate transactionTemplate;

    private CudxJobSchedulerProperties properties;
    private JobSchedulerEngine engine;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, JobInfoEntity.class);
        TableInfoHelper.initTableInfo(assistant, JobLogEntity.class);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new CudxJobSchedulerProperties();
        properties.setEnabled(true);
        properties.setPreReadSeconds(5);
        properties.setMaxIdleSleepSeconds(30);
        properties.setBatchSize(20);
        properties.setTimeoutCheckSeconds(10);

        lenient().when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });
        engine = new JobSchedulerEngine(
                properties, jobInfoMapper, jobLogMapper, timeCalculator, dispatcher, alarmService, transactionTemplate);
    }

    @Test
    @DisplayName("自适应休眠算法覆盖有任务、无任务、临近到期与上限夹紧分支")
    void computeNextScanDelayMs_coversAllBranches() {
        assertEquals(1000L, JobSchedulerEngine.computeNextScanDelayMs(true, 100L, 5, 30));
        assertEquals(30000L, JobSchedulerEngine.computeNextScanDelayMs(false, null, 5, 30));
        assertEquals(1000L, JobSchedulerEngine.computeNextScanDelayMs(false, 6L, 5, 30));
        assertEquals(15000L, JobSchedulerEngine.computeNextScanDelayMs(false, 20L, 5, 30));
        assertEquals(30000L, JobSchedulerEngine.computeNextScanDelayMs(false, 120L, 5, 30));
    }

    @Test
    @DisplayName("预读扫描支持 CRON、ONCE、Misfire FIRE_ONCE_NOW 与 DO_NOTHING 策略")
    void scanAndScheduleOnce_claimsDueJobsAndHandlesMisfireAndOnce() {
        OffsetDateTime now = OffsetDateTime.now();

        JobInfoEntity cronJob = new JobInfoEntity();
        cronJob.setId(UUID.randomUUID());
        cronJob.setJobCode("cron-1");
        cronJob.setScheduleType(JobScheduleType.CRON.name());
        cronJob.setScheduleConf("0 */5 * * * ?");
        cronJob.setNextTriggerTime(now.plusSeconds(1));

        JobInfoEntity onceJob = new JobInfoEntity();
        onceJob.setId(UUID.randomUUID());
        onceJob.setJobCode("once-1");
        onceJob.setScheduleType(JobScheduleType.ONCE.name());
        onceJob.setNextTriggerTime(now);

        JobInfoEntity misfireSkip = new JobInfoEntity();
        misfireSkip.setId(UUID.randomUUID());
        misfireSkip.setJobCode("misfire-skip");
        misfireSkip.setScheduleType(JobScheduleType.CRON.name());
        misfireSkip.setMisfireStrategy("IGNORE");
        misfireSkip.setNextTriggerTime(now.minusMinutes(2));

        JobInfoEntity misfireFire = new JobInfoEntity();
        misfireFire.setId(UUID.randomUUID());
        misfireFire.setJobCode("misfire-fire");
        misfireFire.setScheduleType(JobScheduleType.FIX_RATE.name());
        misfireFire.setMisfireStrategy(JobMisfireStrategy.FIRE_ONCE_NOW.name());
        misfireFire.setNextTriggerTime(now.minusMinutes(3));

        when(jobInfoMapper.lockDueJobs(anyInt(), anyInt()))
                .thenReturn(List.of(cronJob, onceJob, misfireSkip, misfireFire))
                .thenReturn(List.of());
        when(jobInfoMapper.selectDbNow()).thenReturn(now);
        when(timeCalculator.computeNext(any(), any(), any())).thenReturn(now.plusMinutes(5)).thenReturn(null);

        // 启动并在停止前直接触发一次扫描与重试
        ReflectionTestUtils.setField(engine, "running", new java.util.concurrent.atomic.AtomicBoolean(true));
        ReflectionTestUtils.invokeMethod(engine, "scanAndScheduleOnce");
        assertEquals(JobStatusConstants.STATUS_STOPPED, onceJob.getStatus());
        verify(jobInfoMapper, atLeastOnce()).update(any());

        // 空队列分支
        when(jobInfoMapper.selectSecondsUntilNextTrigger()).thenReturn(20L);
        ReflectionTestUtils.invokeMethod(engine, "scanAndScheduleOnce");

        // 延迟重试与启停生命周期
        cronJob.setScheduleVersion(0);
        engine.scheduleRetry(cronJob, 1L, new JobLogEntity());
        verify(jobInfoMapper, atLeastOnce()).insertPlan(any());
        engine.wakeUp();
        engine.stop();

        // 禁用配置直接返回
        properties.setEnabled(false);
        engine.start();
    }

    @Test
    @DisplayName("超时巡检 CAS 更新 TIMEOUT 状态并在事务外触发告警")
    void scanTimedOutLogs_marksTimeoutAndSendsAlarm() {
        OffsetDateTime now = OffsetDateTime.now();
        UUID jobId = UUID.randomUUID();
        JobLogEntity timedOut = new JobLogEntity();
        timedOut.setId(UUID.randomUUID());
        timedOut.setJobId(jobId);
        timedOut.setTriggerTime(now.minusSeconds(60));
        timedOut.setHandleStartTime(now.minusSeconds(40));

        JobInfoEntity job = new JobInfoEntity();
        job.setId(jobId);
        job.setJobCode("slow-job");

        when(jobLogMapper.lockTimedOutLogs()).thenReturn(List.of(timedOut));
        when(jobInfoMapper.selectDbNow()).thenReturn(now);
        when(jobLogMapper.update(any())).thenReturn(1);
        when(jobInfoMapper.selectById(jobId)).thenReturn(job);

        ReflectionTestUtils.setField(engine, "running", new java.util.concurrent.atomic.AtomicBoolean(true));
        ReflectionTestUtils.invokeMethod(engine, "scanTimedOutLogs");

        assertEquals(JobHandleStatus.TIMEOUT.name(), timedOut.getHandleStatus());
        assertEquals(40000L, timedOut.getDurationMs());
        verify(alarmService).sendFailureAlarm(any(), any(), any());
        engine.stop();
    }

    @Test
    void wakeUpDuringScanOverridesIdleSleep() {
        when(jobInfoMapper.lockDueJobs(anyInt(), anyInt())).thenReturn(List.of());
        when(jobInfoMapper.selectSecondsUntilNextTrigger()).thenAnswer(inv -> {
            engine.wakeUp();
            return 60L;
        }).thenReturn(60L);
        ReflectionTestUtils.setField(engine, "running", new java.util.concurrent.atomic.AtomicBoolean(true));
        try {
            ReflectionTestUtils.invokeMethod(engine, "scanAndScheduleOnce");
            verify(jobInfoMapper, org.mockito.Mockito.timeout(2000).atLeast(2)).lockDueJobs(anyInt(), anyInt());
        } finally {
            engine.stop();
        }
    }

    @Test
    void retryRechecksVersionAndPreservesFailedShard() {
        JobInfoEntity job = new JobInfoEntity();
        job.setId(UUID.randomUUID());
        job.setScheduleVersion(1);
        JobInfoEntity changed = new JobInfoEntity();
        changed.setScheduleVersion(2);
        JobLogEntity previous = new JobLogEntity();
        previous.setId(UUID.randomUUID());
        previous.setJobId(job.getId());
        previous.setScheduleVersion(1);
        previous.setRetryAttempt(1);
        previous.setHandleStatus(JobHandleStatus.FAILED.name());
        var plan = new com.cudx.cloud.job.dto.JobPlan(UUID.randomUUID(), job.getTenantId(), job.getId(),
                1, "BEAN", OffsetDateTime.now(), previous.getId());
        when(jobInfoMapper.consumePlan(plan)).thenReturn(1);
        when(jobLogMapper.selectById(previous.getId())).thenReturn(previous);
        previous.setJobParam("原始参数");
        previous.setShardIndex(1);
        previous.setShardTotal(3);
        when(jobInfoMapper.lockByIdForUpdate(job.getId())).thenReturn(job, changed, null);
        try {
            JobLogEntity retry = engine.claimDispatchInTx(plan).log();
            assertEquals(1, retry.getShardIndex());
            assertEquals(3, retry.getShardTotal());
            assertEquals(2, retry.getRetryAttempt());
            assertEquals(job.getScheduleVersion(), retry.getScheduleVersion());
            assertEquals("原始参数", retry.getJobParam());
            org.junit.jupiter.api.Assertions.assertNull(engine.claimDispatchInTx(plan));
            org.junit.jupiter.api.Assertions.assertNull(engine.claimDispatchInTx(plan));
            verify(jobLogMapper).insert(retry);
        } finally {
            engine.stop();
        }
    }

    /** 同步请求占满线程时普通任务及重试仍能派发。 */
    @Test
    void isolatesHttpAndRetryWorkers() throws Exception {
        var release = new java.util.concurrent.CompletableFuture<Void>();
        var started = new java.util.concurrent.CountDownLatch(properties.getHttpConcurrency());
        var other = new java.util.concurrent.CountDownLatch(2);
        JobInfoEntity job = new JobInfoEntity();
        job.setExecutorType("HTTP");
        try {
            for (int i = 0; i < properties.getHttpConcurrency(); i++) {
                engine.enqueue(job.getExecutorType(), false, () -> {
                    started.countDown();
                    release.join();
                });
            }
            assertEquals(true, started.await(3, TimeUnit.SECONDS));
            engine.enqueue(job.getExecutorType(), true, other::countDown);
            engine.enqueue("BEAN", false, other::countDown);
            assertEquals(true, other.await(3, TimeUnit.SECONDS));
        } finally {
            release.complete(null);
            engine.stop();
        }
    }

    /** 终态记录仍要收敛投递状态，但只为等待中的任务发送滞留告警。 */
    @Test
    void shouldSkipTerminalDispatchAlarms() {
        JobLogEntity waiting = new JobLogEntity();
        waiting.setHandleStatus(JobHandleStatus.WAITING.name());
        JobLogEntity killed = new JobLogEntity();
        killed.setHandleStatus(JobHandleStatus.KILLED.name());
        JobLogEntity timeout = new JobLogEntity();
        timeout.setHandleStatus(JobHandleStatus.TIMEOUT.name());
        when(jobLogMapper.lockStaleDispatchingLogs(anyInt())).thenReturn(List.of(waiting, killed, timeout));
        when(jobLogMapper.update(any())).thenReturn(1);

        engine.reconcileStaleDispatchingLogs();

        verify(alarmService).sendFailureAlarm(any(), org.mockito.ArgumentMatchers.same(waiting), any());
        org.mockito.Mockito.verifyNoMoreInteractions(alarmService);
        verify(jobLogMapper, org.mockito.Mockito.times(3)).update(any());
    }

    /** 重复启动不能重复注册巡检与恢复任务，关闭后也不能重新提交。 */
    @Test
    void shouldRegisterBackgroundLoopsOnlyOnce() {
        var loop = (ScheduledThreadPoolExecutor)
                ReflectionTestUtils.getField(engine, "loopExecutor");
        try {
            engine.start();
            engine.start();
            // 只统计长期等待的巡检任务，排除立即运行的恢复任务和首次预读。
            assertEquals(1L, loop.getQueue().stream()
                    .filter(task -> task instanceof ScheduledFuture<?> future
                            && future.getDelay(TimeUnit.SECONDS) > 5).count());
        } finally {
            engine.stop();
        }
        engine.start();
        engine.wakeUp();
        assertTrue(loop.isTerminated());
    }
}
