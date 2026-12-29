package com.cudx.cloud.runtime.contract;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.api.runtime.dto.AiToolCallRecord;
import com.cudx.cloud.api.runtime.enums.AiInvokeMode;
import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeMode;
import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeRequest;
import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证平台侧工作流最小 AI 契约（{@code cudx-workflow-api}）与 AI 运行时契约（{@code cudx-agent-runtime-api}）
 * 在 Jackson 3 序列化/反序列化层 100% 双向兼容。
 */
class WorkflowAiContractCompatibilityTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldDeserializeWorkflowRequestIntoRuntimeRequestAndViceVersaForResponse() {
        UUID appId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        UUID costOrgId = UUID.randomUUID();
        WorkflowAiInvokeRequest wfReq = new WorkflowAiInvokeRequest(
                WorkflowAiInvokeMode.AGENT_APP,
                "t1",
                "WORKFLOW",
                "inst-1",
                appId,
                "order-agent",
                null,
                null,
                null,
                "sys",
                "请核对订单",
                Map.of("orderNo", "ORD-001"),
                modelId,
                List.of(),
                List.of("erp.order.query"),
                true,
                true,
                costOrgId,
                "订单审批 - 变更申请",
                "u1",
                "alice"
        );

        String reqJson = objectMapper.writeValueAsString(wfReq);
        AiInvokeRequest runtimeReq = objectMapper.readValue(reqJson, AiInvokeRequest.class);
        assertEquals(AiInvokeMode.AGENT_APP, runtimeReq.mode());
        assertEquals("t1", runtimeReq.tenantId());
        assertEquals("WORKFLOW", runtimeReq.callerModule());
        assertEquals("inst-1", runtimeReq.callerRefId());
        assertEquals(appId, runtimeReq.agentAppId());
        assertEquals(costOrgId, runtimeReq.costOrgId());
        assertEquals("u1", runtimeReq.actorUserId());
        assertTrue(Boolean.TRUE.equals(runtimeReq.outputJson()));

        AiInvokeResponse runtimeResp = new AiInvokeResponse(
                "run-99",
                "qwen-max",
                "OPENAI_COMPATIBLE",
                "v3",
                "核对完成",
                Map.of("approved", true),
                List.of(new CitationItem("c1", CitationSourceType.DOC, "订单规范", "policy.pdf", "摘要", 0.95)),
                List.of(new AiToolCallRecord("erp.order.query", true, 42L, "ok")),
                120L,
                80L,
                20L,
                200L,
                new BigDecimal("0.015"),
                180L
        );

        String respJson = objectMapper.writeValueAsString(runtimeResp);
        WorkflowAiInvokeResponse wfResp = objectMapper.readValue(respJson, WorkflowAiInvokeResponse.class);
        assertEquals("run-99", wfResp.runId());
        assertEquals("qwen-max", wfResp.modelName());
        assertEquals("v3", wfResp.promptVersion());
        assertEquals("核对完成", wfResp.content());
        assertEquals(1, wfResp.citations().size());
        assertEquals("policy.pdf", wfResp.citations().get(0).urlOrFileName());
        assertEquals(1, wfResp.toolCalls().size());
        assertEquals("erp.order.query", wfResp.toolCalls().get(0).toolName());
        assertEquals(200L, wfResp.totalTokens());
        assertEquals(new BigDecimal("0.015"), wfResp.estimatedCost());
    }
}
