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
            recorder.flushNow();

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
}
