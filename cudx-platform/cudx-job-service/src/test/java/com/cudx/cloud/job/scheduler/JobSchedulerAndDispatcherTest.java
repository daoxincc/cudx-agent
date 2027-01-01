package com.cudx.cloud.job.scheduler;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.job.config.CudxJobExecutorProperties;
import com.cudx.cloud.api.job.config.CudxJobExecutorMetadataPostProcessor;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.enums.JobTriggerType;
import com.cudx.cloud.job.constant.JobStatusConstants;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobLogMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import com.cudx.cloud.job.dto.JobPlan;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link JobSchedulerEngine} 与 {@link JobDispatcher} 行锁裁决、日志复用与防重切换测试（覆盖 JOB-01）。
 */
@ExtendWith(MockitoExtension.class)
class JobSchedulerAndDispatcherTest {

    @Mock
    private DiscoveryClient discoveryClient;
    @Mock
    private JobLogMapper jobLogMapper;
    @Mock
    private JobInfoMapper jobInfoMapper;
    @Mock
    private JobAlarmService alarmService;
    @Mock
    private ScheduleTimeCalculator timeCalculator;
    @Mock
    private TransactionTemplate transactionTemplate;

    @BeforeAll
    static void initMybatisLambdaCache() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), JobLogEntity.class);
    }

    @Test
    void shouldDistinguishConnectFailureFromReadTimeout() {
        assertTrue(JobDispatcher.isDefinitelyNotDelivered(new RuntimeException(new ConnectException("refused"))));
        assertFalse(JobDispatcher.isDefinitelyNotDelivered(new RuntimeException(new SocketTimeoutException("Read timed out"))));
    }

    @Test
    void shouldRejectStalePlannedTriggerWhenScheduleVersionChangedAfterPauseAndResume() {
        CudxJobSchedulerProperties props = new CudxJobSchedulerProperties();
        CudxJobExecutorProperties execProps = new CudxJobExecutorProperties();
        JobDispatcher dispatcher = new JobDispatcher(discoveryClient, jobLogMapper, execProps, alarmService);
        JobSchedulerEngine engine = new JobSchedulerEngine(
                props, jobInfoMapper, jobLogMapper, timeCalculator, dispatcher, alarmService, transactionTemplate);

        UUID jobId = UUID.randomUUID();
        JobInfoEntity snapshot = sampleJob(jobId, "ROUND_ROBIN", 0);
        JobInfoEntity resumedLater = sampleJob(jobId, "ROUND_ROBIN", 1); // 暂停后又恢复：状态仍 RUNNING，但版本号已递增

        when(jobInfoMapper.lockByIdForUpdate(jobId)).thenReturn(resumedLater);

        JobPlan planned = new JobPlan(UUID.randomUUID(), snapshot.getTenantId(), jobId, 0,
                snapshot.getExecutorType(), OffsetDateTime.now(), null);
        when(jobInfoMapper.consumePlan(planned)).thenReturn(1);
        JobSchedulerEngine.ClaimedDispatch claimed = engine.claimDispatchInTx(planned);
        assertNull(claimed, "暂停后又恢复导致 scheduleVersion 递增，旧预读计划必须被拦截");
        verify(jobLogMapper, never()).insert(any(JobLogEntity.class));
    }

    @Test
    void shouldReuseClaimedLogAndPreserveBroadcastShards() throws Exception {
        AtomicInteger hits = new AtomicInteger(0);
        AtomicReference<String> deliveredTenant = new AtomicReference<>();
        ObjectMapper json = new ObjectMapper();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/job-executor/run", ex -> {
            deliveredTenant.set(json.readTree(ex.getRequestBody()).path("tenantId").asString());
            hits.incrementAndGet();
            byte[] resp = "{\"code\":0,\"data\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            var metadata = Map.of(CudxJobExecutorMetadataPostProcessor.EXECUTOR_METADATA_KEY, "true");
            ServiceInstance inst1 = new DefaultServiceInstance("i1", "svc", "127.0.0.1", port, false, metadata);
            ServiceInstance inst2 = new DefaultServiceInstance("i2", "svc", "127.0.0.1", port, false, metadata);

            CudxJobExecutorProperties execProps = new CudxJobExecutorProperties();
            execProps.setAccessToken("tok");
            JobDispatcher dispatcher = new JobDispatcher(discoveryClient, jobLogMapper, execProps, alarmService);

            when(jobLogMapper.update(any(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class))).thenReturn(1);
            // 1. 单实例复用已认领日志，不再 insert 第二条
            JobInfoEntity singleJob = sampleJob(UUID.randomUUID(), "FIRST", 0);
            singleJob.setTenantId("audit-tenant");
            when(discoveryClient.getInstances("svc")).thenReturn(List.of(inst1));
            JobLogEntity claimedLog = new JobLogEntity();
            claimedLog.setId(UUID.randomUUID());
            claimedLog.setTraceId("t1");
            claimedLog.setTriggerStatus("DISPATCHING");

            UUID returnedId = dispatcher.dispatch(new JobDispatcher.DispatchCommand(
                    singleJob, JobTriggerType.CRON, null, null, 0, claimedLog));
            assertEquals(claimedLog.getId(), returnedId);
            verify(jobLogMapper, never()).insert(any(JobLogEntity.class));
            assertEquals(1, hits.get());
            assertEquals("audit-tenant", deliveredTenant.get());

            // 2. SHARDING_BROADCAST 保留每个分片独立执行语义（第 0 片复用，第 1 片新建）
            JobInfoEntity broadcastJob = sampleJob(UUID.randomUUID(), "SHARDING_BROADCAST", 0);
            when(discoveryClient.getInstances("svc")).thenReturn(List.of(inst1, inst2));
            UUID firstShardId = dispatcher.dispatch(new JobDispatcher.DispatchCommand(
                    broadcastJob, JobTriggerType.CRON, null, null, 0, claimedLog));
            assertNotNull(firstShardId);
            verify(jobLogMapper, times(1)).insert(any(JobLogEntity.class));
            assertEquals(3, hits.get(), "广播 2 分片应分别投递 2 次");

            JobLogEntity retry = new JobLogEntity();
            retry.setId(UUID.randomUUID());
            retry.setShardIndex(1);
            retry.setShardTotal(2);
            retry.setTraceId("retry");
            dispatcher.dispatch(new JobDispatcher.DispatchCommand(
                    broadcastJob, JobTriggerType.RETRY, null, null, 1, retry));
            assertEquals(4, hits.get(), "只重试失败分片");
            assertEquals(broadcastJob.getTenantId(), deliveredTenant.get());
            assertEquals(1, retry.getShardIndex());
            assertEquals(2, retry.getShardTotal());
        } finally {
            server.stop(0);
        }
    }

    private JobInfoEntity sampleJob(UUID id, String routeStrategy, int scheduleVersion) {
        JobInfoEntity job = new JobInfoEntity();
        job.setId(id);
        job.setTenantId("default");
        job.setJobCode("job-test");
        job.setJobName("测试任务");
        job.setExecutorType("BEAN");
        job.setServiceName("svc");
        job.setHandlerName("demoHandler");
        job.setJobParam("{}");
        job.setScheduleType("CRON");
        job.setScheduleConf("0/10 * * * * ?");
        job.setRouteStrategy(routeStrategy);
        job.setBlockStrategy("DISCARD_LATER");
        job.setStatus(JobStatusConstants.STATUS_RUNNING);
        job.setScheduleVersion(scheduleVersion);
        job.setTimeoutSeconds(30);
        return job;
    }
}
