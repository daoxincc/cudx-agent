package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService.EvalCaseInput;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.api.runtime.client.AiExecutionClient;
import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.common.api.R;
import com.sun.net.httpserver.HttpServer;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.AfterEach;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 冻结快照的直连协议与运行时评测结果校验。 */
class RuntimeSnapshotEvalCaseExecutorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final RuntimeSnapshotEvalCaseExecutor direct = new RuntimeSnapshotEvalCaseExecutor(mapper);
    private final ReleaseCandidateBundleEntity bundle = new ReleaseCandidateBundleEntity();
    private final EvalCaseInput input = new EvalCaseInput("id", "question", "OK");
    private HttpServer server;
    private volatile JsonNode body;
    private volatile String authorization;

    /** 释放当前用例的本地端口。 */
    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /**
     * 记录实际发出的请求并按指定内容响应。
     * @param path 预期路径
     * @param response 响应正文
     * @return 服务根地址
     * @throws IOException 服务初始化失败
     */
    private String serve(String path, String response) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            try (exchange) {
                body = mapper.readTree(exchange.getRequestBody());
                authorization = exchange.getRequestHeaders().getFirst("Authorization");
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(exchange.getRequestURI().getPath().equals(path) ? 200 : 404, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * 创建模型快照。
     * @param url 模型地址
     * @param type 协议类型
     * @param params 模型参数
     * @param limit 最大输出长度
     * @return 模型运行配置
     */
    private ModelRuntimeConfig model(String url, ModelProviderType type, Map<String, Object> params, Integer limit) {
        return new ModelRuntimeConfig(null, null, "test", type, url, "test-key", "model", "model",
                ModelType.CHAT, false, false, 4096, params, limit);
    }

    /** 快照或地址缺失时拒绝执行。 */
    @Test
    void incompleteSnapshotFailsClosed() {
        assertFalse(direct.executeCase(bundle, null, input).passed());
        for (String url : new String[]{null, " "}) {
            var result = direct.executeCase(bundle, model(url, ModelProviderType.OLLAMA, Map.of(), null), input);
            assertFalse(result.passed());
            assertTrue(result.reason().contains("配置不完整"));
        }
    }

    /** 智能体参数覆盖模型参数，提示词按快照组合，兼容文本响应。 */
    @Test
    void compatiblePayloadUsesFrozenOverrides() throws IOException {
        String path = "/v1/chat/completions";
        String url = serve(path, "{\"choices\":[{\"text\":\" OK \"}]}") + path + "//";
        var model = model(url, ModelProviderType.OPENAI_COMPATIBLE, Map.of("temperature", 1, "topP", "0.7"), 90);
        var agent = mock(AgentAppRuntimeConfig.class);
        when(agent.systemPrompt()).thenReturn("A {{input}}");
        when(agent.userPromptTemplate()).thenReturn("ask {{input}}");
        when(agent.modelParams()).thenReturn(Map.of("temperature", 0.2, "maxTokens", "32"));
        bundle.setPromptSnapshot("B");
        var result = direct.executeCaseWithRuntimeConfig(bundle, model, agent, input);
        assertTrue(result.passed(), result.reason());
        assertEquals("OK", result.actualOutput());
        assertEquals("Bearer test-key", authorization);
        assertEquals(mapper.readTree("""
                {"model":"model","messages":[{"role":"system","content":"A question\\n\\nB"},
                 {"role":"user","content":"ask question"}],"temperature":0.2,"top_p":0.7,"max_tokens":32}
                """), body);
    }

    /** 本地协议不发送密钥，输出上限回退到快照，使用非流式推理。 */
    @Test
    void localPayloadUsesSnapshotLimit() throws IOException {
        String url = serve("/api/chat", "{\"response\":\"OK\"}") + "/api/chat/";
        var model = model(url, ModelProviderType.OLLAMA, Map.of("temperature", "0.4", "topP", 0.8, "maxTokens", 0), 64);
        assertTrue(direct.executeCase(bundle, model, input).passed());
        assertNull(authorization);
        assertEquals(mapper.readTree("""
                {"model":"model","stream":false,"messages":[{"role":"user","content":"question"}],
                 "options":{"temperature":0.4,"top_p":0.8,"num_predict":64}}
                """), body);
    }

    /** 无效数值不应传给模型，未命中关键词也不能通过。 */
    @Test
    void invalidOptionsAreOmitted() throws IOException {
        String url = serve("/api/chat", "{\"content\":\"different\"}");
        var model = model(url, ModelProviderType.OLLAMA, Map.of("temperature", " ", "topP", "bad", "maxTokens", "x"), null);
        var result = direct.executeCase(bundle, model, new EvalCaseInput("id", null, "OK"));
        assertFalse(result.passed());
        assertEquals("different", result.actualOutput());
        assertFalse(body.has("options"));
        assertFalse(body.at("/messages/0/content").asString().isBlank());
    }

    /**
     * 格式错误、空返回和缺少候选内容都不能算通过。
     * @param response 模型响应
     * @throws IOException 本地服务初始化失败
     */
    @ParameterizedTest
    @ValueSource(strings = {" ", "bad", "{\"choices\":[]}", "{\"choices\":[{}]}"})
    void emptyOutputsFailClosed(String response) throws IOException {
        String url = serve("/chat/completions", response);
        var result = direct.executeCase(bundle, model(url, ModelProviderType.OPENAI_COMPATIBLE, Map.of(), 0), input);
        assertFalse(result.passed());
        assertTrue(result.reason().contains("空内容"));
        assertFalse(body.has("max_tokens"));
    }

    /** 运行时拒绝无断言的普通文本用例，且不调用模型。 */
    @Test
    void noKeywordSkipsRuntimeCall() {
        var client = mock(AiExecutionClient.class);
        var runtime = new RuntimeSnapshotEvalCaseExecutor(mapper, client);
        assertFalse(runtime.executeCase(bundle, null, new EvalCaseInput("k", "hi", null)).passed());
        verifyNoInteractions(client);
    }

    /** 运行时响应缺失、返回失败、正文为空或抛出异常均拒绝通过。 */
    @Test
    void runtimeFailuresNeverPass() {
        var client = mock(AiExecutionClient.class);
        var runtime = new RuntimeSnapshotEvalCaseExecutor(mapper, client);
        var data = mock(AiInvokeResponse.class);
        when(client.invoke(any())).thenReturn(null).thenReturn(R.fail(500, "failed")).thenReturn(R.ok(null))
                .thenReturn(R.ok(data)).thenThrow(new IllegalStateException("offline"));
        for (String reason : List.of("空响应", "failed", "调用失败", "空内容", "offline")) {
            var result = runtime.executeCase(bundle, null, input);
            assertFalse(result.passed());
            assertTrue(result.reason().contains(reason), result.reason());
        }
    }

    /** 命中关键词仍需满足结构约束，带代码围栏的合法对象可解析。 */
    @Test
    void runtimeValidatesRequiredFields() {
        var client = mock(AiExecutionClient.class);
        var runtime = new RuntimeSnapshotEvalCaseExecutor(mapper, client);
        var data = mock(AiInvokeResponse.class);
        when(client.invoke(any())).thenReturn(R.ok(data));
        var json = new EvalCaseInput("id", "question", "OK", Map.of("input", "custom"),
                true, List.of("status"), null, null);
        for (String content : List.of("OK", "{OK}", "{\"x\":\"OK\"}", "{}")) {
            when(data.content()).thenReturn(content);
            assertFalse(runtime.executeCase(bundle, null, json).passed(), content);
        }
        when(data.content()).thenReturn("```json\n{\"status\":\"OK\"}\n```");
        assertTrue(runtime.executeCase(bundle, null, json).passed());
    }

    /**
     * 缺失关键词且不满足纯结构契约时不得发起推理。
     * @throws IOException 启动本地模型服务失败
     */
    @Test
    void invalidAssertionsNeverReachModel() throws IOException {
        String url = serve("/api/chat", "{\"response\":\"OK\"}");
        var snapshot = model(url, ModelProviderType.OLLAMA, Map.of(), null);
        var controlled = new WorkflowAiNodeContractDTO("n", "审批", null, null, true, true, false,
                List.of("status"), "{{input}}");
        for (var invalid : List.of(
                new EvalCaseInput("id", "hi", null),
                new EvalCaseInput("id", "hi", " ", null, true, null),
                new EvalCaseInput("id", "hi", "", null, true, List.of()),
                new EvalCaseInput("id", "hi", "", null, true, List.of("status")),
                new EvalCaseInput("id", "hi", "", null, true, List.of("status"), controlled, "n"))) {
            var outcome = direct.executeCase(bundle, snapshot, invalid);
            assertFalse(outcome.passed());
            assertTrue(outcome.reason().contains("expectedKeyword"));
            assertNull(body);
        }
    }

    /** 普通节点可只校验结构，调用时应透传冻结版本并渲染节点变量。 */
    @Test
    void forwardsFrozenNodeAndUsesStructuredOutput() {
        var client = mock(AiExecutionClient.class);
        var runtime = new RuntimeSnapshotEvalCaseExecutor(mapper, client);
        var agent = mock(AgentAppRuntimeConfig.class);
        when(agent.appCode()).thenReturn("app");
        bundle.setId(UuidV7Util.nextId());
        bundle.setAgentAppVersionId(UuidV7Util.nextId());
        bundle.setModelSnapshotId(UuidV7Util.nextId());
        var node = new WorkflowAiNodeContractDTO("n", "分类", null, "app", false, true, true,
                List.of("status"), "处理 {{input}}", Map.of("source", "{{origin}}"));
        var json = new EvalCaseInput("id", "原文", null, Map.of("origin", "订单"),
                true, node.requiredFields(), node, "n");
        var data = mock(AiInvokeResponse.class);
        when(data.content()).thenReturn("完成");
        when(data.structuredData()).thenReturn(Map.of("status", "OK"));
        when(client.invoke(any())).thenReturn(R.ok(data));
        var result = runtime.executeCaseWithRuntimeConfig(bundle, null, agent, json);
        assertTrue(result.passed(), result.reason());
        var capture = ArgumentCaptor.forClass(AiInvokeRequest.class);
        verify(client).invoke(capture.capture());
        var request = capture.getValue();
        assertEquals("处理 原文", request.userPrompt());
        assertEquals(Map.of("source", "订单"), request.variables());
        assertEquals("app", request.agentAppCode());
        assertTrue(request.outputJson());
        assertTrue(request.enableTools());
        assertEquals(bundle.getId(), request.releaseBundleId());
        assertEquals(bundle.getAgentAppVersionId(), request.agentAppVersionId());
        assertEquals(bundle.getModelSnapshotId(), request.modelSnapshotId());
    }

    /**
     * 普通节点只校验结构时仍必须检查必填字段。
     * @param content 模型输出
     * @throws IOException 启动本地模型服务失败
     */
    @ParameterizedTest
    @ValueSource(strings = {"{\"status\":\"OK\"}", "{\"other\":\"OK\"}", "[]", "{bad}"})
    void verifiesDirectNodeContract(String content) throws IOException {
        String url = serve("/api/chat", mapper.writeValueAsString(Map.of("message", Map.of("content", content))));
        var snapshot = model(url, ModelProviderType.OLLAMA, Map.of(), null);
        var node = new WorkflowAiNodeContractDTO("n", "分类", null, null, false, true, false,
                List.of("status"), "{{input}}");
        var json = new EvalCaseInput("id", "hi", null, null, true, node.requiredFields(), node, "n");
        var result = direct.executeCase(bundle, snapshot, json);
        assertEquals("{\"status\":\"OK\"}".equals(content), result.passed(), result.reason());
        assertEquals(content, result.actualOutput());
        assertTrue(body.at("/messages/0/content").asString().contains("JSON"));
    }
}
