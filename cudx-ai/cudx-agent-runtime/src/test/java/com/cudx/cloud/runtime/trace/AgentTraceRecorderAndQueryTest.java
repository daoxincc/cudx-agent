package com.cudx.cloud.runtime.trace;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.dto.AgentTraceDtos;
import com.cudx.cloud.runtime.entity.AgentTraceRunEntity;
import com.cudx.cloud.runtime.entity.AgentTraceSpanEntity;
import com.cudx.cloud.runtime.enums.TraceSourceScene;
import com.cudx.cloud.runtime.enums.TraceSpanType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.mapper.AgentTraceRunMapper;
import com.cudx.cloud.runtime.mapper.AgentTraceSpanMapper;
import com.cudx.cloud.runtime.service.impl.AgentTraceQueryServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Agent Trace 脱敏截断、异步批量采集与查询树构建单元测试。
 */
class AgentTraceRecorderAndQueryTest {

    private ObjectMapper objectMapper;
    private AgentTraceRunMapper runMapper;
    private AgentTraceSpanMapper spanMapper;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().build();
        runMapper = mock(AgentTraceRunMapper.class);
        spanMapper = mock(AgentTraceSpanMapper.class);
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, AgentTraceRunEntity.class);
        TableInfoHelper.initTableInfo(assistant, AgentTraceSpanEntity.class);
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    void sanitizerShouldRedactSecretsAndTruncateLongText() {
        Map<String, Object> payload = Map.of(
                "apiKey", "sk-1234567890abcdef1234",
                "authorization", "Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig",
                "prompt", "Bearer secretToken12345678 and sk-abcdefghijklmnop"
        );
        String json = TracePayloadSanitizer.toSafeJson(payload, objectMapper);
        assertFalse(json.contains("sk-1234567890abcdef1234"));
        assertFalse(json.contains("secretToken12345678"));
        assertFalse(json.contains("sk-abcdefghijklmnop"));
        assertTrue(json.contains("***REDACTED***"));

        String longText = "a".repeat(600);
        String truncated = TracePayloadSanitizer.sanitizeText(longText, 100);
        assertEquals(100, truncated.length());
        assertTrue(truncated.endsWith("... [truncated]"));
    }

    @Test
    void recorderShouldPersistRunSpansAndFinishSummary() {
        @SuppressWarnings("unchecked")
        ObjectProvider<AgentTraceRunMapper> runProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<AgentTraceSpanMapper> spanProvider = mock(ObjectProvider.class);
        when(runProvider.getIfAvailable()).thenReturn(runMapper);
        when(spanProvider.getIfAvailable()).thenReturn(spanMapper);

        AgentTraceRecorder recorder = new AgentTraceRecorder(runProvider, spanProvider, objectMapper);
        try {
            OffsetDateTime start = OffsetDateTime.now();
            String rootSpanId = recorder.startRun(new AgentTraceRecorder.StartRunCommand(
                    "run-001", "trace-001", "default", null,
                    "u1", "admin", "sess-001", TraceSourceScene.CHAT,
                    null, "cudx-agent", "v1", "p:v1", "qwen2.5", "OLLAMA",
                    "帮我查订单状态", Map.of(), start
            ));
            assertNotNull(rootSpanId);

            recorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                    null, null, "run-001", "trace-001", "default", null,
                    TraceSpanType.TOOL_CALL, "业务工具: 查询订单", TraceStatus.SUCCESS,
                    start.plusNanos(10_000_000L), start.plusNanos(50_000_000L), 40L, null,
                    null, null, 0L, 0L, 0L, BigDecimal.ZERO,
                    "order_query", false, null, null, null,
                    Map.of("orderId", "ORD-100"), Map.of("status", "PAID"), Map.of()
            ));

            recorder.finishRun(new AgentTraceRecorder.FinishRunCommand(
                    "run-001", "cudx-agent", "v1", "p:v1", "qwen2.5", "OLLAMA",
                    TraceStatus.SUCCESS, null, "订单已支付",
                    120L, 520L, 100L, 50L, 10L, new BigDecimal("0.001200"), start.plusSeconds(1)
            ));
            recorder.shutdown();

            verify(runMapper).insert(any(AgentTraceRunEntity.class));
            ArgumentCaptor<AgentTraceSpanEntity> spanCaptor = ArgumentCaptor.forClass(AgentTraceSpanEntity.class);
            verify(spanMapper, atLeast(2)).insert(spanCaptor.capture());
            List<AgentTraceSpanEntity> insertedSpans = spanCaptor.getAllValues();
            assertEquals(TraceSpanType.USER_INPUT.name(), insertedSpans.get(0).getSpanType());
            assertEquals(rootSpanId, insertedSpans.get(1).getParentSpanId());
            verify(runMapper).update(any());
        } finally {
            recorder.shutdown();
        }
    }

    @Test
    void queryServiceShouldBuildSpanTreeAndExportEvalCase() {
        UserContextHolder.set(new UserContext(
                "u1", "admin", "default", Set.of("ADMIN"), Set.of("ai:trace:view", "ai:trace:export"), true,
                UUID.randomUUID().toString(), "HQ", DataScopeType.ALL, Set.of()
        ));

        OffsetDateTime t0 = OffsetDateTime.now();
        AgentTraceRunEntity run = new AgentTraceRunEntity();
        run.setRunId("run-100");
        run.setTenantId("default");
        run.setUserId("u1");
        run.setUsername("admin");
        run.setAgentCode("order-agent");
        run.setModelName("qwen-max");
        run.setStatus(TraceStatus.SUCCESS.name());
        run.setHasError(false);
        run.setHasHitl(false);
        run.setInputPreview("查询订单 10086");
        run.setOutputPreview("订单 10086 已发货");
        run.setTotalDurationMs(800L);
        run.setEstimatedCost(new BigDecimal("0.002500"));
        run.setStartedAt(t0);

        AgentTraceSpanEntity rootSpan = new AgentTraceSpanEntity();
        rootSpan.setSpanId("s-root");
        rootSpan.setRunId("run-100");
        rootSpan.setTenantId("default");
        rootSpan.setSpanType(TraceSpanType.USER_INPUT.name());
        rootSpan.setSpanName("用户输入");
        rootSpan.setStatus(TraceStatus.SUCCESS.name());
        rootSpan.setSeqNo(1);
        rootSpan.setStartedAt(t0);
        rootSpan.setDurationMs(5L);
        rootSpan.setInputPayload("{\"message\":\"查询订单 10086\"}");
        rootSpan.setOutputPayload("{}");
        rootSpan.setMetadata("{}");

        AgentTraceSpanEntity toolSpan = new AgentTraceSpanEntity();
        toolSpan.setSpanId("s-tool");
        toolSpan.setParentSpanId("s-root");
        toolSpan.setRunId("run-100");
        toolSpan.setTenantId("default");
        toolSpan.setSpanType(TraceSpanType.TOOL_CALL.name());
        toolSpan.setSpanName("业务工具: 订单查询");
        toolSpan.setStatus(TraceStatus.SUCCESS.name());
        toolSpan.setToolName("order_query");
        toolSpan.setSeqNo(2);
        toolSpan.setStartedAt(t0.plusNanos(100_000_000L));
        toolSpan.setDurationMs(220L);
        toolSpan.setInputPayload("{\"orderNo\":\"10086\"}");
        toolSpan.setOutputPayload("{\"result\":\"SHIPPED\"}");
        toolSpan.setMetadata("{}");

        when(runMapper.selectOne(any())).thenReturn(run);
        when(spanMapper.selectList(any())).thenReturn(List.of(rootSpan, toolSpan));

        AgentTraceQueryServiceImpl service = new AgentTraceQueryServiceImpl(runMapper, spanMapper, objectMapper);
        AgentTraceDtos.TraceRunDetail detail = service.getRunDetail("run-100");

        assertEquals(2, detail.spans().size());
        assertEquals(1, detail.spanTree().size());
        assertEquals(0, detail.spans().get(0).depth());
        assertEquals(1, detail.spans().get(1).depth());
        assertEquals(100L, detail.spans().get(1).offsetMs());

        AgentTraceDtos.TraceEvalCaseExport exported = service.exportEvalCase("run-100");
        assertEquals("run-100", exported.runId());
        assertEquals("查询订单 10086", exported.userInput());
        assertEquals(List.of("order_query"), exported.invokedTools());
        assertTrue(exported.jsonlLine().contains("\"sourceRunId\":\"run-100\""));
    }

    @Test
    void recorderShouldAttachToolAndRagUnderActiveLlmCall() {
        @SuppressWarnings("unchecked")
        ObjectProvider<AgentTraceRunMapper> runProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<AgentTraceSpanMapper> spanProvider = mock(ObjectProvider.class);
        when(runProvider.getIfAvailable()).thenReturn(runMapper);
        when(spanProvider.getIfAvailable()).thenReturn(spanMapper);

        AgentTraceRecorder recorder = new AgentTraceRecorder(runProvider, spanProvider, objectMapper);
        try {
            OffsetDateTime start = OffsetDateTime.now();
            String rootSpanId = recorder.startRun(new AgentTraceRecorder.StartRunCommand(
                    "run-002", "trace-002", "default", null,
                    "u1", "admin", "sess-002", TraceSourceScene.CHAT,
                    null, "cudx-agent", "v1", "p:v1", "gemini", "OPENAI",
                    "查知识库", Map.of(), start
            ));
            String llmSpanId = recorder.beginLlmCall("run-002");
            assertNotNull(llmSpanId);

            recorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                    null, null, "run-002", "trace-002", "default", null,
                    TraceSpanType.RAG_RETRIEVAL, "知识库混合检索", TraceStatus.SUCCESS,
                    start.plusSeconds(5), start.plusSeconds(7), 2000L, null,
                    null, null, 0L, 0L, 0L, BigDecimal.ZERO,
                    "search_docs", false, 3, null, null,
                    Map.of("query", "test"), Map.of("hitCount", 3), Map.of()
            ));
            recorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                    llmSpanId, null, "run-002", "trace-002", "default", null,
                    TraceSpanType.LLM_CALL, "模型推理", TraceStatus.SUCCESS,
                    start.plusSeconds(1), start.plusSeconds(18), 17000L, 1200L,
                    "gemini", "p:v1", 100L, 200L, 0L, BigDecimal.ZERO,
                    null, false, null, null, null,
                    Map.of(), Map.of(), Map.of()
            ));
            recorder.recordSpan(new AgentTraceRecorder.RecordSpanCommand(
                    null, null, "run-002", "trace-002", "default", null,
                    TraceSpanType.FINAL_RESPONSE, "最终响应交付", TraceStatus.SUCCESS,
                    start.plusSeconds(18), start.plusSeconds(18), 0L, 1200L,
                    "gemini", "p:v1", 0L, 0L, 0L, BigDecimal.ZERO,
                    null, false, null, null, null,
                    Map.of(), Map.of(), Map.of()
            ));
            recorder.shutdown();

            ArgumentCaptor<AgentTraceSpanEntity> spanCaptor = ArgumentCaptor.forClass(AgentTraceSpanEntity.class);
            verify(spanMapper, atLeast(4)).insert(spanCaptor.capture());
            List<AgentTraceSpanEntity> spans = spanCaptor.getAllValues();
            AgentTraceSpanEntity rag = spans.stream()
                    .filter(s -> TraceSpanType.RAG_RETRIEVAL.name().equals(s.getSpanType())).findFirst().orElseThrow();
            AgentTraceSpanEntity llm = spans.stream()
                    .filter(s -> TraceSpanType.LLM_CALL.name().equals(s.getSpanType())).findFirst().orElseThrow();
            AgentTraceSpanEntity fin = spans.stream()
                    .filter(s -> TraceSpanType.FINAL_RESPONSE.name().equals(s.getSpanType())).findFirst().orElseThrow();

            assertEquals(llmSpanId, rag.getParentSpanId());
            assertEquals(llmSpanId, llm.getSpanId());
            assertEquals(rootSpanId, llm.getParentSpanId());
            assertEquals(rootSpanId, fin.getParentSpanId());
        } finally {
            recorder.shutdown();
        }
    }

    @Test
    void queryServiceShouldNestLegacyFlatRagUnderEnclosingLlmCall() {
        UserContextHolder.set(new UserContext(
                "u1", "admin", "default", Set.of("ADMIN"), Set.of("ai:trace:view"), true,
                UUID.randomUUID().toString(), "HQ", DataScopeType.ALL, Set.of()
        ));

        OffsetDateTime t0 = OffsetDateTime.now();
        AgentTraceRunEntity run = new AgentTraceRunEntity();
        run.setRunId("run-legacy");
        run.setTenantId("default");
        run.setUserId("u1");
        run.setStatus(TraceStatus.SUCCESS.name());
        run.setTotalDurationMs(18600L);
        run.setStartedAt(t0);

        AgentTraceSpanEntity root = new AgentTraceSpanEntity();
        root.setSpanId("s-root");
        root.setRunId("run-legacy");
        root.setSpanType(TraceSpanType.USER_INPUT.name());
        root.setSpanName("用户输入受理");
        root.setStatus(TraceStatus.SUCCESS.name());
        root.setSeqNo(1);
        root.setStartedAt(t0);
        root.setEndedAt(t0);
        root.setDurationMs(0L);

        AgentTraceSpanEntity memory = new AgentTraceSpanEntity();
        memory.setSpanId("s-mem");
        memory.setParentSpanId("s-root");
        memory.setRunId("run-legacy");
        memory.setSpanType(TraceSpanType.MEMORY_RECALL.name());
        memory.setSpanName("长期记忆摘要召回");
        memory.setStatus(TraceStatus.SUCCESS.name());
        memory.setSeqNo(2);
        memory.setStartedAt(t0.plusNanos(600_000_000L));
        memory.setEndedAt(t0.plusNanos(620_000_000L));
        memory.setDurationMs(20L);

        AgentTraceSpanEntity llm = new AgentTraceSpanEntity();
        llm.setSpanId("s-llm");
        llm.setParentSpanId("s-root");
        llm.setRunId("run-legacy");
        llm.setSpanType(TraceSpanType.LLM_CALL.name());
        llm.setSpanName("模型推理");
        llm.setStatus(TraceStatus.SUCCESS.name());
        llm.setSeqNo(4);
        llm.setStartedAt(t0.plusNanos(800_000_000L));
        llm.setEndedAt(t0.plusSeconds(18));
        llm.setDurationMs(17200L);

        AgentTraceSpanEntity rag = new AgentTraceSpanEntity();
        rag.setSpanId("s-rag");
        rag.setParentSpanId("s-root");
        rag.setRunId("run-legacy");
        rag.setSpanType(TraceSpanType.RAG_RETRIEVAL.name());
        rag.setSpanName("知识库混合检索");
        rag.setStatus(TraceStatus.SUCCESS.name());
        rag.setSeqNo(3);
        rag.setStartedAt(t0.plusSeconds(6));
        rag.setEndedAt(t0.plusSeconds(8));
        rag.setDurationMs(2000L);

        AgentTraceSpanEntity fin = new AgentTraceSpanEntity();
        fin.setSpanId("s-fin");
        fin.setParentSpanId("s-root");
        fin.setRunId("run-legacy");
        fin.setSpanType(TraceSpanType.FINAL_RESPONSE.name());
        fin.setSpanName("最终响应交付");
        fin.setStatus(TraceStatus.SUCCESS.name());
        fin.setSeqNo(5);
        fin.setStartedAt(t0.plusSeconds(18));
        fin.setEndedAt(t0.plusSeconds(18));
        fin.setDurationMs(0L);

        when(runMapper.selectOne(any())).thenReturn(run);
        when(spanMapper.selectList(any())).thenReturn(List.of(root, memory, llm, rag, fin));

        AgentTraceQueryServiceImpl service = new AgentTraceQueryServiceImpl(runMapper, spanMapper, objectMapper);
        AgentTraceDtos.TraceRunDetail detail = service.getRunDetail("run-legacy");

        assertEquals(5, detail.spans().size());
        assertEquals(0, detail.spans().get(0).depth());
        assertEquals(1, detail.spans().get(1).depth());
        assertEquals(TraceSpanType.LLM_CALL.name(), detail.spans().get(2).spanType());
        assertEquals(1, detail.spans().get(2).depth());
        assertEquals(TraceSpanType.RAG_RETRIEVAL.name(), detail.spans().get(3).spanType());
        assertEquals(2, detail.spans().get(3).depth());
        assertEquals(TraceSpanType.FINAL_RESPONSE.name(), detail.spans().get(4).spanType());
        assertEquals(1, detail.spans().get(4).depth());
    }
}
