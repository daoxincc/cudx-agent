package com.cudx.cloud.workflow.engine;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerHandlerMeta;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerMetadataPostProcessor;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import com.cudx.cloud.workflow.mapper.WfListenerLogMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WorkflowListenerDispatcher}、{@link WorkflowListenerLogService} 与
 * {@link WorkflowParticipantResolver} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowListenerAndParticipantTest {

    private static HttpServer server;
    private static int serverPort;

    @Mock
    private DiscoveryClient discoveryClient;
    @Mock
    private IntegrationClient integrationClient;
    @Mock
    private WfListenerLogMapper logMapper;
    @Mock
    private WorkflowListenerLogService logService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initAll() throws IOException {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), WfListenerLogEntity.class);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/workflow-listener/handlers", ex -> writeJson(ex, 200,
                "{\"code\":0,\"data\":[{\"code\":\"orderCheck\",\"name\":\"订单校验\",\"description\":\"d\"}]}"));
        server.createContext("/api/v1/workflow-listener/invoke", ex -> {
            String q = ex.getRequestURI().getQuery();
            if (q != null && q.contains("blockHandler")) {
                writeJson(ex, 200, "{\"code\":0,\"data\":{\"success\":false,\"message\":\"预算不足\"}}");
            } else if (q != null && q.contains("errCodeHandler")) {
                writeJson(ex, 200, "{\"code\":500,\"message\":\"内部异常\"}");
            } else {
                writeJson(ex, 200, "{\"code\":0,\"data\":{\"success\":true,\"message\":\"ok\",\"variables\":{\"approvedLevel\":2}}}");
            }
        });
        server.createContext("/api/v1/system/internal/participants/resolve", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (body.contains("trigger-error")) {
                writeJson(ex, 500, "{\"code\":500,\"message\":\"boom\"}");
            } else {
                writeJson(ex, 200, "{\"code\":0,\"data\":[{\"id\":\"u1\",\"displayName\":\"张三\"},{\"id\":\"u2\",\"username\":\"lisi\"}]}");
            }
        });
        server.start();
        serverPort = server.getAddress().getPort();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** 将所有逻辑服务名 URL 重定向到本地回环 Mock HttpServer 的 RestClient.Builder。 */
    private RestClient.Builder loopbackBuilder() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) throws IOException {
                String pathAndQuery = uri.getRawPath() + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
                URI local = URI.create("http://127.0.0.1:" + serverPort + pathAndQuery);
                return super.createRequest(local, httpMethod);
            }
        };
        return RestClient.builder().requestFactory(factory);
    }

    @Test
    void shouldDispatchServiceAndIntegrationListenersSyncAsyncAndBlockOnFailure() throws Exception {
        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );

        assertTrue(dispatcher.dispatch(null).isEmpty());

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setOrgId(UUID.randomUUID());
        inst.setBizKey("BIZ-1");
        inst.setFlowCode("LEAVE");
        inst.setFlowName("请假流程");
        inst.setFormData("{\"days\":3}");
        inst.setVariables("{\"origin\":\"web\"}");

        // 1. 同步内部服务成功回写变量 + 同步外部集成成功 + 异步监听器
        CountDownLatch asyncLatch = new CountDownLatch(1);
        doAnswer(inv -> {
            WfListenerLogEntity entity = inv.getArgument(0);
            if ("ASYNC".equals(entity.getExecMode())) {
                asyncLatch.countDown();
            }
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));

        when(integrationClient.invoke(any())).thenReturn(R.ok(
                new IntegrationInvokeResponse(UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 12L, "{}", Map.of("erpOrderId", "ERP-99"), "")
        ));

        Map<String, Object> nodeConfig = Map.of("listeners", List.of(
                Map.of("enabled", false, "eventType", "NODE_ENTER", "targetType", "SERVICE"),
                Map.of("enabled", true, "eventType", "NODE_ENTER", "targetType", "SERVICE",
                        "targetService", "order-service", "handlerCode", "orderCheck",
                        "execMode", "SYNC", "failurePolicy", "BLOCK", "extraParams", "{\"k\":\"v\"}"),
                Map.of("enabled", true, "eventType", "NODE_ENTER", "targetType", "INTEGRATION",
                        "endpointCode", "erp-create", "execMode", "SYNC", "failurePolicy", "IGNORE"),
                Map.of("enabled", true, "eventType", "NODE_ENTER", "targetType", "SERVICE",
                        "targetService", "order-service", "handlerCode", "asyncNotify",
                        "execMode", "ASYNC", "failurePolicy", "IGNORE")
        ));
        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("n1", "APPROVAL", "审批", Map.of(), nodeConfig);
        Map<String, Object> vars = new LinkedHashMap<>();

        Map<String, Object> writeBack = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_ENTER, UUID.randomUUID(), "u1", "张三", "ok", vars
        ));
        assertEquals(2, writeBack.get("approvedLevel"));
        assertEquals("ERP-99", writeBack.get("erpOrderId"));
        assertTrue(asyncLatch.await(3, TimeUnit.SECONDS));

        // 2. 同步 BLOCK 失败应抛出 BusinessException
        WorkflowGraph.WorkflowNode blockNode = new WorkflowGraph.WorkflowNode("n2", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "SERVICE",
                        "targetService", "order-service", "handlerCode", "blockHandler",
                        "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        BusinessException blocked = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, blockNode, WorkflowListenerEventType.TASK_APPROVED, null, "u1", "张三", "", vars
                )));
        assertTrue(blocked.getMessage().contains("预算不足"));

        // 3. 缺少配置参数 / 错误码 / 外部接口失败在 IGNORE 策略下不抛异常
        when(integrationClient.invoke(any())).thenReturn(R.ok(
                new IntegrationInvokeResponse(UUID.randomUUID(), false, 502, IntegrationProtocol.REST, 5L, "", Map.of(), "网关超时")
        ));
        WorkflowGraph.WorkflowNode ignoreNode = new WorkflowGraph.WorkflowNode("n3", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "SERVICE",
                                "targetService", "", "handlerCode", "", "execMode", "SYNC", "failurePolicy", "IGNORE"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "SERVICE",
                                "targetService", "order-service", "handlerCode", "errCodeHandler",
                                "execMode", "SYNC", "failurePolicy", "IGNORE"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "erp-fail", "execMode", "SYNC", "failurePolicy", "IGNORE"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "", "execMode", "SYNC", "failurePolicy", "IGNORE")
                )
        ));
        assertTrue(dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, ignoreNode, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "", vars
        )).isEmpty());
    }

    @Test
    void shouldDiscoverServicesHandlersIntegrationEndpointsAndRetryLogs() {
        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );

        ServiceInstance enabledInst = mock(ServiceInstance.class);
        when(enabledInst.getMetadata()).thenReturn(Map.of(WorkflowListenerMetadataPostProcessor.LISTENER_METADATA_KEY, "true"));
        ServiceInstance disabledInst = mock(ServiceInstance.class);
        when(disabledInst.getMetadata()).thenReturn(Map.of());

        when(discoveryClient.getServices()).thenReturn(List.of("cudx-gateway", "order-service", "plain-service"));
        when(discoveryClient.getInstances("order-service")).thenReturn(List.of(enabledInst));
        when(discoveryClient.getInstances("plain-service")).thenReturn(List.of(disabledInst));

        assertEquals(List.of("order-service"), dispatcher.listRegisteredServices());

        List<WorkflowListenerHandlerMeta> handlers = dispatcher.listServiceHandlers("order-service");
        assertEquals(1, handlers.size());
        assertEquals("orderCheck", handlers.getFirst().code());
        assertTrue(dispatcher.listServiceHandlers("plain-service").isEmpty());
        assertTrue(dispatcher.listServiceHandlers(" ").isEmpty());

        IntegrationEndpointSummary ep = mock(IntegrationEndpointSummary.class);
        when(integrationClient.listEnabledEndpoints("t1")).thenReturn(R.ok(List.of(ep)));
        assertEquals(1, dispatcher.listIntegrationEndpoints("t1").size());

        UUID instanceId = UUID.randomUUID();
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        assertTrue(dispatcher.listLogsByInstance("t1", instanceId).isEmpty());

        // 重试日志不存在抛 404
        UUID logId = UUID.randomUUID();
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));

        // 重试日志成功更新重试次数与状态
        WfListenerLogEntity oldLog = new WfListenerLogEntity();
        oldLog.setId(logId);
        oldLog.setTenantId("t1");
        oldLog.setEventType("NODE_ENTER");
        oldLog.setTargetType("SERVICE");
        oldLog.setTargetService("order-service");
        oldLog.setHandlerCode("orderCheck");
        oldLog.setRetryCount(1);
        oldLog.setRequestPayload("{\"eventId\":\"e1\",\"eventType\":\"NODE_ENTER\",\"tenantId\":\"t1\",\"instanceId\":\"" + instanceId + "\"}");
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(oldLog);

        WfListenerLogEntity retried = dispatcher.retryLog("t1", logId);
        assertEquals(2, retried.getRetryCount());
        assertEquals("SUCCESS", retried.getStatus());
        verify(logService, atLeastOnce()).updateInNewTransaction(oldLog);

        // 直接覆盖 WorkflowListenerLogService 两个方法
        WorkflowListenerLogService realLogService = new WorkflowListenerLogService(logMapper);
        realLogService.saveInNewTransaction(oldLog);
        realLogService.updateInNewTransaction(oldLog);
        verify(logMapper).insert(oldLog);
        verify(logMapper).updateById(oldLog);
    }

    @Test
    void shouldResolveParticipantsWithMixedTargetsLegacyAndFallback() {
        WorkflowParticipantResolver resolver = new WorkflowParticipantResolver(loopbackBuilder(), objectMapper);

        assertTrue(resolver.resolve(null, Map.of(), WorkflowParticipantResolver.TargetKeys.APPROVAL).isEmpty());
        assertTrue(resolver.resolveUserDisplayNames("t1", List.of()).isEmpty());

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setTenantId("t1");
        inst.setStarterId("starter-1");
        inst.setStarterName("发起人");
        inst.setOrgId(UUID.randomUUID());
        inst.setFormData("{\"approver\":\"u9,u10\",\"coSigners\":[\"u11\"]}");

        // 1. 混合配置：USER + ROLE + ORG(MEMBERS/LEADER) + STARTER + FORM_USER
        Map<String, Object> mixedCfg = Map.of("assignees", List.of(
                Map.of("type", "USER", "id", "u1", "name", "张三"),
                Map.of("type", "ROLE", "id", "ROLE_FINANCE"),
                Map.of("type", "ORG", "id", "org-1", "extra", Map.of("orgMode", "MEMBERS")),
                Map.of("type", "ORG", "id", "org-2", "extra", Map.of("orgMode", "LEADER")),
                Map.of("type", "STARTER", "id", "SELF", "extra", Map.of("level", 2, "escalateIfStarter", true)),
                Map.of("type", "FORM_USER", "id", "approver"),
                Map.of("type", "FORM_USER", "id", "coSigners")
        ));
        List<WorkflowParticipantResolver.ResolvedParticipant> resolved =
                resolver.resolve(inst, mixedCfg, WorkflowParticipantResolver.TargetKeys.APPROVAL);
        assertEquals(2, resolved.size());
        assertEquals("张三", resolved.get(0).displayName());
        assertEquals("lisi", resolved.get(1).displayName());

        // 2. 兼容旧版 assigneeIds + 下游失败降级为直接用户兜底
        Map<String, Object> legacyFailCfg = Map.of(
                "assigneeIds", List.of("trigger-error"),
                "assigneeNames", List.of("兜底审批人")
        );
        List<WorkflowParticipantResolver.ResolvedParticipant> fallback =
                resolver.resolve(inst, legacyFailCfg, WorkflowParticipantResolver.TargetKeys.APPROVAL);
        assertEquals(1, fallback.size());
        assertEquals("兜底审批人", fallback.getFirst().displayName());

        // 3. 批量解析用户展示名
        Map<String, String> names = resolver.resolveUserDisplayNames("t1", List.of("u1", "u2", " "));
        assertEquals("张三", names.get("u1"));
        assertEquals("lisi", names.get("u2"));
        assertFalse(names.containsKey(" "));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_skipsAlreadySucceededSyncListenerOnRetryAndReusesDeterministicEventId() {
        List<WfListenerLogEntity> persistedLogs = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));

        // 模拟 wf_listener_log 查询：按 eventId 返回 status=SUCCESS 的记录
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> params = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(l -> params.contains(l.getStatus()) && params.contains(l.getEventId()))
                    .toList();
        });

        List<String> firstEventIds = new java.util.ArrayList<>();
        List<String> secondEventIds = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger secondAttempt = new java.util.concurrent.atomic.AtomicInteger(0);
        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            String ep = req.endpointCode();
            String eventId = String.valueOf(req.params().get("eventId"));
            if ("ep-first".equals(ep)) {
                firstEventIds.add(eventId);
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L,
                        "{\"fromFirst\":\"ok-1\"}", Map.of("fromFirst", "ok-1"), null
                ));
            }
            secondEventIds.add(eventId);
            if (secondAttempt.incrementAndGet() == 1) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 500, IntegrationProtocol.REST, 8L,
                        "", Map.of(), "第二监听器临时失败"
                ));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L,
                    "{\"fromSecond\":\"ok-2\"}", Map.of("fromSecond", "ok-2"), null
            ));
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setBizKey("BIZ-IDEMPOTENT");
        inst.setFlowCode("FLOW-1");
        inst.setFlowName("测试流程");
        inst.setFormData("{}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_action", "APPROVAL", "受控节点", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-first", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-second", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        String executionKey = UUID.randomUUID().toString();

        // 第一次执行：ep-first 成功并独立事务落库 SUCCESS，ep-second 以 BLOCK 失败抛出 BusinessException
        assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey)));
        assertEquals(1, firstEventIds.size());
        assertEquals(1, secondEventIds.size());

        // 第二次重试（相同 executionKey）：ep-first 必须跳过不再重复调用，且回写变量 fromFirst 仍被恢复；
        // ep-second 使用相同 eventId 重试并成功
        Map<String, Object> retryVars = new LinkedHashMap<>();
        Map<String, Object> writeBack = dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        retryVars, executionKey));

        assertEquals(1, firstEventIds.size(), "已成功的第一个监听器在重试时绝不应被重复调用");
        assertEquals(2, secondEventIds.size(), "失败的第二个监听器应重试执行");
        assertEquals(secondEventIds.get(0), secondEventIds.get(1), "第二个监听器重试必须复用相同的确定性 eventId");
        assertEquals("ok-1", writeBack.get("fromFirst"), "跳过第一个监听器时必须恢复其已回写变量");
        assertEquals("ok-2", writeBack.get("fromSecond"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_preservesLargeVariableOnRetryAndFailClosesOnCorruptedLog() {
        List<WfListenerLogEntity> persistedLogs = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));

        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> params = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(l -> params.contains(l.getStatus()) && params.contains(l.getEventId()))
                    .toList();
        });

        String largeValue = "X".repeat(24000);
        java.util.concurrent.atomic.AtomicInteger firstCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger secondCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-large".equals(req.endpointCode())) {
                firstCalls.incrementAndGet();
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L,
                        "{}", Map.of("largeVar", largeValue), null
                ));
            }
            if (secondCalls.incrementAndGet() == 1) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 500, IntegrationProtocol.REST, 8L,
                        "", Map.of(), "第二监听器阻断"
                ));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L,
                    "{}", Map.of("secondOk", true), null
            ));
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_large", "APPROVAL", "大变量节点", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-large", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-block", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        String executionKey = UUID.randomUUID().toString();

        // 1. 首次执行：24,000 字符大变量必须完整落库不被截断，第二监听器阻断
        assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey)));

        // 2. 重试：跳过第一监听器，24,000 字符变量完整恢复不丢失
        Map<String, Object> retryResult = dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey));
        assertEquals(1, firstCalls.get());
        assertEquals(largeValue, retryResult.get("largeVar"));
        assertEquals(true, retryResult.get("secondOk"));

        // 3. 若历史成功日志响应载荷已损坏（如截断的非法 JSON），按 fail-closed 报错而非静默丢变量
        persistedLogs.getFirst().setResponsePayload("{\"success\":true,\"variables\":{\"largeVar\":\"XXX...(truncated)");
        BusinessException corruptedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey)));
        assertEquals("workflow.listener.result_payload_corrupted", corruptedEx.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rejectsAlreadySucceededLogWithoutReinvokingTarget() {
        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID logId = UUID.randomUUID();
        WfListenerLogEntity succeededLog = new WfListenerLogEntity();
        succeededLog.setId(logId);
        succeededLog.setTenantId("t1");
        succeededLog.setEventId("evt-ok-1");
        succeededLog.setStatus("SUCCESS");
        succeededLog.setTargetType("INTEGRATION");
        succeededLog.setEndpointCode("ep-1");
        succeededLog.setRequestPayload("{\"eventId\":\"evt-ok-1\"}");
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(succeededLog);

        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.log_already_succeeded", ex.getMessageCode());
        org.mockito.Mockito.verifyNoInteractions(integrationClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_integrationParamsPreventsFormDataFromSpoofingSystemFields() {
        org.mockito.ArgumentCaptor<com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest> reqCaptor =
                org.mockito.ArgumentCaptor.forClass(com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest.class);
        when(integrationClient.invoke(reqCaptor.capture())).thenReturn(R.ok(
                new IntegrationInvokeResponse(UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}", Map.of(), null)
        ));

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID instId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("real-tenant");
        inst.setOrgId(orgId);
        inst.setBizKey("BIZ-REAL");
        inst.setFlowCode("FLOW-REAL");
        inst.setFlowName("真实流程");
        inst.setFormData("{\"tenantId\":\"evil-tenant\",\"orgId\":\"evil-org\",\"taskId\":\"evil-task\","
                + "\"nodeType\":\"EVIL\",\"endpointCode\":\"evil-ep\",\"callerModule\":\"EVIL\","
                + "\"callerRefId\":\"evil-ref\",\"variables\":{\"hack\":true},\"orderAmount\":999}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_1", "APPROVAL", "审批节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "real-ep", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("receiptId", "RCPT-001");

        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u-real", "真实审批人", "同意", vars
        ));

        Map<String, Object> params = reqCaptor.getValue().params();
        assertEquals("real-tenant", params.get("tenantId"));
        assertEquals(orgId.toString(), params.get("orgId"));
        assertEquals(taskId.toString(), params.get("taskId"));
        assertEquals("APPROVAL", params.get("nodeType"));
        assertEquals("real-ep", params.get("endpointCode"));
        assertEquals("WORKFLOW", params.get("callerModule"));
        assertEquals(instId.toString(), params.get("callerRefId"));
        assertEquals("RCPT-001", ((Map<String, Object>) params.get("variables")).get("receiptId"));
        assertEquals(999, params.get("orderAmount"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_acquiresEventExclusiveLockAndRechecksLatestStatusToPreventConcurrentDoubleInvoke() {
        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID logId = UUID.randomUUID();
        WfListenerLogEntity staleFailedLog = new WfListenerLogEntity();
        staleFailedLog.setId(logId);
        staleFailedLog.setTenantId("t1");
        staleFailedLog.setEventId("evt-race-1");
        staleFailedLog.setStatus("FAILED");
        staleFailedLog.setTargetType("INTEGRATION");
        staleFailedLog.setEndpointCode("ep-race");
        staleFailedLog.setRequestPayload("{\"eventId\":\"evt-race-1\"}");

        WfListenerLogEntity freshSucceededLog = new WfListenerLogEntity();
        freshSucceededLog.setId(logId);
        freshSucceededLog.setTenantId("t1");
        freshSucceededLog.setEventId("evt-race-1");
        freshSucceededLog.setStatus("SUCCESS");
        freshSucceededLog.setTargetType("INTEGRATION");
        freshSucceededLog.setEndpointCode("ep-race");
        freshSucceededLog.setRequestPayload("{\"eventId\":\"evt-race-1\"}");
        freshSucceededLog.setResponsePayload("{\"success\":true,\"variables\":{\"k\":\"v\"}}");

        // 模拟拿锁前读到 FAILED，拿到 eventId 排他锁后重读发现自动续跑已提交 SUCCESS
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(staleFailedLog, freshSucceededLog);

        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.log_already_succeeded", ex.getMessageCode());
        org.mockito.Mockito.verify(logMapper).lockEventExclusive("t1", "evt-race-1");
        org.mockito.Mockito.verifyNoInteractions(integrationClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_allowsReplayingLegacyTruncatedSuccessLogAndUnblocksAutoResume() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);
        String largeValue = "L".repeat(24_000);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 10L, "{}",
                    Map.of("recoveredVar", largeValue), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity updated = inv.getArgument(0);
            persistedLogs.removeIf(e -> e.getId().equals(updated.getId()));
            persistedLogs.add(updated);
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));

        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv ->
                persistedLogs.isEmpty() ? null : persistedLogs.getFirst());

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_legacy", "APPROVAL", "旧日志节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-legacy", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String executionKey = UUID.randomUUID().toString();

        // 1. 先跑一次生成合法 requestPayload，再将其 responsePayload 模拟改为旧版本截断产物
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                new LinkedHashMap<>(), executionKey));
        assertEquals(1, invokeCount.get());
        WfListenerLogEntity legacyLog = persistedLogs.getFirst();
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"recoveredVar\":\"LLL...(truncated)");

        // 2. 自动续跑遇到旧截断 SUCCESS 日志，保持 fail-closed 报错
        BusinessException corruptedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                        new LinkedHashMap<>(), executionKey)));
        assertEquals("workflow.listener.result_payload_corrupted", corruptedEx.getMessageCode());
        assertEquals(1, invokeCount.get());

        // 3. 运维通过手工重试重放该损坏的旧 SUCCESS 日志，应放行并覆写完整 responsePayload
        WfListenerLogEntity repaired = dispatcher.retryLog("t1", legacyLog.getId());
        assertEquals("SUCCESS", repaired.getStatus());
        assertEquals(1, repaired.getRetryCount());
        assertEquals(2, invokeCount.get());

        // 4. 修复后，自动续跑直接命中完整 SUCCESS 日志恢复变量且不再重复调用外部接口
        Map<String, Object> resumedVars = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "张三", "",
                new LinkedHashMap<>(), executionKey));
        assertEquals(largeValue, resumedVars.get("recoveredVar"));
        assertEquals(2, invokeCount.get());

        // 5. 修复后的完好 SUCCESS 日志再次手工重试应被 409 拦截
        BusinessException alreadyOk = assertThrows(BusinessException.class,
                () -> dispatcher.retryLog("t1", legacyLog.getId()));
        assertEquals(409, alreadyOk.getCode());
        assertEquals("workflow.listener.log_already_succeeded", alreadyOk.getMessageCode());
        assertEquals(2, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rebuildsEventFromInstanceAndVersionWhenBothRequestAndResponseWereTruncated() {
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper versionMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);

        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicReference<com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest> lastReq =
                new java.util.concurrent.atomic.AtomicReference<>();
        String largeFormText = "F".repeat(22_000);
        String largeRespVar = "R".repeat(24_000);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            lastReq.set(inv.getArgument(0));
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 10L, "{}",
                    Map.of("recoveredBig", largeRespVar), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity updated = inv.getArgument(0);
            persistedLogs.removeIf(e -> e.getId().equals(updated.getId()));
            persistedLogs.add(updated);
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));

        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv ->
                persistedLogs.isEmpty() ? null : persistedLogs.getFirst());

        UUID defId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setOrgId(orgId);
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setBizKey("BIZ-TRUNC-01");
        inst.setFlowCode("FLOW-TRUNC");
        inst.setFlowName("双截断恢复流程");
        inst.setFormData("{\"bigField\":\"" + largeFormText + "\"}");
        inst.setVariables("{\"ctxFlag\":\"ok\"}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_both", "APPROVAL", "双截断节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-both", "execMode", "SYNC", "failurePolicy", "BLOCK",
                        "extraParams", Map.of("channel", "erp-sync")
                ))
        ));
        com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity ver = new com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity();
        ver.setId(UUID.randomUUID());
        ver.setTenantId("t1");
        ver.setDefinitionId(defId);
        ver.setVersion(1);
        ver.setGraphJson(objectMapper.writeValueAsString(new WorkflowGraph(List.of(node), List.of())));

        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inst);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper,
                instanceMapper, versionMapper
        );
        String executionKey = UUID.randomUUID().toString();

        // 1. 首次执行后，按旧版 20,000 字符截断规则同时截断 requestPayload 与 responsePayload
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u-op", "运维人", "同意通过",
                new LinkedHashMap<>(Map.of("ctxFlag", "ok")), executionKey));
        assertEquals(1, invokeCount.get());
        WfListenerLogEntity legacyLog = persistedLogs.getFirst();
        legacyLog.setRequestPayload(legacyLog.getRequestPayload().substring(0, 20_000) + "...(truncated)");
        legacyLog.setResponsePayload(legacyLog.getResponsePayload().substring(0, 20_000) + "...(truncated)");

        // 2. 自动续跑保持 fail-closed
        BusinessException corruptedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u-op", "运维人", "同意通过",
                        new LinkedHashMap<>(Map.of("ctxFlag", "ok")), executionKey)));
        assertEquals("workflow.listener.result_payload_corrupted", corruptedEx.getMessageCode());

        // 3. 手工重试应基于实例快照+版本快照+截断前缀重建完整事件，重放成功并写回完整请求与响应
        WfListenerLogEntity repaired = dispatcher.retryLog("t1", legacyLog.getId());
        assertEquals("SUCCESS", repaired.getStatus());
        assertEquals(1, repaired.getRetryCount());
        assertEquals(2, invokeCount.get());
        assertFalse(repaired.getRequestPayload().endsWith("...(truncated)"));
        assertFalse(repaired.getResponsePayload().endsWith("...(truncated)"));

        Map<String, Object> replayedParams = lastReq.get().params();
        assertEquals(largeFormText, replayedParams.get("bigField"));
        assertEquals("erp-sync", replayedParams.get("channel"));
        assertEquals("u-op", replayedParams.get("operatorId"));
        assertEquals("运维人", replayedParams.get("operatorName"));
        assertEquals("同意通过", replayedParams.get("comment"));
        assertEquals("APPROVAL", replayedParams.get("nodeType"));
        assertEquals("BIZ-TRUNC-01", replayedParams.get("bizKey"));

        // 4. 修复后自动续跑恢复完整变量，不再重复调用外部接口
        Map<String, Object> resumedVars = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u-op", "运维人", "同意通过",
                new LinkedHashMap<>(Map.of("ctxFlag", "ok")), executionKey));
        assertEquals(largeRespVar, resumedVars.get("recoveredBig"));
        assertEquals(2, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rebuildsControlledActionReceiptAndMatchesExactSpecIndexForSameEndpointListeners() {
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper versionMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);
        com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper nodeExecMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper.class);
        com.cudx.cloud.workflow.mapper.WfControlledActionMapper actionMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfControlledActionMapper.class);

        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicReference<com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest> lastReq =
                new java.util.concurrent.atomic.AtomicReference<>();
        String largeFormText = "F".repeat(22_000);
        String largeRespVar = "R".repeat(24_000);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            lastReq.set(req);
            Object phase = req.params().get("phase");
            if ("first".equals(phase)) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L, "{}",
                        Map.of("firstToken", "TOK-1"), null));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 10L, "{}",
                    Map.of("secondBig", largeRespVar), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity updated = inv.getArgument(0);
            persistedLogs.removeIf(e -> e.getId().equals(updated.getId()));
            persistedLogs.add(updated);
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));

        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getId()))
                    .findFirst()
                    .orElse(null);
        });

        UUID defId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        UUID nodeExecId = UUID.randomUUID();
        UUID actionId = UUID.randomUUID();

        // 模拟外层事务回滚后，wf_instance.variables 尚未落库 externalReceiptId / writebackStatus / firstToken
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setBizKey("BIZ-MULTI-01");
        inst.setFlowCode("FLOW-MULTI");
        inst.setFlowName("同接口多监听器恢复流程");
        inst.setFormData("{\"bigField\":\"" + largeFormText + "\"}");
        inst.setVariables("{\"base\":\"yes\"}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_same_ep", "APPROVAL", "受控审批节点", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-shared", "execMode", "SYNC", "failurePolicy", "BLOCK",
                                "extraParams", Map.of("phase", "first")),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-shared", "execMode", "SYNC", "failurePolicy", "BLOCK",
                                "extraParams", Map.of("phase", "second"))
                )
        ));
        com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity ver = new com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity();
        ver.setId(UUID.randomUUID());
        ver.setTenantId("t1");
        ver.setDefinitionId(defId);
        ver.setVersion(1);
        ver.setGraphJson(objectMapper.writeValueAsString(new WorkflowGraph(List.of(node), List.of())));

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity nodeExec = new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        nodeExec.setId(nodeExecId);
        nodeExec.setTenantId("t1");
        nodeExec.setInstanceId(instId);
        nodeExec.setNodeId("appr_same_ep");

        com.cudx.cloud.workflow.entity.WfControlledActionEntity action = new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        action.setId(actionId);
        action.setTenantId("t1");
        action.setInstanceId(instId);
        action.setNodeExecutionId(nodeExecId);
        action.setActionCode("order.modify");
        action.setBizObjectId("ORD-2026-888");
        action.setBizObjectVersion("v3");
        action.setStatus("CONFIRMED");
        action.setExternalReceiptId("EXT-RCPT-999");

        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inst);
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(ver);
        when(nodeExecMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(nodeExec));
        when(actionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(action));

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper,
                instanceMapper, versionMapper, nodeExecMapper, actionMapper
        );

        // 1. 首次在内存带着回执执行两个同 endpointCode 监听器，随后按升级前旧版规则（10 段 eventId + 双截断）构造存量日志
        Map<String, Object> runtimeVars = new LinkedHashMap<>();
        runtimeVars.put("base", "yes");
        runtimeVars.put("appr_same_ep", Map.of(
                "actionId", actionId.toString(),
                "externalReceiptId", "EXT-RCPT-999",
                "writebackStatus", "DONE"
        ));
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u-op", "运维人", "",
                runtimeVars, nodeExecId.toString()));
        assertEquals(2, persistedLogs.size());

        String firstLegacyEventId = UUID.nameUUIDFromBytes(String.join("|",
                "t1", instId.toString(), "appr_same_ep", nodeExecId.toString(),
                "NODE_COMPLETE", "INTEGRATION", "", "", "ep-shared", "0").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        String secondLegacyEventId = UUID.nameUUIDFromBytes(String.join("|",
                "t1", instId.toString(), "appr_same_ep", nodeExecId.toString(),
                "NODE_COMPLETE", "INTEGRATION", "", "", "ep-shared", "1").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();

        WfListenerLogEntity firstLog = persistedLogs.get(0);
        WfListenerLogEntity secondLog = persistedLogs.get(1);
        firstLog.setEventId(firstLegacyEventId);
        secondLog.setEventId(secondLegacyEventId);
        String secondEventId = secondLog.getEventId();
        firstLog.setRequestPayload(firstLog.getRequestPayload().substring(0, 20_000) + "...(truncated)");
        firstLog.setResponsePayload("{\"success\":true,\"variables\":{\"firstToken\":\"TOK...(truncated)");
        secondLog.setRequestPayload(secondLog.getRequestPayload().substring(0, 20_000) + "...(truncated)");
        secondLog.setResponsePayload(secondLog.getResponsePayload().substring(0, 20_000) + "...(truncated)");

        // 2. 前序第一条日志已损坏时，尝试先重放第二条日志必须按 fail-closed 拦截，防止带着缺失变量污染缓存
        BusinessException outOfOrderEx = assertThrows(BusinessException.class,
                () -> dispatcher.retryLog("t1", secondLog.getId()));
        assertEquals("workflow.listener.result_payload_corrupted", outOfOrderEx.getMessageCode());

        // 3. 先按序修复第一条日志，再手工重放第二条截断日志：
        //    必须命中 phase=second、带回原始 externalReceiptId / writebackStatus、两处 businessWriteback 与前序 firstToken
        WfListenerLogEntity repairedFirst = dispatcher.retryLog("t1", firstLog.getId());
        assertEquals("SUCCESS", repairedFirst.getStatus());

        WfListenerLogEntity repaired = dispatcher.retryLog("t1", secondLog.getId());
        assertEquals("SUCCESS", repaired.getStatus());
        assertEquals(secondEventId, lastReq.get().params().get("eventId"));
        assertEquals("second", lastReq.get().params().get("phase"));

        Map<String, Object> replayedVars = (Map<String, Object>) lastReq.get().params().get("variables");
        assertEquals("TOK-1", replayedVars.get("firstToken"));
        assertEquals("EXT-RCPT-999", replayedVars.get("lastExternalReceiptId"));
        assertEquals("CONFIRMED_EFFECTIVE", replayedVars.get("lastBusinessWritebackStatus"));
        Map<String, Object> instWritebacks = (Map<String, Object>) replayedVars.get("businessWriteback");
        org.junit.jupiter.api.Assertions.assertNotNull(instWritebacks);
        Map<String, Object> instOrdWb = (Map<String, Object>) instWritebacks.get("ORD-2026-888");
        org.junit.jupiter.api.Assertions.assertNotNull(instOrdWb);
        assertEquals("EXT-RCPT-999", instOrdWb.get("externalReceiptId"));
        assertEquals("CONFIRMED_EFFECTIVE", instOrdWb.get("businessStatus"));

        Map<String, Object> nodeOutput = (Map<String, Object>) replayedVars.get("appr_same_ep");
        org.junit.jupiter.api.Assertions.assertNotNull(nodeOutput);
        assertEquals(actionId.toString(), nodeOutput.get("actionId"));
        assertEquals("EXT-RCPT-999", nodeOutput.get("externalReceiptId"));
        assertEquals("DONE", nodeOutput.get("writebackStatus"));
        Map<String, Object> nodeWb = (Map<String, Object>) nodeOutput.get("businessWriteback");
        org.junit.jupiter.api.Assertions.assertNotNull(nodeWb);
        assertEquals("ORD-2026-888", nodeWb.get("bizObjectId"));
        assertEquals("CONFIRMED_EFFECTIVE", nodeWb.get("businessStatus"));

        // 3. 若日志 eventId 无法反定位到唯一 specIndex 且同接口多监听器配置存在差异，必须 fail-closed 拒绝重放
        WfListenerLogEntity ambiguousLog = new WfListenerLogEntity();
        ambiguousLog.setId(UUID.randomUUID());
        ambiguousLog.setTenantId("t1");
        ambiguousLog.setInstanceId(instId);
        ambiguousLog.setNodeId("appr_same_ep");
        ambiguousLog.setEventId("random-non-deterministic-event-id");
        ambiguousLog.setEventType("NODE_COMPLETE");
        ambiguousLog.setTargetType("INTEGRATION");
        ambiguousLog.setEndpointCode("ep-shared");
        ambiguousLog.setStatus("FAILED");
        ambiguousLog.setRequestPayload("{\"eventId\":\"random-non-deterministic-event-id\",\"formData\":\"...(truncated)");
        persistedLogs.add(ambiguousLog);

        BusinessException ambiguousEx = assertThrows(BusinessException.class,
                () -> dispatcher.retryLog("t1", ambiguousLog.getId()));
        assertEquals("workflow.listener.payload_parse_failed", ambiguousEx.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void businessWritebackHandler_overwritesPreviousReceiptWhenSameDocumentWrittenTwiceInSameInstance() {
        Map<String, Object> vars = new LinkedHashMap<>();
        UUID instId = UUID.randomUUID();

        com.cudx.cloud.workflow.entity.WfControlledActionEntity firstAction = new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        firstAction.setId(UUID.randomUUID());
        firstAction.setInstanceId(instId);
        firstAction.setActionCode("order.modify");
        firstAction.setBizObjectId("ORD-SAME-01");
        firstAction.setBizObjectVersion("v1");
        firstAction.setExternalReceiptId("RCPT-FIRST");
        Map<String, Object> firstRecord = com.cudx.cloud.workflow.service.impl.WorkflowBusinessWritebackHandler
                .buildWritebackRecord(firstAction, java.time.OffsetDateTime.now());
        com.cudx.cloud.workflow.service.impl.WorkflowBusinessWritebackHandler
                .applyWritebackToVariables(vars, firstAction, firstRecord);

        com.cudx.cloud.workflow.entity.WfControlledActionEntity secondAction = new com.cudx.cloud.workflow.entity.WfControlledActionEntity();
        secondAction.setId(UUID.randomUUID());
        secondAction.setInstanceId(instId);
        secondAction.setActionCode("order.modify");
        secondAction.setBizObjectId("ORD-SAME-01");
        secondAction.setBizObjectVersion("v2");
        secondAction.setExternalReceiptId("RCPT-SECOND");
        Map<String, Object> secondRecord = com.cudx.cloud.workflow.service.impl.WorkflowBusinessWritebackHandler
                .buildWritebackRecord(secondAction, java.time.OffsetDateTime.now());
        com.cudx.cloud.workflow.service.impl.WorkflowBusinessWritebackHandler
                .applyWritebackToVariables(vars, secondAction, secondRecord);

        assertEquals("RCPT-SECOND", vars.get("lastExternalReceiptId"));
        assertEquals("CONFIRMED_EFFECTIVE", vars.get("lastBusinessWritebackStatus"));
        Map<String, Object> writebacks = (Map<String, Object>) vars.get("businessWriteback");
        Map<String, Object> latestDoc = (Map<String, Object>) writebacks.get("ORD-SAME-01");
        assertEquals(secondAction.getId().toString(), latestDoc.get("actionId"));
        assertEquals("RCPT-SECOND", latestDoc.get("externalReceiptId"));
        assertEquals("v2", latestDoc.get("bizObjectVersion"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_reinvokesSyncValidationListenerWithNewEventIdWhenFormDataChangesOnSameTaskResubmit() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.List<Object> observedQuantities = new java.util.ArrayList<>();
        java.util.List<String> observedQtyEventIds = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicBoolean secondBlockerEnabled = new java.util.concurrent.atomic.AtomicBoolean(true);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-qty-check".equals(req.endpointCode())) {
                Object qty = req.params().get("quantity");
                observedQuantities.add(qty);
                observedQtyEventIds.add(String.valueOf(req.params().get("eventId")));
                int qtyVal = qty instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(qty));
                if (qtyVal > 10) {
                    return R.ok(new IntegrationInvokeResponse(
                            UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                            Map.of(), "数量超限：" + qtyVal));
                }
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                        Map.of("qtyChecked", qtyVal), null));
            }
            if (secondBlockerEnabled.get()) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                        Map.of(), "后续预算校验拦截"));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("budgetOk", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5,\"note\":\"ok\"}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_qty", "APPROVAL", "数量审批", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                                "endpointCode", "ep-qty-check", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                                "endpointCode", "ep-budget-check", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        UUID sameTaskId = UUID.randomUUID();

        // 1. 首次提交 quantity=5：数量校验通过并落库 SUCCESS，后续预算校验拦截回滚
        BusinessException firstEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, sameTaskId, "u1", "审批人", "同意",
                        new LinkedHashMap<>(), sameTaskId.toString())));
        assertEquals("workflow.listener.blocked", firstEx.getMessageCode());
        assertEquals(List.of(5), observedQuantities);

        // 2. 解除后续拦截，但将同一待办的表单改为 quantity=99 重提：
        //    必须生成新的 eventId 并重新调用数量校验监听器拦截，绝不能复用 quantity=5 的成功日志
        secondBlockerEnabled.set(false);
        inst.setFormData("{\"quantity\":99,\"note\":\"ok\"}");
        BusinessException modifiedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, sameTaskId, "u1", "审批人", "同意",
                        new LinkedHashMap<>(), sameTaskId.toString())));
        assertEquals("workflow.listener.blocked", modifiedEx.getMessageCode());
        assertEquals(List.of(5, 99), observedQuantities);
        assertEquals(2, observedQtyEventIds.size());
        org.junit.jupiter.api.Assertions.assertNotEquals(observedQtyEventIds.get(0), observedQtyEventIds.get(1));

        // 3. 若将表单改回 quantity=5（即使 JSON 键序不同），同一待办原样重试应复用原 SUCCESS 结果不重复调用
        inst.setFormData("{\"note\":\"ok\",\"quantity\":5}");
        Map<String, Object> reused = dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, sameTaskId, "u1", "审批人", "同意",
                        new LinkedHashMap<>(), sameTaskId.toString()));
        assertEquals(List.of(5, 99), observedQuantities);
        assertEquals(5, reused.get("qtyChecked"));
        assertEquals(true, reused.get("budgetOk"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_reusesLegacyPreUpgradeSucceededLogWhenInputUnchangedAndRejectsReuseWhenFormChanged() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            Object qty = req.params().get("quantity");
            int qtyVal = qty instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(qty));
            if (qtyVal > 10) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                        Map.of(), "数量超限：" + qtyVal));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("reinvoked", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID instId = UUID.randomUUID();
        UUID nodeExecId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_upgrade", "APPROVAL", "升级续跑节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-upgrade", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));

        // 构造升级前旧版 10 段确定性 eventId（不含输入指纹）的 SUCCESS 日志
        String legacySeed = String.join("|",
                "t1", instId.toString(), "appr_upgrade", nodeExecId.toString(),
                "NODE_COMPLETE", "INTEGRATION", "", "", "ep-upgrade", "0");
        String legacyEventId = UUID.nameUUIDFromBytes(legacySeed.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();

        WfListenerLogEntity legacyLog = new WfListenerLogEntity();
        legacyLog.setId(UUID.randomUUID());
        legacyLog.setTenantId("t1");
        legacyLog.setInstanceId(instId);
        legacyLog.setNodeId("appr_upgrade");
        legacyLog.setEventId(legacyEventId);
        legacyLog.setEventType("NODE_COMPLETE");
        legacyLog.setTargetType("INTEGRATION");
        legacyLog.setEndpointCode("ep-upgrade");
        legacyLog.setStatus("SUCCESS");
        legacyLog.setRequestPayload("{\"eventId\":\"" + legacyEventId + "\",\"comment\":\"\",\"formData\":{\"quantity\":5}}");
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromLegacy\":\"ok\"}}");
        persistedLogs.add(legacyLog);

        // 1. 升级后表单未变自动续跑：必须命中旧格式 SUCCESS 日志并恢复变量，绝不重复调用外部接口
        Map<String, Object> resumed = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                new LinkedHashMap<>(), nodeExecId.toString()));
        assertEquals(0, invokeCount.get());
        assertEquals("ok", resumed.get("fromLegacy"));
        assertEquals(1, persistedLogs.size());

        // 2. 若旧格式日志的响应载荷已截断损坏：自动续跑仍必须 fail-closed 阻断，绝不能绕过旧日志直接用新 eventId 重调
        legacyLog.setRequestPayload("{\"eventId\":\"" + legacyEventId + "\",\"formData\":{\"quantity\":\"...(truncated)");
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromLegacy\":\"ok...(truncated)");
        BusinessException corruptedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), nodeExecId.toString())));
        assertEquals("workflow.listener.result_payload_corrupted", corruptedEx.getMessageCode());
        assertEquals(0, invokeCount.get());

        // 3. 恢复完好旧日志，若升级后表单被修改为 quantity=99：不能复用旧日志，必须以新 eventId 重新调用并拦截
        legacyLog.setRequestPayload("{\"eventId\":\"" + legacyEventId + "\",\"comment\":\"\",\"formData\":{\"quantity\":5}}");
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromLegacy\":\"ok\"}}");
        inst.setFormData("{\"quantity\":99}");
        BusinessException blockedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), nodeExecId.toString())));
        assertEquals("workflow.listener.blocked", blockedEx.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_reinvokesSyncValidationListenerWhenParallelBranchUpdatesVariables() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger qtyCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicBoolean secondBlocker = new java.util.concurrent.atomic.AtomicBoolean(true);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-quota-check".equals(req.endpointCode())) {
                qtyCalls.incrementAndGet();
                Map<String, Object> vars = (Map<String, Object>) req.params().get("variables");
                int quota = ((Number) vars.get("quota")).intValue();
                int qty = ((Number) req.params().get("quantity")).intValue();
                if (qty > quota) {
                    return R.ok(new IntegrationInvokeResponse(
                            UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                            Map.of(), "超出可用额度：" + qty + " > " + quota));
                }
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                        Map.of("quotaPassed", true), null));
            }
            if (secondBlocker.get()) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                        Map.of(), "后置监听器阻断"));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("done", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            persistedLogs.add(inv.getArgument(0));
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_quota", "APPROVAL", "额度审批", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                                "endpointCode", "ep-quota-check", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                                "endpointCode", "ep-post-check", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        UUID taskId = UUID.randomUUID();

        // 1. 首次提交：quota=10, quantity=5 -> 第一监听器通过，第二监听器拦截
        Map<String, Object> vars1 = new LinkedHashMap<>();
        vars1.put("quota", 10);
        vars1.put("businessWriteback", Map.of("ORD-1", Map.of("writebackAt", "2026-12-30T10:00:00+08:00")));
        assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        vars1, taskId.toString())));
        assertEquals(1, qtyCalls.get());

        // 2. 仅 writebackAt 时间戳变化、quota 仍为 10：解除后置阻断后应命中缓存不重复调用
        secondBlocker.set(false);
        Map<String, Object> varsSameQuota = new LinkedHashMap<>();
        varsSameQuota.put("quota", 10);
        varsSameQuota.put("businessWriteback", Map.of("ORD-1", Map.of("writebackAt", "2026-12-30T10:05:00+08:00")));
        Map<String, Object> reused = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                varsSameQuota, taskId.toString()));
        assertEquals(1, qtyCalls.get());
        assertEquals(true, reused.get("quotaPassed"));

        // 3. 并行分支将 quota 从 10 降为 2：原审批重试绝不能复用旧校验，必须重新调用并拦截
        Map<String, Object> varsLowerQuota = new LinkedHashMap<>();
        varsLowerQuota.put("quota", 2);
        BusinessException blocked = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        varsLowerQuota, taskId.toString())));
        assertEquals("workflow.listener.blocked", blocked.getMessageCode());
        assertEquals(2, qtyCalls.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rejectsLegacyFailedLogAfterAutoResumeSucceededWithNewEventId() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        UUID instId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID failedLogId = UUID.randomUUID();

        WfListenerLogEntity oldFailed = new WfListenerLogEntity();
        oldFailed.setId(failedLogId);
        oldFailed.setTenantId("t1");
        oldFailed.setInstanceId(instId);
        oldFailed.setNodeId("appr_1");
        oldFailed.setEventId("legacy-event-id-old");
        oldFailed.setEventType("TASK_APPROVED");
        oldFailed.setTargetType("INTEGRATION");
        oldFailed.setEndpointCode("ep-sync");
        oldFailed.setExecMode("SYNC");
        oldFailed.setStatus("FAILED");
        oldFailed.setRequestPayload("{\"eventId\":\"legacy-event-id-old\",\"taskId\":\"" + taskId + "\"}");
        persistedLogs.add(oldFailed);

        WfListenerLogEntity newSucceeded = new WfListenerLogEntity();
        newSucceeded.setId(UUID.randomUUID());
        newSucceeded.setTenantId("t1");
        newSucceeded.setInstanceId(instId);
        newSucceeded.setNodeId("appr_1");
        newSucceeded.setEventId("new-event-id-with-digest");
        newSucceeded.setEventType("TASK_APPROVED");
        newSucceeded.setTargetType("INTEGRATION");
        newSucceeded.setEndpointCode("ep-sync");
        newSucceeded.setExecMode("SYNC");
        newSucceeded.setStatus("SUCCESS");
        newSucceeded.setRequestPayload("{\"eventId\":\"new-event-id-with-digest\",\"taskId\":\"" + taskId + "\"}");
        newSucceeded.setResponsePayload("{\"success\":true,\"variables\":{}}");
        persistedLogs.add(newSucceeded);

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(oldFailed);
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            if (values.contains("legacy-event-id-old")) {
                return List.of();
            }
            return persistedLogs.stream().filter(e -> values.contains(e.getStatus())).toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", failedLogId));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.log_already_succeeded", ex.getMessageCode());
        org.mockito.Mockito.verifyNoInteractions(integrationClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_doesNotReuseTruncatedLegacyTaskApprovedLogWhenVariablesChanged() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            Map<String, Object> vars = (Map<String, Object>) req.params().get("variables");
            int quota = ((Number) vars.get("quota")).intValue();
            int qty = ((Number) req.params().get("quantity")).intValue();
            if (qty > quota) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                        Map.of(), "超出可用额度"));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("reinvoked", true), null));
        });
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID instId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        String bigNote = "N".repeat(22_000);
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setBizKey("BIZ-1");
        inst.setFlowCode("FLOW-1");
        inst.setFlowName("流程1");
        inst.setFormData("{\"quantity\":5,\"note\":\"" + bigNote + "\"}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_legacy_task", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "ep-task", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String legacySeed = String.join("|",
                "t1", instId.toString(), "appr_legacy_task", taskId.toString(),
                "TASK_APPROVED", "INTEGRATION", "", "", "ep-task", "0");
        String legacyEventId = UUID.nameUUIDFromBytes(legacySeed.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();

        // 构造旧版在 variables 之前就被截断的 requestPayload（长度 20,000 + ...(truncated)）与完好响应
        Map<String, Object> orderedForm = new LinkedHashMap<>();
        orderedForm.put("quantity", 5);
        orderedForm.put("note", bigNote);
        com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent fullLegacyEvent =
                new com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent(
                        legacyEventId, "TASK_APPROVED", "t1", "", instId.toString(),
                        "BIZ-1", "FLOW-1", "流程1", "appr_legacy_task", "审批", "APPROVAL",
                        taskId.toString(), "u1", "审批人", "同意",
                        orderedForm, Map.of("quota", 10), Map.of()
                );
        String fullJson = objectMapper.writeValueAsString(fullLegacyEvent);
        WfListenerLogEntity legacyLog = new WfListenerLogEntity();
        legacyLog.setId(UUID.randomUUID());
        legacyLog.setTenantId("t1");
        legacyLog.setInstanceId(instId);
        legacyLog.setNodeId("appr_legacy_task");
        legacyLog.setEventId(legacyEventId);
        legacyLog.setEventType("TASK_APPROVED");
        legacyLog.setTargetType("INTEGRATION");
        legacyLog.setEndpointCode("ep-task");
        legacyLog.setStatus("SUCCESS");
        legacyLog.setRequestPayload(fullJson.substring(0, 20_000) + "...(truncated)");
        legacyLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromLegacyTask\":\"yes\"}}");
        persistedLogs.add(legacyLog);

        // 并行分支将额度从 10 降到 2 后重提：旧请求因截断丢失了 variables，绝不能仅凭前缀复用过期校验，必须重新调用并拦截
        Map<String, Object> updatedVars = new LinkedHashMap<>();
        updatedVars.put("quota", 2);
        BusinessException blocked = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        updatedVars, taskId.toString())));
        assertEquals("workflow.listener.blocked", blocked.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_blocksNewEventIdWhenSameScopeSlotHasUnconfirmedInProgressLog() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("ok", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setEventType(src.getEventType());
            copy.setTargetType(src.getTargetType());
            copy.setTargetService(src.getTargetService());
            copy.setHandlerCode(src.getHandlerCode());
            copy.setEndpointCode(src.getEndpointCode());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doThrow(new RuntimeException("simulated db failure on log update"))
                .when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()))
                    .filter(e -> values.contains(e.getEventId())
                            || (values.contains(e.getInstanceId()) && values.contains(e.getEndpointCode())))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_wal_var", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "ep-deduct", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        UUID taskId = UUID.randomUUID();

        // 1. 首次提交：外部调用成功但更新 SUCCESS 日志失败，留下 IN_PROGRESS 记录
        Map<String, Object> vars1 = new LinkedHashMap<>();
        vars1.put("quota", 10);
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                vars1, taskId.toString()));
        assertEquals(1, invokeCount.get());

        // 2. 并行分支更新变量 quota=8 后重提：算出新 eventId，但同作用域同槽位仍存在 IN_PROGRESS，必须 fail-closed 阻断
        Map<String, Object> vars2 = new LinkedHashMap<>();
        vars2.put("quota", 8);
        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        vars2, taskId.toString())));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", ex.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_rejectsInProgressLogFailClosed() {
        UUID logId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        WfListenerLogEntity inProgress = new WfListenerLogEntity();
        inProgress.setId(logId);
        inProgress.setTenantId("t1");
        inProgress.setInstanceId(instId);
        inProgress.setNodeId("appr_1");
        inProgress.setEventId("evt-in-progress-1");
        inProgress.setEventType("TASK_APPROVED");
        inProgress.setTargetType("INTEGRATION");
        inProgress.setEndpointCode("ep-sync");
        inProgress.setExecMode("SYNC");
        inProgress.setStatus("IN_PROGRESS");
        inProgress.setRequestPayload("{\"eventId\":\"evt-in-progress-1\"}");

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inProgress);

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", ex.getMessageCode());
        org.mockito.Mockito.verifyNoInteractions(integrationClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_reusesPreviousTwoPartDigestSucceededLogAfterUpgrade() throws Exception {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("reinvoked", true), null));
        });
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID instId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_upgrade", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "ep-upgrade", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));

        // 模拟上一版「表单 + 审批意见」两段指纹生成的 SUCCESS 日志
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        String twoPartDigest = java.util.HexFormat.of().formatHex(
                md.digest("{\"quantity\":5}\n同意".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String twoPartSeed = String.join("|",
                "t1", instId.toString(), "appr_upgrade", taskId.toString(),
                "TASK_APPROVED", "INTEGRATION", "", "", "ep-upgrade", "0", twoPartDigest);
        String twoPartEventId = UUID.nameUUIDFromBytes(
                twoPartSeed.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();

        WfListenerLogEntity prevLog = new WfListenerLogEntity();
        prevLog.setId(UUID.randomUUID());
        prevLog.setTenantId("t1");
        prevLog.setInstanceId(instId);
        prevLog.setNodeId("appr_upgrade");
        prevLog.setEventId(twoPartEventId);
        prevLog.setEventType("TASK_APPROVED");
        prevLog.setTargetType("INTEGRATION");
        prevLog.setEndpointCode("ep-upgrade");
        prevLog.setStatus("SUCCESS");
        prevLog.setRequestPayload(
                "{\"eventId\":\"" + twoPartEventId + "\",\"comment\":\"同意\","
                        + "\"formData\":{\"quantity\":5},\"variables\":{\"quota\":10}}");
        prevLog.setResponsePayload("{\"success\":true,\"variables\":{\"fromTwoPart\":\"ok\"}}");
        persistedLogs.add(prevLog);

        // 1. 升级后表单、变量与意见均未变：命中上一版两段指纹 SUCCESS 日志，绝不重复外调
        Map<String, Object> sameVars = new LinkedHashMap<>();
        sameVars.put("quota", 10);
        Map<String, Object> reused = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                sameVars, taskId.toString()));
        assertEquals(0, invokeCount.get());
        assertEquals("ok", reused.get("fromTwoPart"));

        // 2. 变量变更后（quota 变为 2）：不能复用上一版日志，必须重新外调
        Map<String, Object> changedVars = new LinkedHashMap<>();
        changedVars.put("quota", 2);
        Map<String, Object> reinvoked = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                changedVars, taskId.toString()));
        assertEquals(1, invokeCount.get());
        assertEquals(true, reinvoked.get("reinvoked"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_allowsRetryingSecondFailedListenerSharingSameEndpointWithFirstSucceeded() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        UUID instId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID secondFailedId = UUID.randomUUID();

        WfListenerLogEntity firstSucceeded = new WfListenerLogEntity();
        firstSucceeded.setId(UUID.randomUUID());
        firstSucceeded.setTenantId("t1");
        firstSucceeded.setInstanceId(instId);
        firstSucceeded.setNodeId("appr_dual");
        firstSucceeded.setEventId("evt-spec-0");
        firstSucceeded.setEventType("TASK_APPROVED");
        firstSucceeded.setTargetType("INTEGRATION");
        firstSucceeded.setEndpointCode("ep-shared");
        firstSucceeded.setExecMode("SYNC");
        firstSucceeded.setStatus("SUCCESS");
        firstSucceeded.setRequestPayload(
                "{\"eventId\":\"evt-spec-0\",\"eventType\":\"TASK_APPROVED\",\"taskId\":\"" + taskId + "\","
                        + "\"extraParams\":{\"phase\":\"first\"}}");
        firstSucceeded.setResponsePayload("{\"success\":true,\"variables\":{}}");
        persistedLogs.add(firstSucceeded);

        WfListenerLogEntity secondFailed = new WfListenerLogEntity();
        secondFailed.setId(secondFailedId);
        secondFailed.setTenantId("t1");
        secondFailed.setInstanceId(instId);
        secondFailed.setNodeId("appr_dual");
        secondFailed.setEventId("evt-spec-1");
        secondFailed.setEventType("TASK_APPROVED");
        secondFailed.setTargetType("INTEGRATION");
        secondFailed.setEndpointCode("ep-shared");
        secondFailed.setExecMode("SYNC");
        secondFailed.setStatus("FAILED");
        secondFailed.setRequestPayload(
                "{\"eventId\":\"evt-spec-1\",\"eventType\":\"TASK_APPROVED\",\"taskId\":\"" + taskId + "\","
                        + "\"extraParams\":{\"phase\":\"second\"}}");
        persistedLogs.add(secondFailed);

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(secondFailed);
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            if (values.contains("evt-spec-1")) {
                return List.of();
            }
            return persistedLogs.stream().filter(e -> values.contains(e.getStatus())).toList();
        });
        when(integrationClient.invoke(any())).thenReturn(R.ok(new IntegrationInvokeResponse(
                UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 8L, "{}",
                Map.of("phaseSecondDone", true), null)));

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfListenerLogEntity retried = dispatcher.retryLog("t1", secondFailedId);
        assertEquals("SUCCESS", retried.getStatus());
        assertEquals(1, retried.getRetryCount());
        org.mockito.Mockito.verify(integrationClient).invoke(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_blocksAutoRetryFailClosedWhenWalUpdateFailedLeavingInProgressLog() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger firstCalls = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-first".equals(req.endpointCode())) {
                firstCalls.incrementAndGet();
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                        Map.of("ok", true), null));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), false, 400, IntegrationProtocol.REST, 5L, "{}",
                    Map.of(), "第二个监听器拦截触发回滚"));
        });
        // 模拟 WAL 预写 IN_PROGRESS 成功落库，但调用完成后更新为 SUCCESS 时数据库异常失败
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doThrow(new RuntimeException("simulated db failure on log update"))
                .when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"amount\":100}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_wal", "APPROVAL", "WAL节点", Map.of(), Map.of(
                "listeners", List.of(
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-first", "execMode", "SYNC", "failurePolicy", "BLOCK"),
                        Map.of("enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                                "endpointCode", "ep-second", "execMode", "SYNC", "failurePolicy", "BLOCK")
                )
        ));
        String execKey = UUID.randomUUID().toString();

        // 1. 首次执行：第一个监听器外部调用成功但更新 SUCCESS 日志失败（库中保留 IN_PROGRESS），随后第二个监听器阻断回滚
        BusinessException firstEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execKey)));
        assertEquals("workflow.listener.blocked", firstEx.getMessageCode());
        assertEquals(1, firstCalls.get());

        // 2. 自动续跑：检测到 IN_PROGRESS 预写日志，必须按 fail-closed 抛出不确定异常，绝不重复调用第一个监听器
        BusinessException uncertainEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execKey)));
        assertEquals(409, uncertainEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", uncertainEx.getMessageCode());
        assertEquals(1, firstCalls.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void reconcileInProgressLog_unblocksAutoResumeOnSuccessAndAllowsRetryOnFailed() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 6L, "{}",
                    Map.of("reinvokedAfterFailedReconcile", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity updated = inv.getArgument(0);
            persistedLogs.removeIf(e -> e.getId().equals(updated.getId()));
            persistedLogs.add(updated);
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream().filter(e -> values.contains(e.getId())).findFirst().orElse(null);
        });
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()))
                    .filter(e -> values.contains(e.getEventId())
                            || (values.contains(e.getInstanceId()) && values.contains(e.getEndpointCode())))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        UUID instId = UUID.randomUUID();
        String execKey = UUID.randomUUID().toString();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("t1");
        inst.setFormData("{\"amount\":100}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_rec", "APPROVAL", "对账节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-rec", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));

        // 1. 构造一条停留在 IN_PROGRESS 的未确认日志（匹配无指纹/当前执行作用域）
        String legacyEventId = UUID.nameUUIDFromBytes(String.join("|",
                "t1", instId.toString(), "appr_rec", execKey,
                "NODE_COMPLETE", "INTEGRATION", "", "", "ep-rec", "0").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        WfListenerLogEntity inProgress = new WfListenerLogEntity();
        inProgress.setId(UUID.randomUUID());
        inProgress.setTenantId("t1");
        inProgress.setInstanceId(instId);
        inProgress.setNodeId("appr_rec");
        inProgress.setEventId(legacyEventId);
        inProgress.setEventType("NODE_COMPLETE");
        inProgress.setTargetType("INTEGRATION");
        inProgress.setEndpointCode("ep-rec");
        inProgress.setExecMode("SYNC");
        inProgress.setStatus("IN_PROGRESS");
        inProgress.setRequestPayload("{\"eventId\":\"" + legacyEventId + "\",\"formData\":{\"amount\":100},\"variables\":{},\"comment\":\"\"}");
        persistedLogs.add(inProgress);

        // 2. 人工核实为 SUCCESS 并登记外部确认变量 -> 自动续跑直接恢复变量且不重调外部接口
        WfListenerLogEntity reconciledSuccess = dispatcher.reconcileInProgressLog(
                "t1",
                inProgress.getId(),
                new com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest(
                        "SUCCESS", Map.of("receiptNo", "EXT-OK-1"), "已核对外部系统入账成功")
        );
        assertEquals("SUCCESS", reconciledSuccess.getStatus());
        Map<String, Object> resumedVars = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                new LinkedHashMap<>(), execKey));
        assertEquals("EXT-OK-1", resumedVars.get("receiptNo"));
        assertEquals(0, invokeCount.get());

        // 3. 已结案为 SUCCESS 的日志禁止再次对账
        BusinessException statusEx = assertThrows(BusinessException.class, () -> dispatcher.reconcileInProgressLog(
                "t1", inProgress.getId(),
                new com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest("FAILED", null, "误操作")));
        assertEquals(409, statusEx.getCode());
        assertEquals("workflow.listener.reconcile_status_not_allowed", statusEx.getMessageCode());

        // 4. 另一条 IN_PROGRESS 日志人工核实为 FAILED 后，允许运维安全调用 retryLog 重新外调
        WfListenerLogEntity inProgress2 = new WfListenerLogEntity();
        inProgress2.setId(UUID.randomUUID());
        inProgress2.setTenantId("t1");
        inProgress2.setInstanceId(UUID.randomUUID());
        inProgress2.setNodeId("appr_rec_2");
        inProgress2.setEventId("evt-rec-fail-1");
        inProgress2.setEventType("NODE_COMPLETE");
        inProgress2.setTargetType("INTEGRATION");
        inProgress2.setEndpointCode("ep-rec-2");
        inProgress2.setExecMode("SYNC");
        inProgress2.setStatus("IN_PROGRESS");
        inProgress2.setRequestPayload("{\"eventId\":\"evt-rec-fail-1\",\"eventType\":\"NODE_COMPLETE\"}");
        persistedLogs.add(inProgress2);

        WfListenerLogEntity reconciledFailed = dispatcher.reconcileInProgressLog(
                "t1", inProgress2.getId(),
                new com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest("FAILED", null, "外部确认未收到请求"));
        assertEquals("FAILED", reconciledFailed.getStatus());

        WfListenerLogEntity retried = dispatcher.retryLog("t1", inProgress2.getId());
        assertEquals("SUCCESS", retried.getStatus());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryLog_writesInProgressWalBeforeExternalCallSoLogUpdateFailureBlocksSecondCall() {
        UUID logId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        java.util.concurrent.atomic.AtomicInteger updateCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        java.util.concurrent.atomic.AtomicReference<String> persistedStatus =
                new java.util.concurrent.atomic.AtomicReference<>("FAILED");
        java.util.concurrent.atomic.AtomicInteger persistedRetryCount =
                new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.function.Supplier<WfListenerLogEntity> loadRowFromDb = () -> {
            WfListenerLogEntity row = new WfListenerLogEntity();
            row.setId(logId);
            row.setTenantId("t1");
            row.setInstanceId(instId);
            row.setNodeId("appr_retry_wal");
            row.setEventId("evt-retry-wal-1");
            row.setEventType("TASK_APPROVED");
            row.setTargetType("INTEGRATION");
            row.setEndpointCode("ep-retry-wal");
            row.setExecMode("SYNC");
            row.setStatus(persistedStatus.get());
            row.setRetryCount(persistedRetryCount.get());
            row.setRequestPayload("{\"eventId\":\"evt-retry-wal-1\",\"eventType\":\"TASK_APPROVED\"}");
            return row;
        };

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv -> loadRowFromDb.get());
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            WfListenerLogEntity row = loadRowFromDb.get();
            return (values.contains(row.getStatus()) && values.contains(row.getEventId()))
                    ? List.of(row)
                    : List.of();
        });
        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("ok", true), null));
        });
        // 第一次更新（预写 IN_PROGRESS）成功落库；第二次更新（写终态 SUCCESS）模拟数据库故障失败
        org.mockito.Mockito.doAnswer(inv -> {
            int n = updateCalls.incrementAndGet();
            WfListenerLogEntity arg = inv.getArgument(0);
            if (n == 1) {
                persistedStatus.set(arg.getStatus());
                persistedRetryCount.set(arg.getRetryCount());
                return null;
            }
            throw new RuntimeException("simulated db error after external call succeeded");
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );

        // 1. 首次手工重试：外调成功但写回终态失败 -> 抛 409 且库中状态保留 IN_PROGRESS
        BusinessException firstEx = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, firstEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", firstEx.getMessageCode());
        assertEquals("IN_PROGRESS", persistedStatus.get());
        assertEquals(1, invokeCount.get());

        // 2. 再次手工重试：因库中保留 IN_PROGRESS，直接被 409 拦截，绝不发起第二次外调
        BusinessException secondEx = assertThrows(BusinessException.class, () -> dispatcher.retryLog("t1", logId));
        assertEquals(409, secondEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", secondEx.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_checksInProgressBeforeReusingOlderSucceededLog() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicBoolean failLogUpdate = new java.util.concurrent.atomic.AtomicBoolean(false);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("ok", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setEventType(src.getEventType());
            copy.setTargetType(src.getTargetType());
            copy.setTargetService(src.getTargetService());
            copy.setHandlerCode(src.getHandlerCode());
            copy.setEndpointCode(src.getEndpointCode());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            if (failLogUpdate.get()) {
                throw new RuntimeException("simulated db error on second submission");
            }
            WfListenerLogEntity src = inv.getArgument(0);
            persistedLogs.stream().filter(e -> e.getId().equals(src.getId())).findFirst().ifPresent(existing -> {
                existing.setStatus(src.getStatus());
                existing.setResponsePayload(src.getResponsePayload());
            });
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()))
                    .filter(e -> values.contains(e.getEventId())
                            || (values.contains(e.getInstanceId()) && values.contains(e.getEndpointCode())))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"quantity\":5}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_order", "APPROVAL", "审批", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "TASK_APPROVED", "targetType", "INTEGRATION",
                        "endpointCode", "ep-order", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        UUID taskId = UUID.randomUUID();

        // 1. 第一次提交输入 A（quantity=5）成功落库 SUCCESS
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                new LinkedHashMap<>(), taskId.toString()));
        assertEquals(1, invokeCount.get());

        // 2. 第二次修改输入 B（quantity=8）提交，外调成功但写库失败留下 IN_PROGRESS
        failLogUpdate.set(true);
        inst.setFormData("{\"quantity\":8}");
        dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                new LinkedHashMap<>(), taskId.toString()));
        assertEquals(2, invokeCount.get());

        // 3. 改回第一次的输入 A（quantity=5）重提：必须优先检出未确认的 IN_PROGRESS 并抛 409，绝不能复用第一次 SUCCESS 跳过核实
        inst.setFormData("{\"quantity\":5}");
        BusinessException ex = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.TASK_APPROVED, taskId, "u1", "审批人", "同意",
                        new LinkedHashMap<>(), taskId.toString())));
        assertEquals(409, ex.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", ex.getMessageCode());
        assertEquals(2, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_keepsInProgressOnExternalTimeoutAndDoesNotAutoReinvoke() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger invokeCount = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            invokeCount.incrementAndGet();
            throw new org.springframework.web.client.ResourceAccessException(
                    "I/O error on POST request", new java.net.SocketTimeoutException("Read timed out"));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setEventType(src.getEventType());
            copy.setTargetType(src.getTargetType());
            copy.setTargetService(src.getTargetService());
            copy.setHandlerCode(src.getHandlerCode());
            copy.setEndpointCode(src.getEndpointCode());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            persistedLogs.stream().filter(e -> e.getId().equals(src.getId())).findFirst().ifPresent(existing -> {
                existing.setStatus(src.getStatus());
                existing.setErrorMessage(src.getErrorMessage());
                existing.setDurationMs(src.getDurationMs());
            });
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{\"amount\":100}");
        inst.setVariables("{}");

        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("appr_timeout", "APPROVAL", "超时节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-timeout", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String execKey = UUID.randomUUID().toString();

        // 1. 首次调用遇到读超时：日志保留 IN_PROGRESS，直接抛 409 不确定异常
        BusinessException firstEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execKey)));
        assertEquals(409, firstEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", firstEx.getMessageCode());
        assertEquals(1, persistedLogs.size());
        assertEquals("IN_PROGRESS", persistedLogs.getFirst().getStatus());
        assertEquals(1, invokeCount.get());

        // 2. 自动续跑：检测到 IN_PROGRESS，直接抛 409 拦截，绝不再次发送同一事件
        BusinessException secondEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execKey)));
        assertEquals(409, secondEx.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", secondEx.getMessageCode());
        assertEquals(1, invokeCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatch_keepsInProgressOnHttp502AndMarksFailedOnConnectionRefused() {
        java.util.List<WfListenerLogEntity> persistedLogs = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger calls502 = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger callsRefused = new java.util.concurrent.atomic.AtomicInteger(0);

        when(integrationClient.invoke(any())).thenAnswer(inv -> {
            com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest req = inv.getArgument(0);
            if ("ep-502".equals(req.endpointCode())) {
                calls502.incrementAndGet();
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 502, IntegrationProtocol.REST, 10L, "",
                        Map.of(), "外部接口返回异常状态（HTTP 502）"));
            }
            if (callsRefused.incrementAndGet() == 1) {
                return R.ok(new IntegrationInvokeResponse(
                        UUID.randomUUID(), false, 0, IntegrationProtocol.REST, 5L, "",
                        Map.of(), "外部 REST 接口连接被拒绝或目标地址不可达"));
            }
            return R.ok(new IntegrationInvokeResponse(
                    UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 5L, "{}",
                    Map.of("recovered", true), null));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            WfListenerLogEntity copy = new WfListenerLogEntity();
            copy.setId(src.getId());
            copy.setTenantId(src.getTenantId());
            copy.setEventId(src.getEventId());
            copy.setInstanceId(src.getInstanceId());
            copy.setNodeId(src.getNodeId());
            copy.setEventType(src.getEventType());
            copy.setTargetType(src.getTargetType());
            copy.setEndpointCode(src.getEndpointCode());
            copy.setStatus(src.getStatus());
            copy.setRequestPayload(src.getRequestPayload());
            copy.setResponsePayload(src.getResponsePayload());
            persistedLogs.add(copy);
            return null;
        }).when(logService).saveInNewTransaction(any(WfListenerLogEntity.class));
        org.mockito.Mockito.doAnswer(inv -> {
            WfListenerLogEntity src = inv.getArgument(0);
            persistedLogs.stream().filter(e -> e.getId().equals(src.getId())).findFirst().ifPresent(existing -> {
                existing.setStatus(src.getStatus());
                existing.setResponsePayload(src.getResponsePayload());
                existing.setErrorMessage(src.getErrorMessage());
            });
            return null;
        }).when(logService).updateInNewTransaction(any(WfListenerLogEntity.class));
        when(logMapper.selectList(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<WfListenerLogEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            java.util.Collection<Object> values = wrapper.getParamNameValuePairs().values();
            return persistedLogs.stream()
                    .filter(e -> values.contains(e.getStatus()) && values.contains(e.getEventId()))
                    .toList();
        });

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper
        );
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setFormData("{}");
        inst.setVariables("{}");

        // 1. HTTP 502 属于网关转发不确定态：必须保留 IN_PROGRESS 且抛 409，自动续跑绝不重调
        WorkflowGraph.WorkflowNode node502 = new WorkflowGraph.WorkflowNode("appr_502", "APPROVAL", "502节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-502", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String exec502 = UUID.randomUUID().toString();
        BusinessException ex502 = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, node502, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), exec502)));
        assertEquals(409, ex502.getCode());
        assertEquals("workflow.listener.execution_outcome_uncertain", ex502.getMessageCode());
        assertEquals("IN_PROGRESS", persistedLogs.getFirst().getStatus());
        assertEquals(1, calls502.get());

        // 2. 连接被拒绝属于请求未送达的确定失败：记为 FAILED，服务恢复后允许自动重试成功
        WorkflowGraph.WorkflowNode nodeRefused = new WorkflowGraph.WorkflowNode("appr_refused", "APPROVAL", "拒连节点", Map.of(), Map.of(
                "listeners", List.of(Map.of(
                        "enabled", true, "eventType", "NODE_COMPLETE", "targetType", "INTEGRATION",
                        "endpointCode", "ep-refused", "execMode", "SYNC", "failurePolicy", "BLOCK"
                ))
        ));
        String execRefused = UUID.randomUUID().toString();
        BusinessException refusedEx = assertThrows(BusinessException.class, () -> dispatcher.dispatch(
                new WorkflowListenerDispatcher.ListenerTriggerContext(
                        inst, nodeRefused, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                        new LinkedHashMap<>(), execRefused)));
        assertEquals("workflow.listener.blocked", refusedEx.getMessageCode());
        assertEquals("FAILED", persistedLogs.getLast().getStatus());

        Map<String, Object> retriedVars = dispatcher.dispatch(new WorkflowListenerDispatcher.ListenerTriggerContext(
                inst, nodeRefused, WorkflowListenerEventType.NODE_COMPLETE, null, "u1", "审批人", "",
                new LinkedHashMap<>(), execRefused));
        assertEquals(true, retriedVars.get("recovered"));
        assertEquals(2, callsRefused.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void reconcileInProgressLog_enforcesInstanceDataScopeWhenUserContextPresent() {
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                org.mockito.Mockito.mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        UUID logId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        UUID otherOrgId = UUID.randomUUID();
        UUID myOrgId = UUID.randomUUID();

        WfListenerLogEntity inProgress = new WfListenerLogEntity();
        inProgress.setId(logId);
        inProgress.setTenantId("t1");
        inProgress.setInstanceId(instId);
        inProgress.setNodeId("appr_scope");
        inProgress.setEventId("evt-scope-1");
        inProgress.setEventType("NODE_COMPLETE");
        inProgress.setTargetType("INTEGRATION");
        inProgress.setEndpointCode("ep-scope");
        inProgress.setStatus("IN_PROGRESS");

        WfInstanceEntity otherDeptInstance = new WfInstanceEntity();
        otherDeptInstance.setId(instId);
        otherDeptInstance.setTenantId("t1");
        otherDeptInstance.setOrgId(otherOrgId);
        otherDeptInstance.setStarterId("other-user");

        when(logMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(inProgress);
        when(instanceMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(otherDeptInstance);

        WorkflowListenerDispatcher dispatcher = new WorkflowListenerDispatcher(
                loopbackBuilder(), discoveryClient, integrationClient, logMapper, logService, objectMapper,
                instanceMapper, null
        );
        com.cudx.cloud.common.security.UserContext selfOnlyUser = new com.cudx.cloud.common.security.UserContext(
                "u-self", "self-user", "t1",
                java.util.Set.of("USER"),
                java.util.Set.of("workflow:action:reconcile"),
                false,
                myOrgId.toString(),
                "测试部门",
                com.cudx.cloud.common.security.DataScopeType.SELF,
                java.util.Set.of(myOrgId.toString())
        );
        com.cudx.cloud.common.security.UserContextHolder.set(selfOnlyUser);
        try {
            BusinessException forbidden = assertThrows(BusinessException.class, () -> dispatcher.reconcileInProgressLog(
                    "t1", logId,
                    new com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest("SUCCESS", Map.of(), "越权核实")));
            assertEquals(403, forbidden.getCode());
            org.mockito.Mockito.verifyNoInteractions(logService);
        } finally {
            com.cudx.cloud.common.security.UserContextHolder.clear();
        }
    }
}
