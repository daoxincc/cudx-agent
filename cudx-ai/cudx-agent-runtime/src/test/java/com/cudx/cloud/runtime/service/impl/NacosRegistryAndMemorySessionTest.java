package com.cudx.cloud.runtime.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import com.cudx.cloud.runtime.entity.ChatSessionEntity;
import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;
import com.cudx.cloud.runtime.mapper.ChatMessageMapper;
import com.cudx.cloud.runtime.mapper.ChatSessionMapper;
import com.cudx.cloud.runtime.mapper.LongTermMemoryMapper;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.service.MemoryService;
import com.cudx.cloud.runtime.service.SessionService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link NacosAiRegistryClient}、{@link MemoryServiceImpl} 与 {@link SessionServiceImpl} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class NacosRegistryAndMemorySessionTest {

    private static HttpServer nacosServer;
    private static String nacosAddr;
    private static byte[] sampleSkillZip;

    @Mock
    private LongTermMemoryMapper memoryMapper;
    @Mock
    private ChatSessionMapper sessionMapper;
    @Mock
    private ChatMessageMapper messageMapper;

    @BeforeAll
    static void startNacosServer() throws IOException {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, LongTermMemoryEntity.class);
        TableInfoHelper.initTableInfo(assistant, ChatSessionEntity.class);
        TableInfoHelper.initTableInfo(assistant, ChatMessageEntity.class);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("my-skill/SKILL.md"));
            zos.write("# 技能规范\n按步骤执行".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("my-skill/references/guide.md"));
            zos.write("参考手册正文".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        sampleSkillZip = baos.toByteArray();

        nacosServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        nacosServer.createContext("/nacos/v3/auth/user/login", ex -> writeJson(ex, 200,
                "{\"accessToken\":\"tok-123\",\"tokenTtl\":3600}"));
        nacosServer.createContext("/nacos/v3/client/ai/skills/search", ex -> writeJson(ex, 200,
                "{\"data\":{\"pagesAvailable\":1,\"pageItems\":[{\"name\":\"my-skill\",\"description\":\"测试技能\",\"namespaceId\":\"public\",\"updateTime\":1700000000}]}}"));
        nacosServer.createContext("/nacos/v3/client/ai/skills", ex -> {
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.sendResponseHeaders(200, sampleSkillZip.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(sampleSkillZip);
            }
        });
        nacosServer.createContext("/nacos/v3/admin/ai/prompt/list", ex -> writeJson(ex, 200,
                "{\"data\":{\"pageItems\":[{\"promptKey\":\"p1\"}]}}"));
        nacosServer.createContext("/nacos/v3/admin/ai/prompt", ex -> writeJson(ex, 200,
                "{\"data\":{\"template\":\"你好 {{name}}\"}}"));
        nacosServer.createContext("/nacos/v3/admin/ai/mcp/list", ex -> writeJson(ex, 200,
                "{\"data\":{\"pageItems\":[{\"name\":\"mcp-1\"}]}}"));
        nacosServer.start();
        nacosAddr = "127.0.0.1:" + nacosServer.getAddress().getPort();
    }

    @AfterAll
    static void stopNacosServer() {
        if (nacosServer != null) {
            nacosServer.stop(0);
        }
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void loginUser(UUID orgId) {
        UserContextHolder.set(new UserContext(
                "u1", "alice", "t1", Set.of("USER"), Set.of(), false,
                orgId != null ? orgId.toString() : null,
                orgId != null ? orgId.toString() : null,
                DataScopeType.ORG, orgId != null ? Set.of(orgId.toString()) : Set.of()
        ));
    }

    @Test
    void shouldQuerySkillsZipPromptsAndMcpFromNacosAiRegistry() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.cloud.nacos.server-addr", nacosAddr)
                .withProperty("spring.cloud.nacos.discovery.namespace", "public")
                .withProperty("spring.cloud.nacos.username", "nacos")
                .withProperty("spring.cloud.nacos.password", "nacos");
        NacosAiRegistryClient client = new NacosAiRegistryClient(env);

        List<NacosAiRegistryClient.SkillSummary> skills = client.listOnlineSkills();
        assertEquals(1, skills.size());
        assertEquals("my-skill", skills.getFirst().name());

        NacosAiRegistryClient.SkillDetail detail = client.getSkillDetail("my-skill");
        assertTrue(detail.skillMdContent().contains("技能规范"));
        assertEquals(1, detail.resourceFiles().size());

        assertEquals("参考手册正文", client.readSkillResource("my-skill", "references/guide.md"));
        assertTrue(client.readSkillResource("my-skill", "missing.md").contains("未找到"));

        assertEquals(1, client.listPrompts().size());
        assertEquals("你好 {{name}}", client.getPromptTemplate("p1"));
        assertNull(client.getPromptTemplate(" "));
        assertEquals(1, client.listMcpServers().size());

        // 不可达地址降级为空列表
        MockEnvironment badEnv = new MockEnvironment()
                .withProperty("spring.cloud.nacos.server-addr", "127.0.0.1:1");
        NacosAiRegistryClient badClient = new NacosAiRegistryClient(badEnv);
        assertTrue(badClient.listOnlineSkills().isEmpty());
        assertTrue(badClient.listPrompts().isEmpty());
        assertTrue(badClient.listMcpServers().isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldManageRecallAndAsyncExtractMemories() throws Exception {
        MemoryServiceImpl service = new MemoryServiceImpl(memoryMapper);
        assertThrows(BusinessException.class, () -> service.listMyMemories(null, null));

        loginUser(null);
        assertThrows(BusinessException.class, () -> service.createMyMemory(new MemoryService.SaveMemoryCommand("FACT", " ", 0.5f, null)));

        UUID memId = service.createMyMemory(new MemoryService.SaveMemoryCommand("PROFILE", "我偏好简洁回复", 1.5f, "agent-1"));
        assertNotNull(memId);
        verify(memoryMapper).insert(any(LongTermMemoryEntity.class));

        LongTermMemoryEntity existing = new LongTermMemoryEntity();
        existing.setId(memId);
        existing.setTenantId("t1");
        existing.setUserId("u1");
        existing.setAgentId("default_agent");
        existing.setCategory("PROFILE");
        existing.setContent("我偏好简洁的中文技术回复");
        existing.setImportance(0.8f);
        existing.setAccessCount(1);
        existing.setStatus("ACTIVE");

        Page<LongTermMemoryEntity> page = new Page<>(1, 100);
        page.setRecords(List.of(existing));
        when(memoryMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(page);
        assertEquals(1, service.listMyMemories("profile", "简洁").size());

        when(memoryMapper.selectById(memId)).thenReturn(existing);
        service.updateMyMemory(memId, new MemoryService.SaveMemoryCommand("EPISODIC", "更新后的记忆", 0.9f, null));
        verify(memoryMapper).updateById(existing);

        service.deleteMyMemory(memId);
        verify(memoryMapper).update(any(LambdaUpdateWrapper.class));

        // 召回相关性排序与访问计数更新
        assertTrue(service.recallRelevantMemories(null, "u1", "default_agent", "q").isEmpty());
        List<LongTermMemoryEntity> recalled = service.recallRelevantMemories("t1", "u1", "default_agent", "请给我简洁的中文回复");
        assertEquals(1, recalled.size());

        // 异步提炼：短文本或无触发词直接忽略
        service.extractAndSaveMemoryAsync("t1", "u1", "default_agent", UUID.randomUUID(), "短");
        service.extractAndSaveMemoryAsync("t1", "u1", "default_agent", UUID.randomUUID(), "今天天气还不错啊");

        // 触发词命中并异步落库
        CountDownLatch latch = new CountDownLatch(1);
        when(memoryMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        doAnswer(inv -> {
            latch.countDown();
            return 1;
        }).when(memoryMapper).insert(any(LongTermMemoryEntity.class));
        service.extractAndSaveMemoryAsync("t1", "u1", "default_agent", UUID.randomUUID(), "以后请默认使用简体中文回答我的问题");
        assertTrue(latch.await(3, TimeUnit.SECONDS));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldManageSessionsMessagesRollingSummaryAndTokenUsage() {
        SessionServiceImpl service = new SessionServiceImpl(sessionMapper, messageMapper);
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();

        assertThrows(BusinessException.class, service::listSessions);

        loginUser(orgA);
        when(sessionMapper.selectRecentSessionsWithUsage("t1", "u1", orgA)).thenReturn(List.of(Map.of("id", sessionId)));
        assertEquals(1, service.listSessions().size());

        UUID createdId = service.createSession("新对话", UUID.randomUUID());
        assertNotNull(createdId);
        verify(sessionMapper).insert(any(ChatSessionEntity.class));

        // 归属校验与跨组织拒绝
        ChatSessionEntity owned = new ChatSessionEntity();
        owned.setId(sessionId);
        owned.setTenantId("t1");
        owned.setUserId("u1");
        owned.setOrgId(orgA);
        owned.setRollingSummary("历史摘要");
        when(sessionMapper.selectById(sessionId)).thenReturn(owned);

        when(messageMapper.selectSessionTokenUsage(sessionId)).thenReturn(
                Map.of("prompt_tokens", 10L, "completion_tokens", 20L, "cached_tokens", 5L)
        );
        Map<String, Long> usage = service.getSessionTokenUsage(sessionId);
        assertEquals(10L, usage.get("promptTokens"));
        assertEquals(20L, usage.get("completionTokens"));
        assertEquals(5L, usage.get("cachedTokens"));

        service.renameSession(sessionId, "重命名会话");
        service.updateSessionPin(sessionId, true);
        service.updateSessionModel(sessionId, UUID.randomUUID());
        assertEquals("历史摘要", service.getRollingSummaryInternal(sessionId));
        service.updateRollingSummaryInternal(sessionId, "新摘要", UUID.randomUUID());

        when(messageMapper.selectMessagesBySessionId(sessionId)).thenReturn(List.of(Map.of("role", "USER")));
        assertEquals(1, service.listMessages(sessionId).size());

        // 最近上下文消息倒序转正序
        ChatMessageEntity m1 = new ChatMessageEntity();
        m1.setContent("first");
        ChatMessageEntity m2 = new ChatMessageEntity();
        m2.setContent("second");
        Page<ChatMessageEntity> msgPage = new Page<>(1, 10);
        msgPage.setRecords(List.of(m2, m1));
        when(messageMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(msgPage);
        List<ChatMessageEntity> recent = service.listRecentContextMessages(sessionId, UUID.randomUUID(), 10);
        assertEquals("first", recent.get(0).getContent());
        assertEquals("second", recent.get(1).getContent());

        // 消息写入、更新与富元数据保存
        UUID msgId = service.saveMessage(sessionId, "ASSISTANT", "hi", "STREAMING");
        service.updateMessage(msgId, "done", "DONE");
        service.updateMessage(new SessionService.MessageUpdateCommand(
                msgId, "done", "thinking", Map.of("promptTokens", 10L, "completionTokens", 5L, "cachedTokens", 2L), "DONE"));
        service.saveMessageRichMetadata(msgId, "[{\"step\":1}]", "[]");
        verify(messageMapper, org.mockito.Mockito.times(2)).update(any(LambdaUpdateWrapper.class));
        verify(messageMapper).updateRichMetadataJson(msgId, "[{\"step\":1}]", "[]");

        service.deleteSession(sessionId);
        verify(messageMapper).delete(any(LambdaQueryWrapper.class));
        verify(sessionMapper).delete(any(LambdaQueryWrapper.class));

        // 跨组织访问拒绝
        owned.setOrgId(orgB);
        assertThrows(BusinessException.class, () -> service.assertSessionOwned(sessionId));
    }
}
