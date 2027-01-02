package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.workflow.ai.WorkflowAiCitation;
import com.cudx.cloud.api.workflow.ai.WorkflowAiExecutionClient;
import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeRequest;
import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeResponse;
import com.cudx.cloud.api.workflow.ai.WorkflowAiToolCall;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import com.cudx.cloud.workflow.listener.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.engine.WorkflowParticipantResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.engine.spi.RemoteAgentRuntimeAiInvoker;
import com.cudx.cloud.workflow.engine.spi.WorkflowAiInvoker;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.mapper.WfCcRecordMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AiRagNodeExecutor}、{@link ApprovalNodeExecutor}、{@link CcNodeExecutor}、
 * {@link HttpNodeExecutor}、{@link StartNodeExecutor}、{@link EndNodeExecutor} 与
 * {@link RemoteAgentRuntimeAiInvoker} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowNodeExecutorsAndSpiTest {

    private static HttpServer server;
    private static int serverPort;

    @Mock
    private WfTaskMapper taskMapper;
    @Mock
    private WfCcRecordMapper ccRecordMapper;
    @Mock
    private NoticeSender noticeSender;
    @Mock
    private WorkflowParticipantResolver participantResolver;
    @Mock
    private WorkflowListenerDispatcher listenerDispatcher;
    @Mock
    private ObjectProvider<InternalAuthSigner> signerProvider;
    @Mock
    private InternalAuthSigner signer;
    @Mock
    private WorkflowAiExecutionClient aiExecutionClient;
    @Mock
    private WfInstanceMapper instanceMapper;
    @Mock
    private WfDefinitionMapper definitionMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TemplateExpressionResolver expressionResolver = new TemplateExpressionResolver();

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/search/docs", ex -> writeJson(ex, 200,
                "{\"code\":0,\"data\":[{\"docTitle\":\"差旅制度\",\"snippet\":\"报销上限500\",\"score\":0.91}]}"));
        server.createContext("/webhook/json", ex -> writeJson(ex, 200, "{\"ok\":true,\"orderNo\":\"ORD-1\"}"));
        server.createContext("/webhook/text", ex -> {
            byte[] bytes = "plain-ok".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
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

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        AuditRequestContextHolder.clear();
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private RestClient.Builder loopbackBuilder() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) throws IOException {
                String pathAndQuery = uri.getRawPath() + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
                return super.createRequest(URI.create("http://127.0.0.1:" + serverPort + pathAndQuery), httpMethod);
            }
        };
        return RestClient.builder().requestFactory(factory);
    }

    private WfInstanceEntity sampleInstance() {
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("t1");
        inst.setOrgId(UUID.randomUUID());
        inst.setDefinitionId(UUID.randomUUID());
        inst.setFlowCode("TRAVEL");
        inst.setFlowName("差旅报销");
        inst.setTitle("张三的差旅报销");
        inst.setStarterId("starter-1");
        inst.setStarterName("张三");
        return inst;
    }

    @Test
    void shouldExecuteStartAndEndNodeExecutors() {
        StartNodeExecutor startExec = new StartNodeExecutor();
        EndNodeExecutor endExec = new EndNodeExecutor();
        assertEquals(WorkflowNodeType.START, startExec.supportedType());
        assertEquals(WorkflowNodeType.END, endExec.supportedType());

        WfInstanceEntity inst = sampleInstance();
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("start", Map.of("amount", 300));
        WorkflowGraph graph = new WorkflowGraph(List.of(), List.of());
        WfNodeExecutionEntity nodeExec = new WfNodeExecutionEntity();
        nodeExec.setId(UUID.randomUUID());

        NodeExecutionResult startRes = startExec.execute(new NodeExecutionContext(
                inst, graph, new WorkflowGraph.WorkflowNode("s1", "START", "开始", Map.of(), Map.of()), nodeExec, vars));
        assertEquals("starter-1", startRes.output().get("starterId"));
        assertEquals(300, startRes.output().get("amount"));

        NodeExecutionResult endRes = endExec.execute(new NodeExecutionContext(
                inst, graph, new WorkflowGraph.WorkflowNode("e1", "END", "结束", Map.of(), Map.of()), nodeExec, vars));
        assertEquals(Boolean.TRUE, endRes.output().get("completed"));
    }

    @Test
    void shouldExecuteAiRagNodeWithAuthenticatedAndBackgroundHeaders() {
        AiRagNodeExecutor executor = new AiRagNodeExecutor(
                loopbackBuilder(), expressionResolver, objectMapper, signerProvider
        );
        assertEquals(WorkflowNodeType.AI_RAG, executor.supportedType());

        WfInstanceEntity inst = sampleInstance();
        WorkflowGraph graph = new WorkflowGraph(List.of(), List.of());
        WfNodeExecutionEntity nodeExec = new WfNodeExecutionEntity();
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("q", "差旅标准");

        // 空查询模板抛异常
        WorkflowGraph.WorkflowNode badNode = new WorkflowGraph.WorkflowNode("r0", "AI_RAG", "检索", Map.of(), Map.of("queryTemplate", "  "));
        assertThrows(IllegalArgumentException.class, () -> executor.execute(
                new NodeExecutionContext(inst, graph, badNode, nodeExec, vars)));

        // 有用户上下文 + 审计上下文 + 内部签名器
        UserContextHolder.set(new UserContext(
                "u1", "alice", "t1", Set.of("USER"), Set.of("kb:read"), false,
                "org-1", "org-1", DataScopeType.ORG, Set.of("org-1")
        ));
        AuditRequestContextHolder.set(new AuditRequestContext("trace-1", "127.0.0.1", "/api", "sess-1"));
        when(signerProvider.getIfAvailable()).thenReturn(signer);
        when(signer.isEnabled()).thenReturn(true);

        WorkflowGraph.WorkflowNode ragNode = new WorkflowGraph.WorkflowNode("r1", "AI_RAG", "检索", Map.of(), Map.of(
                "queryTemplate", "{{q}}",
                "kbIds", List.of("kb-1"),
                "topK", 3,
                "enableRerank", true
        ));
        NodeExecutionResult res = executor.execute(new NodeExecutionContext(inst, graph, ragNode, nodeExec, vars));
        assertEquals(1, res.output().get("count"));
        assertTrue(String.valueOf(res.output().get("contextText")).contains("报销上限500"));
        verify(signer).signHeaders(any());

        // 后台无用户上下文时回退到实例发起人 SELF 权限
        UserContextHolder.clear();
        AuditRequestContextHolder.clear();
        NodeExecutionResult bgRes = executor.execute(new NodeExecutionContext(inst, graph, ragNode, nodeExec, vars));
        assertEquals(1, bgRes.output().get("count"));
    }

    @Test
    void shouldExecuteApprovalAndCcNodeExecutors() {
        ApprovalNodeExecutor approvalExec = new ApprovalNodeExecutor(
                taskMapper, noticeSender, participantResolver, listenerDispatcher
        );
        CcNodeExecutor ccExec = new CcNodeExecutor(ccRecordMapper, noticeSender, participantResolver);
        assertEquals(WorkflowNodeType.APPROVAL, approvalExec.supportedType());
        assertEquals(WorkflowNodeType.CC, ccExec.supportedType());

        WfInstanceEntity inst = sampleInstance();
        WorkflowGraph graph = new WorkflowGraph(List.of(), List.of());
        WfNodeExecutionEntity nodeExec = new WfNodeExecutionEntity();
        nodeExec.setId(UUID.randomUUID());

        // 依次审批（SEQUENTIAL）：第1人 PENDING，第2人 WAITING_TURN
        WorkflowGraph.WorkflowNode appNode = new WorkflowGraph.WorkflowNode("a1", "APPROVAL", "部门审批", Map.of(), Map.of(
                "approvalMode", "SEQUENTIAL",
                "timeoutHours", new BigDecimal("24.0")
        ));
        when(participantResolver.resolve(inst, appNode.safeConfig(), WorkflowParticipantResolver.TargetKeys.APPROVAL))
                .thenReturn(List.of(
                        new WorkflowParticipantResolver.ResolvedParticipant("u1", "王一"),
                        new WorkflowParticipantResolver.ResolvedParticipant("u2", "王二")
                ));
        NodeExecutionResult appRes = approvalExec.execute(new NodeExecutionContext(inst, graph, appNode, nodeExec, new LinkedHashMap<>()));
        assertEquals("SEQUENTIAL", appRes.output().get("approvalMode"));
        assertEquals(2, appRes.output().get("assigneeCount"));

        ArgumentCaptor<WfTaskEntity> taskCaptor = ArgumentCaptor.forClass(WfTaskEntity.class);
        verify(taskMapper, times(2)).insert(taskCaptor.capture());
        assertEquals("PENDING", taskCaptor.getAllValues().get(0).getStatus());
        assertEquals("WAITING_TURN", taskCaptor.getAllValues().get(1).getStatus());
        assertNotNull(taskCaptor.getAllValues().get(0).getDueAt());

        // 无审批人时安全失败，绝不静默兜底发起人（Wave 1 G1）
        when(participantResolver.resolve(inst, appNode.safeConfig(), WorkflowParticipantResolver.TargetKeys.APPROVAL))
                .thenReturn(List.of());
        NodeExecutionResult missingAssigneeRes = approvalExec.execute(new NodeExecutionContext(inst, graph, appNode, nodeExec, new LinkedHashMap<>()));
        assertEquals(NodeExecutionResult.Action.FAILED, missingAssigneeRes.action());
        assertNotNull(missingAssigneeRes.output().get("error"));

        // 通知发送失败不阻断正常审批任务创建
        when(participantResolver.resolve(inst, appNode.safeConfig(), WorkflowParticipantResolver.TargetKeys.APPROVAL))
                .thenReturn(List.of(new WorkflowParticipantResolver.ResolvedParticipant("u1", "王一")));
        doThrow(new RuntimeException("notify down")).when(noticeSender).send(any());
        NodeExecutionResult notifyFailRes = approvalExec.execute(new NodeExecutionContext(inst, graph, appNode, nodeExec, new LinkedHashMap<>()));
        assertEquals(1, notifyFailRes.output().get("assigneeCount"));

        // 抄送节点：写记录 + 发送通知（容忍通知异常）
        WorkflowGraph.WorkflowNode ccNode = new WorkflowGraph.WorkflowNode("c1", "CC", "抄送财务", Map.of(), Map.of());
        when(participantResolver.resolve(inst, ccNode.safeConfig(), WorkflowParticipantResolver.TargetKeys.CC))
                .thenReturn(List.of(new WorkflowParticipantResolver.ResolvedParticipant("u3", "财务A")));
        NodeExecutionResult ccRes = ccExec.execute(new NodeExecutionContext(inst, graph, ccNode, nodeExec, new LinkedHashMap<>()));
        assertEquals(1, ccRes.output().get("ccCount"));
        verify(ccRecordMapper).insert(any(WfCcRecordEntity.class));
    }

    @Test
    void shouldExecuteHttpNodeExecutorForJsonAndPlainTextAndRejectBadUrl() {
        HttpNodeExecutor httpExec = new HttpNodeExecutor(expressionResolver, objectMapper);
        assertEquals(WorkflowNodeType.HTTP, httpExec.supportedType());

        WfInstanceEntity inst = sampleInstance();
        WorkflowGraph graph = new WorkflowGraph(List.of(), List.of());
        WfNodeExecutionEntity nodeExec = new WfNodeExecutionEntity();
        Map<String, Object> vars = Map.of("token", "abc");

        WorkflowGraph.WorkflowNode badNode = new WorkflowGraph.WorkflowNode("h0", "HTTP", "坏链接", Map.of(), Map.of("url", "ftp://bad"));
        assertThrows(IllegalArgumentException.class, () -> httpExec.execute(
                new NodeExecutionContext(inst, graph, badNode, nodeExec, vars)));

        // POST JSON 响应 + Map headers
        WorkflowGraph.WorkflowNode postNode = new WorkflowGraph.WorkflowNode("h1", "HTTP", "回调", Map.of(), Map.of(
                "url", "http://127.0.0.1:" + serverPort + "/webhook/json",
                "method", "POST",
                "timeoutSeconds", 5,
                "headers", Map.of("X-Token", "{{token}}"),
                "bodyTemplate", "{\"token\":\"{{token}}\"}"
        ));
        NodeExecutionResult postRes = httpExec.execute(new NodeExecutionContext(inst, graph, postNode, nodeExec, vars));
        assertEquals(200, postRes.output().get("statusCode"));
        assertTrue(postRes.output().containsKey("data"));

        // GET 纯文本响应 + JSON 字符串 headers
        WorkflowGraph.WorkflowNode getNode = new WorkflowGraph.WorkflowNode("h2", "HTTP", "查询", Map.of(), Map.of(
                "url", "http://127.0.0.1:" + serverPort + "/webhook/text",
                "method", "GET",
                "headers", "{\"X-Custom\":\"{{token}}\"}"
        ));
        NodeExecutionResult getRes = httpExec.execute(new NodeExecutionContext(inst, graph, getNode, nodeExec, vars));
        assertEquals(200, getRes.output().get("statusCode"));
        assertEquals("plain-ok", getRes.output().get("body"));
    }

    @Test
    void shouldInvokeRemoteAgentRuntimeAiInvokerWithCostAttributionAndErrorHandling() {
        RemoteAgentRuntimeAiInvoker invoker = new RemoteAgentRuntimeAiInvoker(
                aiExecutionClient, instanceMapper, definitionMapper
        );
        WfInstanceEntity inst = sampleInstance();
        UUID costOrgId = UUID.randomUUID();
        WfDefinitionEntity def = new WfDefinitionEntity();
        def.setId(inst.getDefinitionId());
        def.setCostOrgId(costOrgId);

        when(instanceMapper.selectById(inst.getId())).thenReturn(inst);
        when(definitionMapper.selectById(inst.getDefinitionId())).thenReturn(def);

        WorkflowAiInvokeResponse respData = new WorkflowAiInvokeResponse(
                "run-1", "qwen-max", "v2", "审批建议：通过", Map.of("pass", true),
                List.of(new WorkflowAiCitation("制度", "rule.pdf", "snippet", 0.9)),
                List.of(new WorkflowAiToolCall("search", true, 12L, "ok")),
                100L, 50L, 10L, 150L, new BigDecimal("0.012")
        );
        when(aiExecutionClient.invoke(any(WorkflowAiInvokeRequest.class))).thenReturn(R.ok(respData));

        WorkflowAiInvoker.WorkflowAiCommand cmd = new WorkflowAiInvoker.WorkflowAiCommand(
                "LLM", "t1", inst.getId().toString(), null, null, null, null, null,
                "sys", "user", Map.of(), null, List.of(), List.of(), false, true
        );
        WorkflowAiInvoker.WorkflowAiResult result = invoker.invoke(cmd);
        assertEquals("run-1", result.runId());
        assertEquals("审批建议：通过", result.content());
        assertEquals(1, result.citations().size());
        assertEquals(1, result.toolCalls().size());
        assertEquals(150L, result.tokenUsage().get("totalTokens"));

        ArgumentCaptor<WorkflowAiInvokeRequest> reqCaptor = ArgumentCaptor.forClass(WorkflowAiInvokeRequest.class);
        verify(aiExecutionClient).invoke(reqCaptor.capture());
        assertEquals(costOrgId, reqCaptor.getValue().costOrgId());

        // 远程返回错误码时抛 IllegalStateException
        when(aiExecutionClient.invoke(any(WorkflowAiInvokeRequest.class))).thenReturn(R.fail(500, "模型不可用"));
        assertThrows(IllegalStateException.class, () -> invoker.invoke(cmd));
    }
}
