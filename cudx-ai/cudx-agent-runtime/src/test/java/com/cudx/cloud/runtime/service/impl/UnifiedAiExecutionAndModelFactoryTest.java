package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.client.PlatformAdminClient;
import com.cudx.cloud.api.admin.client.PromptInternalClient;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.admin.enums.AgentMode;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.api.runtime.enums.AiInvokeMode;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;
import com.cudx.cloud.runtime.model.DynamicChatModelFactory;
import com.cudx.cloud.runtime.model.LlmExecutionSupport;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.TokenQuotaGuard;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import com.cudx.cloud.runtime.tool.BusinessIntegrationToolFactory;
import com.cudx.cloud.runtime.tool.RetrievalToolClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UnifiedAiExecutionServiceImpl} 与 {@link DynamicChatModelFactory} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class UnifiedAiExecutionAndModelFactoryTest {

    @Mock
    private DynamicChatModelFactory modelFactory;
    @Mock
    private PlatformAdminClient adminClient;
    @Mock
    private PromptInternalClient promptInternalClient;
    @Mock
    private AgentAppInternalClient agentAppInternalClient;
    @Mock
    private NacosAiRegistryClient aiRegistryClient;
    @Mock
    private RetrievalToolClient retrievalToolClient;
    @Mock
    private BusinessIntegrationToolFactory businessToolFactory;
    @Mock
    private AuditReporter auditReporter;
    @Mock
    private TokenQuotaGuard tokenQuotaGuard;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private UnifiedAiExecutionServiceImpl executionService;

    @BeforeEach
    void setUp() {
        executionService = new UnifiedAiExecutionServiceImpl(
                modelFactory, promptInternalClient, agentAppInternalClient, aiRegistryClient,
                retrievalToolClient, businessToolFactory, auditReporter, objectMapper, tokenQuotaGuard
        );
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    private ModelRuntimeConfig modelCfg(ModelProviderType providerType, boolean supportsToolCalling) {
        return new ModelRuntimeConfig(
                UUID.randomUUID(), UUID.randomUUID(), "p", providerType,
                "http://127.0.0.1:11434", "sk-test", "qwen2.5", "Qwen 2.5",
                ModelType.CHAT, supportsToolCalling, false, 32768,
                Map.of("temperature", 0.3, "topP", "0.9", "maxTokens", 1024)
        );
    }

    private ChatModel fakeChatModel(String answerText) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                ChatResponseMetadata meta = ChatResponseMetadata.builder()
                        .usage(new DefaultUsage(120, 45, 165))
                        .build();
                return new ChatResponse(List.of(new Generation(new AssistantMessage(answerText))), meta);
            }
        };
    }

    @Test
    void shouldFetchConfigAndBuildOllamaAndOpenAiChatModels() {
        DynamicChatModelFactory factory = new DynamicChatModelFactory(adminClient);
        UUID modelId = UUID.randomUUID();
        ModelRuntimeConfig ollamaCfg = modelCfg(ModelProviderType.OLLAMA, true);
        ModelRuntimeConfig openaiCfg = modelCfg(ModelProviderType.OPENAI_COMPATIBLE, true);

        assertThrows(BusinessException.class, () -> factory.fetchRuntimeConfig(modelId, " "));

        UserContextHolder.set(new UserContext(
                "u1", "alice", "t1", Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.ALL, Set.of()
        ));
        when(adminClient.getRuntimeConfig(modelId, "t1")).thenReturn(R.ok(ollamaCfg));
        when(adminClient.getDefaultRuntimeConfig("t1")).thenReturn(R.ok(openaiCfg));

        assertEquals(ollamaCfg, factory.fetchRuntimeConfig(modelId));
        assertEquals(openaiCfg, factory.fetchRuntimeConfig(null));

        assertInstanceOf(OllamaChatModel.class, factory.createChatModel(ollamaCfg));
        assertInstanceOf(OpenAiChatModel.class, factory.createChatModel(openaiCfg, Map.of("temperature", 0.7, "maxTokens", 2048)));

        when(adminClient.getDefaultRuntimeConfig("t-empty")).thenReturn(R.ok(null));
        assertThrows(IllegalStateException.class, () -> factory.fetchRuntimeConfig(null, "t-empty"));
    }

    @Test
    void shouldInvokeDirectAndPromptModesWithPreRetrievalStructuredJsonAndQuota() {
        assertThrows(BusinessException.class, () -> executionService.invoke(null));

        UUID kbId = UUID.randomUUID();
        UUID costOrgId = UUID.randomUUID();
        ModelRuntimeConfig cfgNoTools = modelCfg(ModelProviderType.OPENAI_COMPATIBLE, false);
        when(modelFactory.fetchRuntimeConfig(any(), eq("t1"))).thenReturn(cfgNoTools);
        when(modelFactory.createChatModel(eq(cfgNoTools), any())).thenReturn(fakeChatModel("{\"approved\":true,\"score\":95}"));
        when(retrievalToolClient.searchDocs(any())).thenReturn(List.of(
                new CitationItem("c1", CitationSourceType.DOC, "报销制度", "policy.pdf", "差旅上限500", 0.92)
        ));

        // 1. DIRECT + WORKFLOW + 预检索降级 + JSON 提取
        AiInvokeRequest directReq = new AiInvokeRequest(
                AiInvokeMode.DIRECT, "t1", "WORKFLOW", "inst-1",
                null, null, null, null, null,
                "你是审批专家", "评估{{item}}", Map.of("item", "差旅费"),
                null, List.of(kbId), List.of(), false, true,
                costOrgId, "研发部", "差旅审批", "u1", "张三"
        );
        AiInvokeResponse directResp = executionService.invoke(directReq);
        assertEquals(165L, directResp.totalTokens());
        assertEquals(Boolean.TRUE, directResp.structuredData().get("approved"));
        assertEquals(1, directResp.citations().size());
        verify(tokenQuotaGuard).assertWorkflowQuotaAvailable("t1", costOrgId);
        verify(tokenQuotaGuard).recordUsageAsync(any());
        verify(auditReporter).recordAgentEvent(any());

        // 2. PROMPT 模式
        when(promptInternalClient.render(any())).thenReturn(R.ok(new PromptRenderResult(
                UUID.randomUUID(), "travel_check", UUID.randomUUID(), 3,
                "系统提示", "请审核差旅单", Map.of("temperature", 0.2), List.of()
        )));
        AiInvokeRequest promptReq = new AiInvokeRequest(
                AiInvokeMode.PROMPT, "t1", "INTERNAL", null,
                null, null, "travel_check", null, null,
                "补充规则", "附加说明", Map.of(), null, List.of(), List.of(), true, false,
                null, null, null, null, null
        );
        AiInvokeResponse promptResp = executionService.invoke(promptReq);
        assertTrue(promptResp.promptVersion().contains("travel_check"));
    }

    @Test
    void shouldInvokeAgentAppAndSkillModesWithBusinessToolsAndHandleFailures() {
        UserContextHolder.set(new UserContext(
                "u1", "alice", "t1", Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.ALL, Set.of()
        ));
        UUID appId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        ModelRuntimeConfig cfgWithTools = modelCfg(ModelProviderType.OPENAI_COMPATIBLE, true);
        when(modelFactory.fetchRuntimeConfig(modelId, "t1")).thenReturn(cfgWithTools);
        when(modelFactory.createChatModel(eq(cfgWithTools), any())).thenReturn(fakeChatModel("执行完成"));

        AgentAppRuntimeConfig appCfg = new AgentAppRuntimeConfig(
                appId, "hr-bot", "HR 助手", UUID.randomUUID(), 1, AgentMode.REACT,
                modelId, "hr_prompt", 1, "系统提示 {{dept}}", "用户模板 {{input}}",
                List.of("dept", "input"), Map.of(), List.of(), List.of(), List.of("erp_query"),
                List.of(), false, false, "", List.of()
        );
        when(agentAppInternalClient.getRuntimeConfig(appId, "t1", false)).thenReturn(R.ok(appCfg));

        IntegrationEndpointSummary ep = mock(IntegrationEndpointSummary.class);
        when(ep.endpointCode()).thenReturn("erp_query");
        when(ep.systemName()).thenReturn("ERP");
        when(ep.endpointName()).thenReturn("订单查询");
        when(businessToolFactory.buildTools(any())).thenReturn(
                new BusinessIntegrationToolFactory.ToolBuildResult(List.of(), List.of(ep))
        );

        AiInvokeRequest appReq = new AiInvokeRequest(
                AiInvokeMode.AGENT_APP, "t1", "INTERNAL", "ref-1",
                appId, null, null, null, null,
                null, "查订单", Map.of("dept", "财务"), null, List.of(), List.of(), true, false,
                null, null, null, null, null
        );
        AiInvokeResponse appResp = executionService.invoke(appReq);
        assertEquals("执行完成", appResp.content());

        // AGENT_APP 按 code 查询 + 缺失 ID/code 校验
        when(agentAppInternalClient.getRuntimeConfigByCode("hr-bot", "t1")).thenReturn(R.ok(appCfg));
        AiInvokeRequest appByCodeReq = new AiInvokeRequest(
                AiInvokeMode.AGENT_APP, "t1", "INTERNAL", "ref-1b",
                null, "hr-bot", null, null, null,
                null, "查订单", Map.of("dept", "财务"), null, List.of(), List.of(), true, false,
                null, null, null, null, null
        );
        assertEquals("执行完成", executionService.invoke(appByCodeReq).content());

        AiInvokeRequest badAppReq = new AiInvokeRequest(
                AiInvokeMode.AGENT_APP, "t1", "INTERNAL", "ref-1c",
                null, " ", null, null, null,
                null, "hi", Map.of(), null, List.of(), List.of(), false, false,
                null, null, null, null, null
        );
        assertThrows(BusinessException.class, () -> executionService.invoke(badAppReq));

        // SKILL 模式（含加载技能失败回退）
        when(aiRegistryClient.getSkillDetail("code-review")).thenThrow(new RuntimeException("nacos down"));
        when(modelFactory.fetchRuntimeConfig(null, "t1")).thenReturn(cfgWithTools);
        AiInvokeRequest skillReq = new AiInvokeRequest(
                AiInvokeMode.SKILL, "t1", "INTERNAL", "ref-2",
                null, null, null, null, "code-review",
                null, "检查代码", Map.of(), null, List.of(), List.of(), true, false,
                null, null, null, null, null
        );
        AiInvokeResponse skillResp = executionService.invoke(skillReq);
        assertEquals("skill:code-review", skillResp.promptVersion());

        // 参数缺失校验
        AiInvokeRequest badSkillReq = new AiInvokeRequest(
                AiInvokeMode.SKILL, "t1", "INTERNAL", null,
                null, null, null, null, " ",
                null, null, Map.of(), null, List.of(), List.of(), true, false,
                null, null, null, null, null
        );
        assertThrows(BusinessException.class, () -> executionService.invoke(badSkillReq));

        // 模型调用抛异常时上报失败审计并包装为 BusinessException(500)
        ChatModel brokenModel = prompt -> {
            throw new RuntimeException("llm connection reset");
        };
        when(modelFactory.createChatModel(eq(cfgWithTools), any())).thenReturn(brokenModel);
        BusinessException ex = assertThrows(BusinessException.class, () -> executionService.invoke(skillReq));
        assertNotNull(ex.getMessage());
        assertTrue(ex.getMessage().contains("llm connection reset"));
    }

    /** 用于覆盖 LlmExecutionSupport 反射提取 cachedTokens 的模拟对象。 */
    public record FakePromptDetails(int cachedTokens) {}

    /** 用于覆盖 LlmExecutionSupport 反射提取 cachedTokens 的原生 Usage 模拟对象。 */
    public record FakeNativeUsage(FakePromptDetails promptTokensDetails) {}

    @Test
    void shouldCoverContextBuilderAndLlmExecutionSupportEdgeCases() {
        SessionService sessionSvc = mock(SessionService.class);
        MemoryService memorySvc = mock(MemoryService.class);
        AgentChatContextBuilder builder = new AgentChatContextBuilder(
                sessionSvc, memorySvc, promptInternalClient, 10, 1200
        );

        UUID sid = UUID.randomUUID();
        when(sessionSvc.getRollingSummaryInternal(sid)).thenReturn("早期会话摘要");
        LongTermMemoryEntity mem = new LongTermMemoryEntity();
        mem.setCategory("PROFILE");
        mem.setContent("偏好简明回复");
        when(memorySvc.recallRelevantMemories("t1", "u1", "default", "你好")).thenReturn(List.of(mem));

        List<Map<String, Object>> steps = new ArrayList<>();
        String memCtx = builder.recallMemoryContext(
                new AgentChatContextBuilder.MemoryRecallRequest("t1", "u1", "default", sid, "你好"),
                steps::add
        );
        assertTrue(memCtx.contains("早期会话摘要"));
        assertTrue(memCtx.contains("偏好简明回复"));
        assertEquals(1, steps.size());

        when(promptInternalClient.render(any())).thenThrow(new RuntimeException("not found"));
        assertEquals(null, builder.resolvePromptFromWorkshop("missing", "t1", Map.of()));

        IntegrationEndpointSummary ep = mock(IntegrationEndpointSummary.class);
        when(ep.endpointCode()).thenReturn("crm_get");
        when(ep.systemName()).thenReturn("CRM");
        when(ep.endpointName()).thenReturn("查客户");
        when(ep.description()).thenReturn("按 ID 查询客户");
        String sysWithTools = builder.buildSystemPrompt(new AgentChatContextBuilder.SystemPromptContext(
                true, false,
                List.of(new NacosAiRegistryClient.SkillSummary("s1", "技能一", "public", 1L)),
                List.of(ep), "自定义角色", "执行步骤1"
        ));
        assertTrue(sysWithTools.contains("自定义角色"));
        assertTrue(sysWithTools.contains("查客户"));
        assertTrue(sysWithTools.contains("技能一"));
        assertTrue(sysWithTools.contains("执行步骤1"));

        String sysPre = builder.buildSystemPrompt(new AgentChatContextBuilder.SystemPromptContext(
                false, true, List.of(), List.of(), null, null
        ));
        assertTrue(sysPre.contains("检索参考资料"));

        String sysPlain = builder.buildSystemPrompt(new AgentChatContextBuilder.SystemPromptContext(
                false, false, List.of(), List.of(), null, null
        ));
        assertTrue(sysPlain.contains("未挂载外部实时工具"));

        AssistantMessage thinkMsg = AssistantMessage.builder()
                .content("answer")
                .properties(Map.of("reasoning_content", "先思考"))
                .build();
        assertEquals("先思考", builder.extractNativeThinking(thinkMsg));

        ChatMessageEntity uMsg = new ChatMessageEntity();
        uMsg.setRole("USER");
        uMsg.setContent("A".repeat(700));
        ChatMessageEntity aMsg = new ChatMessageEntity();
        aMsg.setRole("ASSISTANT");
        aMsg.setContent("B".repeat(700));
        when(sessionSvc.listRecentContextMessages(sid, null, 10)).thenReturn(List.of(uMsg, aMsg));
        assertEquals(1, builder.loadHistoryMessages(sid, null).size());

        // LlmExecutionSupport 反射与价格边界
        Usage nestedMapUsage = new DefaultUsage(100, 50, 150, Map.of("prompt_tokens_details", Map.of("cached_tokens", 30)));
        assertEquals(30L, LlmExecutionSupport.extractCachedTokens(nestedMapUsage));
        Usage reflectUsage = new DefaultUsage(100, 50, 150, new FakeNativeUsage(new FakePromptDetails(40)));
        assertEquals(40L, LlmExecutionSupport.extractCachedTokens(reflectUsage));

        ModelRuntimeConfig pricedCfg = new ModelRuntimeConfig(
                UUID.randomUUID(), UUID.randomUUID(), "p", ModelProviderType.OPENAI_COMPATIBLE,
                "http://127.0.0.1", "k", "m", "m", ModelType.CHAT, false, false, 8192,
                Map.of("inputPricePer1k", "0.01", "outputPricePer1k", "0.02", "cachedPricePer1k", "0.002")
        );
        BigDecimal cost = LlmExecutionSupport.computeEstimatedCost(pricedCfg, 1000, 500, 400);
        assertTrue(cost.signum() > 0);
        assertTrue(LlmExecutionSupport.tryParseJsonObject("not json", objectMapper).isEmpty());
        assertTrue(LlmExecutionSupport.tryParseJsonObject("{bad json}", objectMapper).isEmpty());
        assertEquals("code:v2", LlmExecutionSupport.formatPromptVersion("code", 2));
        assertEquals("code", LlmExecutionSupport.formatPromptVersion("code", 0));
    }
}
