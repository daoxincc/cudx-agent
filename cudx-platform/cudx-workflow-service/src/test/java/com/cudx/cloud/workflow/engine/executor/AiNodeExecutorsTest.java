package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.engine.spi.WorkflowAiInvoker;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AiLlmNodeExecutor}、{@link AiAgentNodeExecutor} 与 {@link AiSkillNodeExecutor} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AiNodeExecutorsTest {

    @Mock
    private WorkflowAiInvoker aiInvoker;

    private final TemplateExpressionResolver resolver = new TemplateExpressionResolver();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void aiLlmExecutor_supportsTemplateAndDirectModesWithStructuredJson() {
        AiLlmNodeExecutor executor = new AiLlmNodeExecutor(aiInvoker, resolver, objectMapper);
        assertEquals(WorkflowNodeType.AI_LLM, executor.supportedType());

        WorkflowAiInvoker.WorkflowAiResult aiRes = new WorkflowAiInvoker.WorkflowAiResult(
                "run-1", "qwen-max", "v2", "{\"risk\":\"LOW\"}",
                Map.of("risk", "LOW"), List.of(), List.of(),
                Map.of("totalTokens", 120), new BigDecimal("0.01")
        );
        when(aiInvoker.invoke(any())).thenReturn(aiRes);

        // TEMPLATE 模式
        UUID modelId = UUID.randomUUID();
        NodeExecutionContext templateCtx = buildContext("AI_LLM", Map.of(
                "promptSource", "TEMPLATE",
                "promptCode", "risk_check",
                "modelDefinitionId", modelId.toString(),
                "promptVariables", Map.of("amount", "{{start.amount}}"),
                "outputJson", true
        ));
        NodeExecutionResult res1 = executor.execute(templateCtx);
        assertEquals("LOW", res1.output().get("risk"));
        assertEquals("v2", res1.output().get("promptVersion"));

        ArgumentCaptor<WorkflowAiInvoker.WorkflowAiCommand> captor = ArgumentCaptor.forClass(WorkflowAiInvoker.WorkflowAiCommand.class);
        verify(aiInvoker).invoke(captor.capture());
        assertEquals("PROMPT", captor.getValue().mode());
        assertEquals("500", captor.getValue().variables().get("amount"));

        // DIRECT 模式（无 userPrompt 时自动拼接上下文）
        NodeExecutionContext directCtx = buildContext("AI_LLM", Map.of(
                "promptSource", "CUSTOM",
                "systemPrompt", "你是审核专家",
                "modelDefinitionId", "invalid-uuid"
        ));
        NodeExecutionResult res2 = executor.execute(directCtx);
        assertEquals("run-1", res2.output().get("runId"));
    }

    @Test
    void aiAgentExecutor_validatesAppAndFlattensStructuredOutput() {
        AiAgentNodeExecutor executor = new AiAgentNodeExecutor(aiInvoker, resolver);
        assertEquals(WorkflowNodeType.AI_AGENT, executor.supportedType());

        assertThrows(IllegalArgumentException.class, () -> executor.execute(buildContext("AI_AGENT", Map.of())));

        WorkflowAiInvoker.WorkflowAiResult aiRes = new WorkflowAiInvoker.WorkflowAiResult(
                "run-agent-1", "gpt-4o", "v1", "审批通过建议",
                Map.of("decision", "APPROVE"), List.of(Map.of("doc", "报销制度")),
                List.of(Map.of("tool", "budget_check")), Map.of("totalTokens", 200), new BigDecimal("0.02")
        );
        when(aiInvoker.invoke(any())).thenReturn(aiRes);

        UUID appId = UUID.randomUUID();
        NodeExecutionResult res = executor.execute(buildContext("AI_AGENT", Map.of(
                "agentAppId", appId.toString(),
                "agentAppCode", "expense_bot",
                "inputTemplate", "审核金额 {{start.amount}}",
                "variables", Map.of("dept", "{{start.dept}}"),
                "outputJson", true
        )));
        assertEquals("APPROVE", res.output().get("decision"));
        assertEquals("expense_bot", res.output().get("agentAppCode"));
        assertEquals(1, ((List<?>) res.output().get("citations")).size());
    }

    @Test
    void aiSkillExecutor_validatesSkillNameAndInvokesSpi() {
        AiSkillNodeExecutor executor = new AiSkillNodeExecutor(aiInvoker, resolver);
        assertEquals(WorkflowNodeType.AI_SKILL, executor.supportedType());

        assertThrows(IllegalArgumentException.class, () -> executor.execute(buildContext("AI_SKILL", Map.of())));

        WorkflowAiInvoker.WorkflowAiResult aiRes = new WorkflowAiInvoker.WorkflowAiResult(
                "run-skill-1", "qwen-plus", null, "合同要点摘要",
                Map.of(), List.of(), List.of(), Map.of("totalTokens", 80), new BigDecimal("0.005")
        );
        when(aiInvoker.invoke(any())).thenReturn(aiRes);

        NodeExecutionResult res = executor.execute(buildContext("AI_SKILL", Map.of(
                "skillName", "contract_review",
                "inputTemplate", "审查 {{start.dept}} 合同"
        )));
        assertEquals("contract_review", res.output().get("skillName"));
        assertEquals("合同要点摘要", res.output().get("content"));
    }

    private NodeExecutionContext buildContext(String nodeType, Map<String, Object> config) {
        WfInstanceEntity instance = new WfInstanceEntity();
        instance.setId(UUID.randomUUID());
        instance.setTenantId("tenant-1");
        WorkflowGraph.WorkflowNode node = new WorkflowGraph.WorkflowNode("n1", nodeType, "AI节点", Map.of(), config);
        return new NodeExecutionContext(
                instance,
                new WorkflowGraph(List.of(node), List.of()),
                node,
                new WfNodeExecutionEntity(),
                Map.of("start", Map.of("amount", 500, "dept", "研发部"))
        );
    }
}
