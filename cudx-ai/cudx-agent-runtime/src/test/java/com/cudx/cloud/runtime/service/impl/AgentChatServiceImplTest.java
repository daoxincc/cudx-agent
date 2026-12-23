package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelProviderType;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.api.audit.AuditReporter;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.model.DynamicChatModelFactory;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.RoleSkillAuthClient;
import com.cudx.cloud.runtime.security.TokenQuotaGuard;
import com.cudx.cloud.runtime.service.AgentChatService;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import com.cudx.cloud.runtime.tool.BusinessIntegrationToolFactory;
import com.cudx.cloud.runtime.tool.RetrievalToolClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AgentChatServiceImpl} 流式执行、异常恢复落库、跨线程上下文透传及运行任务中止权限隔离单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AgentChatServiceImplTest {

    @Mock
    private DynamicChatModelFactory modelFactory;
    @Mock
    private SessionService sessionService;
    @Mock
    private MemoryService memoryService;
    @Mock
    private AgentAppInternalClient agentAppInternalClient;
    @Mock
    private RetrievalToolClient retrievalToolClient;
    @Mock
    private BusinessIntegrationToolFactory businessIntegrationToolFactory;
    @Mock
    private NacosAiRegistryClient nacosAiRegistryClient;
    @Mock
    private RoleSkillAuthClient roleSkillAuthClient;
    @Mock
    private AuditReporter auditReporter;
    @Mock
    private AgentChatContextBuilder contextBuilder;
    @Mock
    private TokenQuotaGuard tokenQuotaGuard;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AgentChatServiceImpl chatService;

    @BeforeEach
    void setUp() {
        chatService = new AgentChatServiceImpl(
                modelFactory, sessionService, memoryService, agentAppInternalClient,
                retrievalToolClient, businessIntegrationToolFactory, nacosAiRegistryClient,
                roleSkillAuthClient, auditReporter, objectMapper, contextBuilder, tokenQuotaGuard
        );
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("未登录时发起流式对话或中止任务均返回 401")
    void unauthenticatedRequests_throw401() {
        AgentChatService.ChatStreamRequest req = new AgentChatService.ChatStreamRequest(
                null, null, "hello", null, false, null, null, null, null, null);

        BusinessException streamEx = assertThrows(BusinessException.class, () -> chatService.streamChat(req));
        assertEquals(401, streamEx.getCode());

        BusinessException cancelEx = assertThrows(BusinessException.class, () -> chatService.cancelRun("run-1"));
        assertEquals(401, cancelEx.getCode());
    }

    @Test
    @DisplayName("正常流式执行完成后落库 DONE 消息、分离思考与正文并透传 UserContext 至虚拟线程")
    void streamChat_completesAndPersistsDoneMessageWithPropagatedContext() throws Exception {
        UserContext owner = buildUser("u-1", "alice", false);
        UserContextHolder.set(owner);

        UUID sessionId = UUID.randomUUID();
        UUID userMsgId = UUID.randomUUID();
        UUID assistantMsgId = UUID.randomUUID();
        stubBaseSessionAndContext(sessionId, userMsgId, assistantMsgId);

        AtomicReference<String> threadUserId = new AtomicReference<>();
        ChatModel chatModel = stubStreamingChatModel(prompt -> {
            UserContext current = UserContextHolder.get();
            threadUserId.set(current != null ? current.userId() : null);
            return Flux.just(
                    new ChatResponse(List.of(new Generation(new AssistantMessage("<think>推理步骤</think>\n最终答案"))))
            );
        });
        when(modelFactory.createChatModel(any(), anyMap())).thenReturn(chatModel);
        when(sessionService.getSessionTokenUsageInternal(sessionId))
                .thenReturn(Map.of("promptTokens", 10L, "completionTokens", 20L, "cachedTokens", 0L));

        AgentChatService.ChatStreamRequest req = new AgentChatService.ChatStreamRequest(
                null, null, "总结本季度报告", null, false, null, null, null, null, null);

        SseEmitter emitter = chatService.streamChat(req);
        assertNotNull(emitter);

        ArgumentCaptor<SessionService.MessageUpdateCommand> updateCaptor =
                ArgumentCaptor.forClass(SessionService.MessageUpdateCommand.class);
        verify(sessionService, timeout(3000)).updateMessage(updateCaptor.capture());

        SessionService.MessageUpdateCommand saved = updateCaptor.getValue();
        assertEquals(assistantMsgId, saved.messageId());
        assertEquals("DONE", saved.status());
        assertEquals("最终答案", saved.content());
        assertEquals("推理步骤", saved.thinkingContent());
        assertEquals("u-1", threadUserId.get());
        verify(auditReporter, timeout(3000).atLeast(2)).recordAgentEvent(any());
        verify(memoryService, timeout(3000)).extractAndSaveMemoryAsync(
                eq("default"), eq("u-1"), eq("cudx-agent"), eq(sessionId), eq("总结本季度报告"));
    }

    @Test
    @DisplayName("流式生成中途抛出异常时刷出部分输出并将助手消息持久化为 ERROR 实现故障恢复")
    void streamChat_persistsPartialOutputAsErrorWhenStreamFailsMidway() {
        UserContextHolder.set(buildUser("u-1", "alice", false));
        UUID sessionId = UUID.randomUUID();
        UUID userMsgId = UUID.randomUUID();
        UUID assistantMsgId = UUID.randomUUID();
        stubBaseSessionAndContext(sessionId, userMsgId, assistantMsgId);

        ChatModel chatModel = stubStreamingChatModel(prompt -> Flux.concat(
                Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("已输出一半的内容"))))),
                Flux.error(new RuntimeException("上游推理连接超时"))
        ));
        when(modelFactory.createChatModel(any(), anyMap())).thenReturn(chatModel);

        AgentChatService.ChatStreamRequest req = new AgentChatService.ChatStreamRequest(
                null, null, "生成长文档", null, false, null, null, null, null, null);

        chatService.streamChat(req);

        verify(sessionService, timeout(3000))
                .updateMessage(eq(assistantMsgId), eq("已输出一半的内容"), eq(""), eq("ERROR"));
        verify(auditReporter, timeout(3000).atLeast(2)).recordAgentEvent(any());
    }

    @Test
    @DisplayName("运行中任务禁止跨用户中止（403），归属用户调用 cancelRun 可安全释放底层订阅")
    void cancelRun_enforcesOwnershipAndDisposesActiveSubscription() throws Exception {
        UserContext owner = buildUser("u-1", "alice", false);
        UserContextHolder.set(owner);

        UUID sessionId = UUID.randomUUID();
        UUID userMsgId = UUID.randomUUID();
        UUID assistantMsgId = UUID.randomUUID();
        stubBaseSessionAndContext(sessionId, userMsgId, assistantMsgId);

        CountDownLatch subscribed = new CountDownLatch(1);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Sinks.Many<ChatResponse> sink = Sinks.many().unicast().onBackpressureBuffer();
        ChatModel chatModel = stubStreamingChatModel(prompt -> sink.asFlux()
                .doOnSubscribe(s -> subscribed.countDown())
                .doOnCancel(() -> cancelled.set(true)));
        when(modelFactory.createChatModel(any(), anyMap())).thenReturn(chatModel);

        AtomicReference<String> capturedRunId = new AtomicReference<>();
        doAnswer(inv -> {
            com.cudx.cloud.api.audit.dto.AgentAuditEventRequest ev = inv.getArgument(0);
            if (ev != null && capturedRunId.get() == null) {
                capturedRunId.set(ev.turnId());
            }
            return null;
        }).when(auditReporter).recordAgentEvent(any());

        AgentChatService.ChatStreamRequest req = new AgentChatService.ChatStreamRequest(
                null, null, "持续生成任务", null, false, null, null, null, null, null);
        chatService.streamChat(req);

        assertTrue(subscribed.await(3, TimeUnit.SECONDS), "应在 3 秒内订阅流式响应");
        String runId = capturedRunId.get();
        assertNotNull(runId);

        // 等待 activeRuns.put 执行完毕
        Thread.sleep(50L);

        // 其他普通用户尝试中止他人任务 -> 403
        UserContextHolder.set(buildUser("u-2", "bob", false));
        BusinessException forbidden = assertThrows(BusinessException.class, () -> chatService.cancelRun(runId));
        assertEquals(403, forbidden.getCode());

        // 任务归属者本人中止 -> 成功释放订阅并写入 CANCELLED 终态（避免残留 STREAMING 僵尸消息）
        UserContextHolder.set(owner);
        chatService.cancelRun(runId);
        assertTrue(cancelled.get(), "cancelRun 应触发底层 Reactor 流取消释放资源");
        verify(sessionService, timeout(3000))
                .updateMessage(eq(assistantMsgId), eq(""), eq(""), eq("CANCELLED"));
    }

    private ChatModel stubStreamingChatModel(java.util.function.Function<Prompt, Flux<ChatResponse>> streamFn) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return streamFn.apply(prompt).blockLast();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return streamFn.apply(prompt);
            }
        };
    }

    private void stubBaseSessionAndContext(UUID sessionId, UUID userMsgId, UUID assistantMsgId) {
        when(contextBuilder.truncateTitle(anyString())).thenReturn("新对话");
        when(sessionService.createSession(anyString(), nullable(UUID.class), nullable(UUID.class))).thenReturn(sessionId);
        when(sessionService.saveMessage(eq(sessionId), eq("USER"), anyString(), eq("DONE"))).thenReturn(userMsgId);
        when(sessionService.saveMessage(eq(sessionId), eq("ASSISTANT"), eq(""), eq("STREAMING"))).thenReturn(assistantMsgId);

        ModelRuntimeConfig cfg = new ModelRuntimeConfig(
                UUID.randomUUID(), UUID.randomUUID(), "TestProvider",
                ModelProviderType.OPENAI_COMPATIBLE, "https://api.example.com", "sk-test",
                "gpt-test", "Test Model", ModelType.CHAT, false, true, 32768, Map.of()
        );
        when(modelFactory.fetchRuntimeConfig(nullable(UUID.class), eq("default"))).thenReturn(cfg);
        when(contextBuilder.recallMemoryContext(any(), any())).thenReturn("");
        when(roleSkillAuthClient.resolveScope(anyString()))
                .thenReturn(new RoleSkillAuthClient.SkillAccessScope(false, Set.of()));
        when(contextBuilder.buildSystemPrompt(any())).thenReturn("你是智能助手。");
        when(contextBuilder.loadHistoryMessages(sessionId, userMsgId)).thenReturn(List.of());
    }

    private UserContext buildUser(String id, String username, boolean admin) {
        return new UserContext(
                id, username, "default",
                admin ? Set.of("ADMIN") : Set.of("USER"),
                Set.of(), admin, null, null,
                admin ? DataScopeType.ALL : DataScopeType.SELF, Set.of()
        );
    }
}
