package com.cudx.cloud.job.scheduler;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.job.config.CudxJobExecutorMetadataPostProcessor;
import com.cudx.cloud.api.job.config.CudxJobExecutorProperties;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.enums.JobTriggerType;
import com.cudx.cloud.job.enums.JobRouteStrategy;
import com.cudx.cloud.job.dto.ExecutorServiceVO;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.mapper.JobLogMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link JobDispatcher} 执行器路由、远程派发、HTTP 调度与服务发现单元测试。
 */
@ExtendWith(MockitoExtension.class)
class JobDispatcherTest {

    @Mock
    private DiscoveryClient discoveryClient;

    @Mock
    private JobLogMapper jobLogMapper;

    @Mock
    private JobAlarmService alarmService;

    private HttpServer mockServer;
    private int serverPort;
    private JobDispatcher dispatcher;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), JobLogEntity.class);
    }

    @BeforeEach
    void setUp() throws IOException {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverPort = mockServer.getAddress().getPort();
        mockServer.start();

        CudxJobExecutorProperties props = new CudxJobExecutorProperties();
        props.setAccessToken("test-job-token");
        org.mockito.Mockito.lenient().when(jobLogMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(1);
        dispatcher = new JobDispatcher(discoveryClient, jobLogMapper, props, alarmService);
    }

    @AfterEach
    void tearDown() {
        if (dispatcher != null) {
            dispatcher.closeTaskClient();
        }
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    @Test
    void dispatchBeanJob_recordsFailureAndAlarmsWhenNoHealthyInstance() {
        JobInfoEntity job = beanJob("ROUND_ROBIN");
        when(discoveryClient.getInstances("cudx-worker")).thenReturn(List.of());

        UUID logId = dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.CRON, null, null, 0));

        assertNotNull(logId);
        ArgumentCaptor<JobLogEntity> captor = ArgumentCaptor.forClass(JobLogEntity.class);
        verify(jobLogMapper).insert(captor.capture());
        assertEquals("FAILED", captor.getValue().getTriggerStatus());
        verify(alarmService).sendFailureAlarm(eq(job), eq(captor.getValue()), contains("未发现服务"));
    }

    @Test
    void dispatchBeanJob_supportsRoundRobinShardingAndFailover() {
        AtomicInteger runCalls = new AtomicInteger();
        mockServer.createContext("/api/v1/job-executor/run", exchange -> {
            int n = runCalls.incrementAndGet();
            byte[] body = "{\"code\":0,\"message\":\"ok\",\"data\":\"accepted\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });

        ServiceInstance healthy = instance("i1", "127.0.0.1", serverPort, true);
        ServiceInstance broken = instance("i2", "127.0.0.1", 1, true);

        // ROUND_ROBIN + FIRST + RANDOM
        when(discoveryClient.getInstances("cudx-worker")).thenReturn(List.of(healthy, healthy, instance("plain", "127.0.0.1", serverPort, false)));
        assertNotNull(dispatcher.dispatch(new JobDispatcher.DispatchCommand(beanJob("ROUND_ROBIN"), JobTriggerType.CRON, null, null, 0)));
        assertNotNull(dispatcher.dispatch(new JobDispatcher.DispatchCommand(beanJob("FIRST"), JobTriggerType.CRON, null, null, 0)));
        assertNotNull(dispatcher.dispatch(new JobDispatcher.DispatchCommand(beanJob("RANDOM"), JobTriggerType.CRON, null, null, 0)));
        assertEquals(3, runCalls.get());

        // SHARDING_BROADCAST：向 2 个实例分别下发
        assertNotNull(dispatcher.dispatch(new JobDispatcher.DispatchCommand(beanJob("SHARDING_BROADCAST"), JobTriggerType.CRON, null, null, 0)));
        assertEquals(5, runCalls.get());

        // FAILOVER：首节点不可达自动切换至健康节点成功
        when(discoveryClient.getInstances("cudx-worker")).thenReturn(List.of(broken, healthy));
        assertNotNull(dispatcher.dispatch(new JobDispatcher.DispatchCommand(beanJob("FAILOVER"), JobTriggerType.CRON, null, null, 0)));
        assertEquals(6, runCalls.get());

        // FAILOVER 全节点失败触发告警
        when(discoveryClient.getInstances("cudx-worker")).thenReturn(List.of(broken));
        JobInfoEntity failJob = beanJob("FAILOVER");
        assertNotNull(dispatcher.dispatch(new JobDispatcher.DispatchCommand(failJob, JobTriggerType.CRON, null, null, 0)));
        verify(alarmService).sendFailureAlarm(eq(failJob), any(JobLogEntity.class), contains("FAILOVER 遍历全部"));
    }

    @Test
    void dispatchHttpJob_handlesSuccessTruncationAndFailure() {
        String longResp = "中\0" + "A".repeat(3997) + "😀尾部";
        mockServer.createContext("/hook/ok", exchange -> {
            byte[] body = longResp.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        mockServer.createContext("/hook/err", exchange -> {
            byte[] body = "server error".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });

        JobInfoEntity okJob = httpJob("http://127.0.0.1:" + serverPort + "/hook/ok");
        okJob.setScheduleVersion(3);
        assertNotNull(dispatcher.dispatch(new JobDispatcher.DispatchCommand(okJob, JobTriggerType.MANUAL, "{\"x\":1}", null, 0)));
        ArgumentCaptor<JobLogEntity> okCaptor = ArgumentCaptor.forClass(JobLogEntity.class);
        verify(jobLogMapper).insert(okCaptor.capture());
        assertEquals(3, okCaptor.getValue().getScheduleVersion());
        ArgumentCaptor<LambdaUpdateWrapper> updates = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(jobLogMapper, times(2)).update(updates.capture());
        assertTrue(updates.getValue().getSqlSegment().contains("handle_status"));
        assertTrue(updates.getValue().getSqlSet().contains("handle_end_time"));
        assertEquals("SUCCESS", okCaptor.getValue().getHandleStatus());
        assertEquals("中�" + "A".repeat(3997) + "... [响应已截断]", okCaptor.getValue().getHandleMsg());

        JobInfoEntity errJob = httpJob("http://127.0.0.1:" + serverPort + "/hook/err");
        errJob.setRetryCount(1);
        assertNotNull(dispatcher.dispatch(new JobDispatcher.DispatchCommand(errJob, JobTriggerType.MANUAL, null, null, 0)));
        verify(alarmService).sendFailureAlarm(eq(errJob), any(JobLogEntity.class), contains("HTTP 任务调用失败"));
        verify(jobLogMapper, times(0)).retryUndelivered(any(), any(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void killRemote_handlesInvalidAddressAndRemoteResponse() {
        assertFalse(dispatcher.killRemote(null));
        JobLogEntity noAddr = new JobLogEntity();
        noAddr.setExecutorAddress("ftp://invalid");
        assertFalse(dispatcher.killRemote(noAddr));

        AtomicInteger httpStatus = new AtomicInteger(200);
        AtomicInteger responseCode = new AtomicInteger();
        mockServer.createContext("/api/v1/job-executor/kill", exchange -> {
            byte[] body = "{\"code\":%d,\"message\":\"ok\",\"data\":true}".formatted(responseCode.get()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(httpStatus.get(), body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });

        JobLogEntity valid = new JobLogEntity();
        valid.setId(UUID.randomUUID());
        valid.setJobId(UUID.randomUUID());
        valid.setExecutorAddress("http://127.0.0.1:" + serverPort);
        assertTrue(dispatcher.killRemote(valid));
        httpStatus.set(302);
        assertFalse(dispatcher.killRemote(valid));
        httpStatus.set(200);
        // 即使响应数据为真，业务失败也不能作为终止确认。
        responseCode.set(403);
        assertFalse(dispatcher.killRemote(valid));

        JobLogEntity unreachable = new JobLogEntity();
        unreachable.setId(UUID.randomUUID());
        unreachable.setJobId(UUID.randomUUID());
        unreachable.setExecutorAddress("http://127.0.0.1:1");
        assertFalse(dispatcher.killRemote(unreachable));
    }

    @Test
    void discoverExecutors_filtersGatewayAndNonExecutorsAndFetchesHandlers() {
        AtomicInteger responseCode = new AtomicInteger();
        mockServer.createContext("/api/v1/job-executor/handlers", exchange -> {
            byte[] body = ("{\"code\":%d,\"message\":\"ok\",\"data\":[{\"handlerName\":\"demoJob\","
                    + "\"description\":\"演示任务\",\"beanClass\":\"DemoBean\",\"methodName\":\"run\"}]}")
                    .formatted(responseCode.get()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });

        when(discoveryClient.getServices()).thenReturn(List.of("cudx-gateway", "cudx-plain", "cudx-worker"));
        when(discoveryClient.getInstances("cudx-plain")).thenReturn(List.of(instance("p1", "127.0.0.1", serverPort, false)));
        when(discoveryClient.getInstances("cudx-worker")).thenReturn(List.of(instance("w1", "127.0.0.1", serverPort, true)));

        List<ExecutorServiceVO> executors = dispatcher.discoverExecutors();

        assertEquals(1, executors.size());
        assertEquals("cudx-worker", executors.get(0).serviceName());
        assertEquals(1, executors.get(0).instanceCount());
        assertEquals(1, executors.get(0).handlers().size());
        assertEquals("demoJob", executors.get(0).handlers().get(0).handlerName());
        // 业务失败时不能使用随响应附带的处理器清单。
        when(discoveryClient.getInstances("cudx-worker")).thenReturn(List.of(
                instance("offline", "127.0.0.1", 1, true),
                instance("w1", "127.0.0.1", serverPort, true)));
        assertEquals(1, dispatcher.discoverExecutors().getFirst().handlers().size());
        when(discoveryClient.getInstances("cudx-plain")).thenThrow(new IllegalStateException("实例列表不可用"));
        assertEquals(1, dispatcher.discoverExecutors().getFirst().handlers().size());
        responseCode.set(403);
        assertTrue(dispatcher.discoverExecutors().getFirst().handlers().isEmpty());
        verify(jobLogMapper, times(0)).update(any(LambdaUpdateWrapper.class));
    }

    private JobInfoEntity beanJob(String routeStrategy) {
        JobInfoEntity job = new JobInfoEntity();
        job.setId(UUID.randomUUID());
        job.setTenantId("default");
        job.setJobCode("worker-job");
        job.setJobName("工作任务");
        job.setExecutorType("BEAN");
        job.setServiceName("cudx-worker");
        job.setHandlerName("demoJob");
        job.setRouteStrategy(routeStrategy);
        job.setBlockStrategy("DISCARD_LATER");
        job.setTimeoutSeconds(10);
        return job;
    }

    private JobInfoEntity httpJob(String url) {
        JobInfoEntity job = new JobInfoEntity();
        job.setId(UUID.randomUUID());
        job.setTenantId("default");
        job.setJobCode("http-job");
        job.setJobName("HTTP回调任务");
        job.setExecutorType("HTTP");
        job.setHandlerName(url);
        return job;
    }

    private ServiceInstance instance(String id, String host, int port, boolean executor) {
        Map<String, String> meta = executor
                ? Map.of(CudxJobExecutorMetadataPostProcessor.EXECUTOR_METADATA_KEY, "true")
                : Map.of();
        return new DefaultServiceInstance(id, "cudx-worker", host, port, false, meta);
    }

    @Test
    void completedHttpRequestOnlyUpdatesReceiptWhenAlreadyKilled() {
        when(jobLogMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(1, 0, 1);
        JobInfoEntity job = httpJob("http://127.0.0.1:" + serverPort + "/missing");
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.MANUAL, null, null, 0));
        ArgumentCaptor<LambdaUpdateWrapper> updates = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(jobLogMapper, times(3)).update(updates.capture());
        // 终止可能发生在响应返回之前，发起请求时必须已持久化开始时间。
        assertTrue(updates.getAllValues().getFirst().getSqlSet().contains("handle_start_time"));
        assertTrue(updates.getValue().getSqlSet().contains("trigger_status"));
        assertFalse(updates.getValue().getSqlSet().contains("handle_status"));
        org.mockito.Mockito.verifyNoInteractions(alarmService);
    }

    /** 日志在认领后被终止时，普通派发和故障转移均不得再发起请求。 */
    @Test
    void shouldSkipDeliveryWhenClaimIsNoLongerWaiting() {
        AtomicInteger hits = new AtomicInteger();
        mockServer.createContext("/api/v1/job-executor/run", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        when(discoveryClient.getInstances("cudx-worker"))
                .thenReturn(List.of(instance("worker", "127.0.0.1", serverPort, true)));
        when(jobLogMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(0);
        for (String strategy : List.of("FIRST", "FAILOVER")) {
            JobLogEntity claimed = new JobLogEntity();
            claimed.setId(UUID.randomUUID());
            claimed.setTraceId("stopped");
            dispatcher.dispatch(new JobDispatcher.DispatchCommand(
                    beanJob(strategy), JobTriggerType.CRON, null, null, 0, claimed));
        }
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(
                beanJob("FIRST"), JobTriggerType.MANUAL, null, null, 0));
        JobInfoEntity http = httpJob("http://127.0.0.1:" + serverPort + "/api/v1/job-executor/run");
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(http, JobTriggerType.MANUAL, null, null, 0));
        assertEquals(0, hits.get());
        org.mockito.Mockito.verifyNoInteractions(alarmService);
    }

    /** 重定向未完成目标请求，不能计为成功。 */
    @Test
    void shouldRejectHttpRedirect() {
        mockServer.createContext("/redirect", exchange -> {
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        JobInfoEntity job = httpJob("http://127.0.0.1:" + serverPort + "/redirect");
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.MANUAL, null, null, 0));
        verify(alarmService).sendFailureAlarm(eq(job), any(JobLogEntity.class), contains("302"));
    }

    /** 保留调用方已经编码的查询参数。 */
    @Test
    void shouldPreserveEncodedQuery() {
        mockServer.createContext("/encoded", exchange -> {
            boolean matched = "key=a%2Fb%20c".equals(exchange.getRequestURI().getRawQuery());
            exchange.sendResponseHeaders(matched ? 204 : 400, -1);
            exchange.close();
        });
        JobInfoEntity job = httpJob("http://127.0.0.1:" + serverPort + "/encoded?key=a%2Fb%20c");
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.MANUAL, null, null, 0));
        ArgumentCaptor<JobLogEntity> logs = ArgumentCaptor.forClass(JobLogEntity.class);
        verify(jobLogMapper).insert(logs.capture());
        assertEquals("HTTP 204", logs.getValue().getHandleMsg());
    }

    /** 连接建立前失败时可安全创建重试计划。 */
    @Test
    void shouldRetryHttpConnectionRefusal() {
        JobInfoEntity job = httpJob("http://127.0.0.1:" + serverPort + "/closed");
        mockServer.stop(0);
        job.setRetryCount(1);
        job.setScheduleVersion(0);
        when(jobLogMapper.retryUndelivered(any(), any(), eq(5L))).thenReturn(1);
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.MANUAL, null, null, 0));
        verify(jobLogMapper).retryUndelivered(any(), any(), eq(5L));
        org.mockito.Mockito.verifyNoInteractions(alarmService);
    }

    /** 远端错误正文及节点地址不得进入用户告警。 */
    @Test
    void shouldHideRemoteErrorDetails() {
        mockServer.createContext("/api/v1/job-executor/run", exchange -> {
            byte[] body = "private-data".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        when(discoveryClient.getInstances("cudx-worker"))
                .thenReturn(List.of(instance("worker", "127.0.0.1", serverPort, true)));
        JobInfoEntity job = beanJob("FIRST");
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.MANUAL, null, null, 0));
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(alarmService).sendFailureAlarm(eq(job), any(), reason.capture());
        assertFalse(reason.getValue().contains("127.0.0.1"));
        assertFalse(reason.getValue().contains("private-data"));
    }

    /** 人工终止先完成时，异常回执只能更新投递信息。 */
    @Test
    void shouldNotAlarmForUnknownReceiptAfterKill() {
        when(discoveryClient.getInstances("cudx-worker"))
                .thenReturn(List.of(instance("worker", "127.0.0.1", serverPort, true)));
        when(jobLogMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(1, 0, 1);
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(beanJob("FIRST"), JobTriggerType.MANUAL, null, null, 0));
        ArgumentCaptor<LambdaUpdateWrapper> updates = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(jobLogMapper, times(3)).update(updates.capture());
        assertTrue(updates.getAllValues().get(1).getSqlSegment().contains("handle_status"));
        assertFalse(updates.getValue().getSqlSet().contains("handle_status"));
        org.mockito.Mockito.verifyNoInteractions(alarmService);
    }

    /** 读取处理器列表时禁止自动跟随重定向。 */
    @Test
    void shouldNotFollowHandlerRedirect() {
        AtomicInteger hits = new AtomicInteger();
        mockServer.createContext("/api/v1/job-executor/handlers", exchange -> {
            exchange.getResponseHeaders().add("Location", "/other");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        mockServer.createContext("/other", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        when(discoveryClient.getServices()).thenReturn(List.of("cudx-worker"));
        when(discoveryClient.getInstances("cudx-worker"))
                .thenReturn(List.of(instance("worker", "127.0.0.1", serverPort, true)));
        assertTrue(dispatcher.discoverExecutors().getFirst().handlers().isEmpty());
        assertEquals(0, hits.get());
    }

    /** 同步 HTTP 任务应采用任务配置的等待时间。 */
    @Test
    void shouldHonorHttpTimeout() {
        mockServer.createContext("/slow", exchange -> {
            try (exchange) {
                java.util.concurrent.locks.LockSupport.parkNanos(java.time.Duration.ofSeconds(2).toNanos());
                exchange.sendResponseHeaders(204, -1);
            }
        });
        JobInfoEntity job = httpJob("http://127.0.0.1:" + serverPort + "/slow");
        job.setTimeoutSeconds(1);
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.MANUAL, null, null, 0));
        ArgumentCaptor<JobLogEntity> logs = ArgumentCaptor.forClass(JobLogEntity.class);
        verify(jobLogMapper).insert(logs.capture());
        assertEquals("TIMEOUT", logs.getValue().getHandleStatus());
        verify(alarmService).sendFailureAlarm(eq(job), any(), contains("超时"));
    }

    /** 轮询状态应保留活跃任务，并回收已长期不用的任务。 */
    @Test
    void shouldEvictIdleRoundRobinCounters() {
        List<ServiceInstance> nodes = List.of(instance("a", "localhost", 8001, true),
                instance("b", "localhost", 8002, true));
        UUID idle = new UUID(0, 2);
        UUID active = new UUID(0, 4);
        assertEquals(nodes.getFirst(), route(idle, nodes));
        for (int i = 0; i < 5000; i++) {
            route(UUID.randomUUID(), nodes);
            assertEquals(nodes.get(i % nodes.size()), route(active, nodes));
        }
        assertEquals(nodes.getFirst(), route(idle, nodes));
    }

    /**
     * 不发起网络请求，仅验证节点选择。
     *
     * @param id 任务编号
     * @param nodes 执行节点
     * @return 命中的节点
     */
    private ServiceInstance route(UUID id, List<ServiceInstance> nodes) {
        return ReflectionTestUtils.invokeMethod(dispatcher, "selectSingleInstance", id, nodes,
                JobRouteStrategy.ROUND_ROBIN);
    }

    /** 连续收到小块数据不能无限延长整个 HTTP 任务的执行窗口。 */
    @Test
    void shouldLimitTotalHttpResponseTime() {
        mockServer.createContext("/slow-stream", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                for (int i = 0; i < 25; i++) {
                    exchange.getResponseBody().write('a');
                    exchange.getResponseBody().flush();
                    java.util.concurrent.locks.LockSupport.parkNanos(java.time.Duration.ofMillis(200).toNanos());
                }
            }
        });
        JobInfoEntity job = httpJob("http://127.0.0.1:" + serverPort + "/slow-stream");
        job.setTimeoutSeconds(1);
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.MANUAL, null, null, 0));
        ArgumentCaptor<JobLogEntity> logs = ArgumentCaptor.forClass(JobLogEntity.class);
        verify(jobLogMapper).insert(logs.capture());
        assertEquals("TIMEOUT", logs.getValue().getHandleStatus());
        assertEquals("UNKNOWN", logs.getValue().getTriggerStatus());
        assertTrue(logs.getValue().getDurationMs() < 4000, "应在五秒响应结束前释放派发线程");
        verify(alarmService).sendFailureAlarm(eq(job), any(), contains("超时"));
    }

    /** 目标已成功处理请求时，错误的响应字符集不应导致任务失败。 */
    @Test
    void shouldKeepSuccessForUnsupportedResponseCharset() {
        mockServer.createContext("/charset", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=unknown-encoding");
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        JobInfoEntity job = httpJob("http://127.0.0.1:" + serverPort + "/charset");
        dispatcher.dispatch(new JobDispatcher.DispatchCommand(job, JobTriggerType.MANUAL, null, null, 0));
        ArgumentCaptor<JobLogEntity> logs = ArgumentCaptor.forClass(JobLogEntity.class);
        verify(jobLogMapper).insert(logs.capture());
        assertEquals(JobHandleStatus.SUCCESS.name(), logs.getValue().getHandleStatus());
        assertEquals("HTTP 200", logs.getValue().getHandleMsg());
        org.mockito.Mockito.verifyNoInteractions(alarmService);
    }
}
