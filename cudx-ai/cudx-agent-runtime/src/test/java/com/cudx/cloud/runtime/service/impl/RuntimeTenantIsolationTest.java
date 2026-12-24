package com.cudx.cloud.runtime.service.impl;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.entity.ChatSessionEntity;
import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;
import com.cudx.cloud.runtime.mapper.ChatMessageMapper;
import com.cudx.cloud.runtime.mapper.ChatSessionMapper;
import com.cudx.cloud.runtime.mapper.LongTermMemoryMapper;
import com.cudx.cloud.runtime.service.MemoryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SessionServiceImpl} 与 {@link MemoryServiceImpl} 多租户、跨用户与跨组织越权防护单元测试。
 */
@ExtendWith(MockitoExtension.class)
class RuntimeTenantIsolationTest {

    @Mock
    private ChatSessionMapper sessionMapper;

    @Mock
    private ChatMessageMapper messageMapper;

    @Mock
    private LongTermMemoryMapper memoryMapper;

    private SessionServiceImpl sessionService;
    private MemoryServiceImpl memoryService;

    @BeforeEach
    void setUp() {
        sessionService = new SessionServiceImpl(sessionMapper, messageMapper);
        memoryService = new MemoryServiceImpl(memoryMapper);
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("会话跨租户越权：即使 userId 相同，租户 B 读写删租户 A 会话全部返回 403 且零写操作")
    void session_blocksCrossTenantAccessEvenWithSameUserId() {
        UUID sessionId = UUID.randomUUID();
        UUID orgA = UUID.randomUUID();
        ChatSessionEntity tenantASession = buildSession(sessionId, "tenant-a", "u-same", orgA);
        when(sessionMapper.selectById(sessionId)).thenReturn(tenantASession);

        UserContextHolder.set(userContext("u-same", "tenant-b", orgA));

        assertEquals(403, assertThrows(BusinessException.class,
                () -> sessionService.assertSessionOwned(sessionId)).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> sessionService.listMessages(sessionId)).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> sessionService.getSessionTokenUsage(sessionId)).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> sessionService.renameSession(sessionId, "篡改标题")).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> sessionService.updateSessionModel(sessionId, UUID.randomUUID())).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> sessionService.updateSessionPin(sessionId, true)).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> sessionService.deleteSession(sessionId)).getCode());

        verify(sessionMapper, never()).update(any());
        verify(sessionMapper, never()).delete(any());
        verify(messageMapper, never()).delete(any());
        verify(messageMapper, never()).selectMessagesBySessionId(any());
    }

    @Test
    @DisplayName("会话同租户跨用户越权：用户 B 尝试访问或删除用户 A 会话返回 403")
    void session_blocksCrossUserAccessWithinSameTenant() {
        UUID sessionId = UUID.randomUUID();
        UUID orgA = UUID.randomUUID();
        ChatSessionEntity userASession = buildSession(sessionId, "tenant-a", "u-alice", orgA);
        when(sessionMapper.selectById(sessionId)).thenReturn(userASession);

        UserContextHolder.set(userContext("u-bob", "tenant-a", orgA));

        assertEquals(403, assertThrows(BusinessException.class,
                () -> sessionService.listMessages(sessionId)).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> sessionService.deleteSession(sessionId)).getCode());
        verify(sessionMapper, never()).delete(any());
        verify(messageMapper, never()).delete(any());
    }

    @Test
    @DisplayName("会话同用户跨激活组织越权：切换至组织 B 后禁止访问组织 A 下创建的会话，切回组织 A 后放行")
    void session_blocksCrossOrgAccessForSameUser() {
        UUID sessionId = UUID.randomUUID();
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        ChatSessionEntity orgASession = buildSession(sessionId, "tenant-a", "u-alice", orgA);
        when(sessionMapper.selectById(sessionId)).thenReturn(orgASession);

        // 切换到组织 B：拦截
        UserContextHolder.set(userContext("u-alice", "tenant-a", orgB));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> sessionService.assertSessionOwned(sessionId));
        assertEquals(403, ex.getCode());

        // 切回组织 A：放行
        UserContextHolder.set(userContext("u-alice", "tenant-a", orgA));
        assertDoesNotThrow(() -> sessionService.assertSessionOwned(sessionId));
    }

    @Test
    @DisplayName("会话服务缺失登录态或租户上下文时 Fail-Closed 返回 401")
    void session_failsClosedWithoutTenantContext() {
        UserContextHolder.clear();
        assertEquals(401, assertThrows(BusinessException.class,
                () -> sessionService.listSessions()).getCode());

        UserContextHolder.set(userContext("u-alice", "", null));
        assertEquals(401, assertThrows(BusinessException.class,
                () -> sessionService.assertSessionOwned(UUID.randomUUID())).getCode());
    }

    @Test
    @DisplayName("长期记忆跨租户与跨用户越权：禁止编辑或软删除他租户/他用户记忆，且已删除记忆不可再操作")
    void memory_blocksCrossTenantCrossUserAndDeletedRecords() {
        UUID memoryId = UUID.randomUUID();
        LongTermMemoryEntity tenantAMemory = new LongTermMemoryEntity();
        tenantAMemory.setId(memoryId);
        tenantAMemory.setTenantId("tenant-a");
        tenantAMemory.setUserId("u-alice");
        tenantAMemory.setStatus("ACTIVE");
        tenantAMemory.setContent("偏好使用中文回复");

        when(memoryMapper.selectById(memoryId)).thenReturn(tenantAMemory);
        MemoryService.SaveMemoryCommand cmd = new MemoryService.SaveMemoryCommand(
                "PROFILE", "被篡改的记忆", 0.9f, "default_agent");

        // 1. 跨租户（相同 userId）
        UserContextHolder.set(userContext("u-alice", "tenant-b", null));
        assertEquals(404, assertThrows(BusinessException.class,
                () -> memoryService.updateMyMemory(memoryId, cmd)).getCode());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> memoryService.deleteMyMemory(memoryId)).getCode());

        // 2. 同租户跨用户
        UserContextHolder.set(userContext("u-bob", "tenant-a", null));
        assertEquals(404, assertThrows(BusinessException.class,
                () -> memoryService.updateMyMemory(memoryId, cmd)).getCode());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> memoryService.deleteMyMemory(memoryId)).getCode());

        // 3. 本人操作已软删除记忆
        tenantAMemory.setStatus("DELETED");
        UserContextHolder.set(userContext("u-alice", "tenant-a", null));
        assertEquals(404, assertThrows(BusinessException.class,
                () -> memoryService.updateMyMemory(memoryId, cmd)).getCode());

        verify(memoryMapper, never()).updateById(any(LongTermMemoryEntity.class));
        verify(memoryMapper, never()).update(any());
    }

    @Test
    @DisplayName("长期记忆召回：缺少租户或用户标识时直接返回空列表不查询数据库")
    void memory_recallReturnsEmptyWhenTenantOrUserMissing() {
        List<LongTermMemoryEntity> noTenant = memoryService.recallRelevantMemories(null, "u-1", "default_agent", "hi");
        List<LongTermMemoryEntity> noUser = memoryService.recallRelevantMemories("tenant-a", null, "default_agent", "hi");

        assertTrue(noTenant.isEmpty());
        assertTrue(noUser.isEmpty());
        verify(memoryMapper, never()).selectPage(any(), any());
    }

    private static ChatSessionEntity buildSession(UUID id, String tenantId, String userId, UUID orgId) {
        ChatSessionEntity session = new ChatSessionEntity();
        session.setId(id);
        session.setTenantId(tenantId);
        session.setUserId(userId);
        session.setOrgId(orgId);
        session.setTitle("机密会话");
        return session;
    }

    private static UserContext userContext(String userId, String tenantId, UUID activeOrg) {
        String orgStr = activeOrg != null ? activeOrg.toString() : null;
        Set<String> allowedOrgs = orgStr != null ? Set.of(orgStr) : Set.of();
        return new UserContext(
                userId, userId, tenantId,
                Set.of("USER"), Set.of(), false,
                orgStr, orgStr != null ? "ORG" : null, DataScopeType.SELF, allowedOrgs
        );
    }
}
