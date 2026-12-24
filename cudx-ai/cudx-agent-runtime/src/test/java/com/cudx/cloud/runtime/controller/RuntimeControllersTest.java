package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.api.runtime.enums.AiInvokeMode;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.config.AgentRuntimeRedisConfig;
import com.cudx.cloud.runtime.controller.internal.AiExecutionInternalController;
import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;
import com.cudx.cloud.runtime.entity.ToolExecutionRecordEntity;
import com.cudx.cloud.runtime.execution.AgentRunCoordinator;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.RoleSkillAuthClient;
import com.cudx.cloud.runtime.service.AgentChatService;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import com.cudx.cloud.runtime.service.UnifiedAiExecutionService;
import com.cudx.cloud.runtime.tool.ToolExecutionGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code cudx-agent-runtime} 全部 REST 控制器单元测试。
 */
@ExtendWith(MockitoExtension.class)
class RuntimeControllersTest {

    @Mock
    private NacosAiRegistryClient registryClient;
    @Mock
    private RoleSkillAuthClient roleSkillAuthClient;
    @Mock
    private SessionService sessionService;
    @Mock
    private AgentChatService agentChatService;
    @Mock
    private MemoryService memoryService;
    @Mock
    private ToolExecutionGuard toolExecutionGuard;
    @Mock
    private UnifiedAiExecutionService unifiedAiExecutionService;

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    private void loginUser(boolean admin, Set<String> perms) {
        UserContextHolder.set(new UserContext(
                "u1", "alice", "t1", Set.of("USER"), perms, admin,
                null, null, DataScopeType.ALL, Set.of()
        ));
    }

    @Test
    void shouldDelegateNacosAiAssetControllerWithSkillAuthChecks() {
        NacosAiAssetController controller = new NacosAiAssetController(registryClient, roleSkillAuthClient);
        assertThrows(BusinessException.class, controller::listSkills);

        loginUser(false, Set.of("menu:skills"));
        when(roleSkillAuthClient.resolveScope("USER"))
                .thenReturn(new RoleSkillAuthClient.SkillAccessScope(false, Set.of("s1")));
        when(registryClient.listOnlineSkills()).thenReturn(List.of(
                new NacosAiRegistryClient.SkillSummary("s1", "ok", "public", 1L),
                new NacosAiRegistryClient.SkillSummary("s2", "no", "public", 1L)
        ));
        assertEquals(1, controller.listSkills().data().size());
        assertEquals(2, controller.listAllSkillsForAdmin().data().size());

        when(registryClient.getSkillDetail("s1"))
                .thenReturn(new NacosAiRegistryClient.SkillDetail("s1", "md", List.of()));
        assertEquals("s1", controller.getSkillDetail("s1").data().name());
        assertThrows(BusinessException.class, () -> controller.getSkillDetail("s2"));

        when(registryClient.listPrompts()).thenReturn(List.of(Map.of("k", "p1")));
        when(registryClient.listMcpServers()).thenReturn(List.of(Map.of("n", "m1")));
        assertEquals(1, controller.listPrompts().data().size());
        assertEquals(1, controller.listMcpServers().data().size());
    }

    @Test
    void shouldDelegateSessionMemoryChatApprovalAndInternalControllers() {
        UUID id = UUID.randomUUID();

        // SessionController
        SessionController sessionCtrl = new SessionController(sessionService);
        when(sessionService.listSessions()).thenReturn(List.of(Map.of("id", id)));
        when(sessionService.createSession("新对话", null, null)).thenReturn(id);
        when(sessionService.listMessages(id)).thenReturn(List.of());
        when(sessionService.getSessionTokenUsage(id)).thenReturn(Map.of("promptTokens", 1L));

        assertEquals(1, sessionCtrl.listSessions().data().size());
        assertEquals(id, sessionCtrl.createSession(null).data().get("id"));
        assertEquals(0, sessionCtrl.updateSession(id, new SessionController.UpdateSessionRequest("t", true)).code());
        assertEquals(0, sessionCtrl.updateSessionModel(id, new SessionController.UpdateSessionModelRequest(id)).code());
        assertEquals(0, sessionCtrl.deleteSession(id).code());
        assertEquals(0, sessionCtrl.listMessages(id).data().size());
        assertEquals(1L, sessionCtrl.getSessionUsage(id).data().get("promptTokens"));

        // AgentChatController
        AgentChatController chatCtrl = new AgentChatController(agentChatService);
        SseEmitter emitter = new SseEmitter();
        when(agentChatService.streamChat(any())).thenReturn(emitter);
        when(agentChatService.reconnectRun("run-1", 5L)).thenReturn(emitter);
        when(agentChatService.reconnectRun("run-1", 3L)).thenReturn(emitter);

        assertEquals(0, chatCtrl.cancelRun("run-1").code());
        assertNotNull(chatCtrl.streamChat(null));
        assertNotNull(chatCtrl.reconnectRun("run-1", "5", null));
        assertNotNull(chatCtrl.reconnectRun("run-1", "bad-num", 3L));

        // MemoryController
        MemoryController memCtrl = new MemoryController(memoryService);
        when(memoryService.listMyMemories("FACT", "k")).thenReturn(List.of(new LongTermMemoryEntity()));
        when(memoryService.createMyMemory(any())).thenReturn(id);
        assertEquals(1, memCtrl.listMyMemories("FACT", "k").data().size());
        assertEquals(id, memCtrl.createMemory(new MemoryController.SaveMemoryRequest("FACT", "c", 0.8f, null)).data().get("id"));
        assertEquals(0, memCtrl.updateMemory(id, new MemoryController.SaveMemoryRequest("FACT", "c2", 0.9f, null)).code());
        assertEquals(0, memCtrl.deleteMemory(id).code());

        // ToolApprovalController
        ToolApprovalController approvalCtrl = new ToolApprovalController(toolExecutionGuard);
        when(toolExecutionGuard.listPendingApprovals(any())).thenReturn(List.of(new ToolExecutionRecordEntity()));
        assertEquals(1, approvalCtrl.listPending().data().size());
        assertEquals(0, approvalCtrl.submitDecision(id, new ToolApprovalController.ApprovalDecisionRequest(true, "ok")).code());
        verify(toolExecutionGuard).submitDecision(eq(id), eq(true), eq("ok"), any());

        // AiExecutionInternalController
        AiExecutionInternalController internalCtrl = new AiExecutionInternalController(unifiedAiExecutionService);
        AiInvokeRequest invokeReq = new AiInvokeRequest(
                AiInvokeMode.DIRECT, "t1", "WF", "1", null, null, null, null, null,
                null, "hi", Map.of(), null, List.of(), List.of(), false, false,
                null, null, null, null, null
        );
        AiInvokeResponse invokeResp = new AiInvokeResponse(
                "r1", "qwen", "OLLAMA", null, "ok", Map.of(), List.of(), List.of(),
                1L, 1L, 0L, 2L, BigDecimal.ZERO, 10L
        );
        when(unifiedAiExecutionService.invoke(invokeReq)).thenReturn(invokeResp);
        assertEquals("ok", internalCtrl.invoke(invokeReq).data().content());

        // AgentRuntimeRedisConfig
        AgentRuntimeRedisConfig redisConfig = new AgentRuntimeRedisConfig();
        RedisMessageListenerContainer container = redisConfig.agentRunCancelListenerContainer(
                mock(RedisConnectionFactory.class), mock(AgentRunCoordinator.class), toolExecutionGuard
        );
        assertNotNull(container);
    }
}
