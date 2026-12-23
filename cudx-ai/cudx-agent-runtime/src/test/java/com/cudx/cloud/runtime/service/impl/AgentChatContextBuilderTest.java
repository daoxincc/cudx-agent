package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.api.admin.client.PromptInternalClient;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * {@link AgentChatContextBuilder} 历史窗口恢复与过滤、记忆召回与原生思考提取单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AgentChatContextBuilderTest {

    @Mock
    private SessionService sessionService;
    @Mock
    private MemoryService memoryService;
    @Mock
    private PromptInternalClient promptInternalClient;

    private AgentChatContextBuilder builder;

    @BeforeEach
    void setUp() {
        builder = new AgentChatContextBuilder(sessionService, memoryService, promptInternalClient, 4, 1000);
    }

    @Test
    @DisplayName("加载历史消息时跳过空内容与非 USER/ASSISTANT 角色，并按字符预算倒序保留最新轮次")
    void loadHistoryMessages_filtersBlankAndTrimsByCharBudget() {
        UUID sessionId = UUID.randomUUID();
        UUID currentUserMsgId = UUID.randomUUID();

        ChatMessageEntity oldestTooLong = msg(UUID.randomUUID(), "USER", "A".repeat(900), "DONE");
        ChatMessageEntity empty = msg(UUID.randomUUID(), "ASSISTANT", "   ", "DONE");
        ChatMessageEntity systemMsg = msg(UUID.randomUUID(), "SYSTEM", "系统提示", "DONE");
        ChatMessageEntity m1 = msg(UUID.randomUUID(), "USER", "第一问", "DONE");
        ChatMessageEntity m2 = msg(UUID.randomUUID(), "ASSISTANT", "B".repeat(200), "DONE");

        when(sessionService.listRecentContextMessages(eq(sessionId), eq(currentUserMsgId), eq(4)))
                .thenReturn(List.of(oldestTooLong, empty, systemMsg, m1, m2));

        List<Message> history = builder.loadHistoryMessages(sessionId, currentUserMsgId);

        assertEquals(2, history.size());
        assertInstanceOf(UserMessage.class, history.get(0));
        assertEquals("第一问", history.get(0).getText());
        assertInstanceOf(AssistantMessage.class, history.get(1));
        assertEquals("B".repeat(200), history.get(1).getText());
    }

    @Test
    @DisplayName("召回记忆上下文时拼接会话早期滚动摘要与长期语义记忆并上报思考链节点")
    void recallMemoryContext_combinesRollingSummaryAndLongTermMemories() {
        UUID sessionId = UUID.randomUUID();
        when(sessionService.getRollingSummaryInternal(sessionId)).thenReturn("用户正在排查订单超时问题");
        LongTermMemoryEntity mem = new LongTermMemoryEntity();
        mem.setCategory("PREFERENCE");
        mem.setContent("偏好简洁的表格化结论");
        when(memoryService.recallRelevantMemories("default", "u-1", "cudx-agent", "怎么优化"))
                .thenReturn(List.of(mem));

        List<Map<String, Object>> steps = new ArrayList<>();
        String ctx = builder.recallMemoryContext(
                new AgentChatContextBuilder.MemoryRecallRequest("default", "u-1", "cudx-agent", sessionId, "怎么优化"),
                steps::add
        );

        assertTrue(ctx.contains("用户正在排查订单超时问题"));
        assertTrue(ctx.contains("偏好简洁的表格化结论"));
        assertEquals(1, steps.size());
        assertEquals("memory-recall", steps.get(0).get("stepId"));
    }

    @Test
    @DisplayName("优先从 AssistantMessage 元数据中提取 reasoningContent / thinking 原生思考字段")
    void extractNativeThinking_readsReasoningMetadata() {
        AssistantMessage withReasoning = AssistantMessage.builder()
                .content("正文")
                .properties(Map.of("reasoningContent", "深度思考片段"))
                .build();
        assertEquals("深度思考片段", builder.extractNativeThinking(withReasoning));

        AssistantMessage plain = new AssistantMessage("纯正文");
        assertEquals(null, builder.extractNativeThinking(plain));
    }

    private ChatMessageEntity msg(UUID id, String role, String content, String status) {
        ChatMessageEntity entity = new ChatMessageEntity();
        entity.setId(id);
        entity.setRole(role);
        entity.setContent(content);
        entity.setStatus(status);
        return entity;
    }
}
