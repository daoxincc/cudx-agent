package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.mybatis.handler.PostgresUuidTypeHandler;
import com.cudx.cloud.admin.entity.AgentAppEntity;
import com.cudx.cloud.admin.entity.AgentAppVersionAssetEntity;
import com.cudx.cloud.admin.entity.AgentAppVersionEntity;
import com.cudx.cloud.admin.entity.RoleAssetGrantEntity;
import com.cudx.cloud.admin.mapper.AgentAppMapper;
import com.cudx.cloud.admin.mapper.AgentAppVersionAssetMapper;
import com.cudx.cloud.admin.mapper.AgentAppVersionMapper;
import com.cudx.cloud.admin.mapper.RoleAssetGrantMapper;
import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.admin.dto.PromptRuntimeConfig;
import com.cudx.cloud.api.admin.enums.AgentMode;
import com.cudx.cloud.api.admin.enums.AssetType;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.enums.VisibilityScope;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AgentAppServiceImpl} 应用生命周期、草稿发布、角色授权与运行期配置解析单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AgentAppServiceImplTest {

    @Mock
    private AgentAppMapper appMapper;
    @Mock
    private AgentAppVersionMapper versionMapper;
    @Mock
    private AgentAppVersionAssetMapper versionAssetMapper;
    @Mock
    private PromptService promptService;
    @Mock
    private RoleAssetGrantMapper grantMapper;

    private AgentAppServiceImpl service;
    private UUID orgId;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        cfg.getTypeHandlerRegistry().register(UUID.class, PostgresUuidTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, AgentAppEntity.class);
        TableInfoHelper.initTableInfo(assistant, AgentAppVersionEntity.class);
        TableInfoHelper.initTableInfo(assistant, AgentAppVersionAssetEntity.class);
        TableInfoHelper.initTableInfo(assistant, RoleAssetGrantEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new AgentAppServiceImpl(appMapper, versionMapper, versionAssetMapper, promptService, grantMapper, new ObjectMapper());
        orgId = UUID.randomUUID();
        UserContextHolder.set(new UserContext(
                "u-admin", "admin", "t1",
                Set.of("ADMIN"), Set.of("agent:app:manage"), true,
                orgId.toString(), "HQ", DataScopeType.ALL, Set.of(orgId.toString())
        ));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("createApp、updateAppMeta、saveDraft、publishApp 与 deleteApp 完整生命周期")
    void appLifecycle_createUpdateDraftPublishAndDelete() {
        // 校验非法参数与重名
        assertThrows(BusinessException.class, () -> service.createApp(null));
        assertThrows(BusinessException.class, () -> service.createApp(
                new AgentAppService.SaveAppCommand("code", " ", "", "", "REACT", "TENANT", "ACTIVE")));
        when(appMapper.selectCount(any())).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.createApp(
                new AgentAppService.SaveAppCommand("dup", "重复", "", "", "REACT", "TENANT", "ACTIVE")));

        // 正常创建
        when(appMapper.selectCount(any())).thenReturn(0L);
        UUID appId = service.createApp(
                new AgentAppService.SaveAppCommand("hr-bot", "HR 助手", "User", "人事问答", "REACT", "TENANT", "ACTIVE"));
        assertNotNull(appId);
        verify(appMapper).insert(any(AgentAppEntity.class));
        verify(versionMapper).insert(any(AgentAppVersionEntity.class));

        // 编辑元信息
        AgentAppEntity app = buildApp(appId, "hr-bot", "HR 助手", null, VisibilityScope.TENANT.name());
        when(appMapper.selectOne(any())).thenReturn(app);
        service.updateAppMeta(appId, new AgentAppService.SaveAppCommand(
                "hr-bot", "HR 智能助手", "Star", "升级版", "WORKFLOW", "ORG", "DISABLED"));
        verify(appMapper).update(org.mockito.ArgumentMatchers.argThat(
                (com.baomidou.mybatisplus.core.conditions.Wrapper<AgentAppEntity> update) ->
                        update.getSqlSet().contains("status") && !update.getSqlSet().contains("published_version_id")));

        // 保存草稿
        AgentAppVersionEntity draft = buildVersion(appId, 0, true);
        when(versionMapper.selectOne(any())).thenReturn(draft);
        UUID modelId = UUID.randomUUID();
        UUID kbId = UUID.randomUUID();
        service.saveDraft(appId, new AgentAppService.SaveDraftCommand(
                modelId, null, "你是专业 HR", List.of(kbId), List.of("skill-a"),
                List.of("tool-a"), List.of("mcp-1"), true, true, "你好", List.of("如何请假？")));
        verify(versionMapper).updateById(draft);
        verify(versionAssetMapper, org.mockito.Mockito.times(4)).insert(any(AgentAppVersionAssetEntity.class));

        // 发布新版本（已有 v1 -> 发布 v2）
        AgentAppVersionEntity v1 = buildVersion(appId, 1, false);
        when(versionMapper.selectList(any())).thenReturn(List.of(v1));
        Map<String, Object> published = service.publishApp(appId);
        assertEquals(2, published.get("versionNo"));

        // 删除应用
        service.deleteApp(appId);
        verify(versionAssetMapper, org.mockito.Mockito.atLeastOnce()).delete(any());
        verify(appMapper).delete(any());
    }

    @Test
    @DisplayName("listApps、listWorkspaceApps、getAppDetail 与角色资产授权 CRUD")
    void queryAndGrants_workAsExpected() {
        UUID appId = UUID.randomUUID();
        UUID pubId = UUID.randomUUID();
        AgentAppEntity app = buildApp(appId, "sales", "销售助手", pubId, VisibilityScope.TENANT.name());
        AgentAppVersionEntity pub = buildVersion(appId, 1, false);
        pub.setId(pubId);
        AgentAppVersionEntity draft = buildVersion(appId, 0, true);

        when(appMapper.selectList(any())).thenReturn(List.of(app));
        when(versionMapper.selectOne(any())).thenReturn(pub);

        List<Map<String, Object>> list = service.listApps("销售");
        assertEquals(1, list.size());
        assertEquals("sales", list.getFirst().get("appCode"));

        List<Map<String, Object>> wsApps = service.listWorkspaceApps();
        assertEquals(1, wsApps.size());
        assertTrue((Boolean) wsApps.getFirst().get("memoryEnabled"));

        // 详情页
        when(appMapper.selectOne(any())).thenReturn(app);
        when(versionMapper.selectOne(any())).thenReturn(draft);
        when(versionMapper.selectList(any())).thenReturn(List.of(pub));
        RoleAssetGrantEntity grant = new RoleAssetGrantEntity();
        grant.setAssetId(appId.toString());
        grant.setRoleCode("SALES");
        when(grantMapper.selectList(any())).thenReturn(List.of(grant));

        Map<String, Object> detail = service.getAppDetail(appId);
        assertEquals(List.of("SALES"), detail.get("grantedRoles"));
        assertNotNull(detail.get("draft"));

        // 授权更新与批量映射
        service.updateAssetGrants(AssetType.AGENT.name(), appId.toString(), List.of("SALES", "ADMIN", "SALES"));
        verify(grantMapper).delete(any());
        Map<String, List<String>> grantMap = service.listAssetGrantMap(AssetType.AGENT.name(), "t1");
        assertEquals(List.of("SALES"), grantMap.get(appId.toString()));
        assertTrue(service.listAssetGrantMap(AssetType.AGENT.name(), " ").isEmpty());
    }

    @Test
    @DisplayName("resolveRuntimeConfig 与 listPublishedRuntimeConfigs 支持 Prompt 合并、异常降级与越权拦截")
    void resolveRuntimeConfig_mergesPromptAndChecksPermissions() {
        UUID appId = UUID.randomUUID();
        UUID pubId = UUID.randomUUID();
        UUID promptVerId = UUID.randomUUID();
        AgentAppEntity app = buildApp(appId, "qa-bot", "问答助手", pubId, VisibilityScope.PRIVATE.name());
        AgentAppVersionEntity pub = buildVersion(appId, 2, false);
        pub.setId(pubId);
        pub.setPromptVersionId(promptVerId);
        pub.setSystemPromptOverride("补充约束");

        when(appMapper.selectOne(any())).thenReturn(app);
        when(versionMapper.selectOne(any())).thenReturn(pub);
        when(promptService.getByVersionId(promptVerId, "t1")).thenReturn(new PromptRuntimeConfig(
                UUID.randomUUID(), "p-qa", "问答模板", promptVerId, 1,
                "基础提示词", "用户问：{{q}}", List.of("q"), Map.of("temperature", 0.2)));

        // 按 ID 解析（合并基础 Prompt + 覆盖提示词）
        AgentAppRuntimeConfig cfg = service.resolveRuntimeConfig(appId, "t1", false);
        assertEquals("基础提示词\n\n补充约束", cfg.systemPrompt());
        assertEquals("p-qa", cfg.promptCode());

        // 按 Code 解析 + Prompt 异常降级仅用覆盖提示词
        when(promptService.getByVersionId(promptVerId, "t1")).thenThrow(new RuntimeException("prompt missing"));
        AgentAppRuntimeConfig byCode = service.resolveRuntimeConfigByCode("qa-bot", "t1");
        assertEquals("补充约束", byCode.systemPrompt());

        // 批量已发布配置
        when(appMapper.selectList(any())).thenReturn(List.of(app));
        assertEquals(1, service.listPublishedRuntimeConfigs("t1").size());
        assertTrue(service.listPublishedRuntimeConfigs(" ").isEmpty());

        // 普通非创建人访问 PRIVATE 应用触发 403
        UserContextHolder.set(new UserContext(
                "u-other", "bob", "t1", Set.of("USER"), Set.of(), false,
                orgId.toString(), "HQ", DataScopeType.SELF, Set.of(orgId.toString())));
        when(grantMapper.selectList(any())).thenReturn(List.of());
        assertThrows(BusinessException.class, () -> service.resolveRuntimeConfig(appId, "t1", false));

        // 跨租户访问触发 403
        UserContextHolder.set(new UserContext(
                "u-other", "bob", "t2", Set.of("ADMIN"), Set.of(), true));
        assertThrows(BusinessException.class, () -> service.resolveRuntimeConfig(appId, "t1", false));
    }

    private AgentAppEntity buildApp(UUID id, String code, String name, UUID pubVersionId, String visibility) {
        AgentAppEntity app = new AgentAppEntity();
        app.setId(id);
        app.setTenantId("t1");
        app.setOrgId(orgId);
        app.setAppCode(code);
        app.setName(name);
        app.setIcon("Cpu");
        app.setDescription("desc");
        app.setMode(AgentMode.REACT.name());
        app.setVisibility(visibility);
        app.setStatus(EnableStatus.ACTIVE.name());
        app.setPublishedVersionId(pubVersionId);
        app.setCreatedBy("u-admin");
        app.setCreatedAt(OffsetDateTime.now());
        app.setUpdatedAt(OffsetDateTime.now());
        return app;
    }

    private AgentAppVersionEntity buildVersion(UUID appId, int versionNo, boolean draft) {
        AgentAppVersionEntity v = new AgentAppVersionEntity();
        v.setId(UUID.randomUUID());
        v.setTenantId("t1");
        v.setAppId(appId);
        v.setVersionNo(versionNo);
        v.setDraft(draft);
        v.setSystemPromptOverride("sys");
        v.setMemoryConfig("{\"enabled\":true}");
        v.setGuardrailConfig("{\"webSearchEnabled\":false}");
        v.setOpeningStatement("hi");
        v.setSuggestedQuestions("[\"q1\"]");
        v.setUpdatedAt(OffsetDateTime.now());
        return v;
    }

    /** 缺少租户时拒绝解析，批量发现返回空结果。 */
    @Test
    void missingTenantCannotResolveApplications() {
        UUID id = UUID.randomUUID();
        for (String tenant : new String[]{null, " "}) {
            assertThrows(BusinessException.class, () -> service.resolveRuntimeConfig(id, tenant, false));
            assertThrows(BusinessException.class, () -> service.resolveRuntimeConfigByCode("demo", tenant));
            assertThrows(BusinessException.class, () -> service.resolveRuntimeConfigByVersion(id, id, tenant));
            assertTrue(service.listPublishedRuntimeConfigs(tenant).isEmpty());
            assertTrue(service.listAssetGrantMap("AGENT", tenant).isEmpty());
        }
        org.mockito.Mockito.verifyNoInteractions(appMapper, versionMapper, grantMapper);
    }

    /** 应用名称和查询编码缺失时不能进入持久层。 */
    @Test
    void invalidMetadataCannotWrite() {
        UUID id = UUID.randomUUID();
        assertThrows(BusinessException.class, () -> service.updateAppMeta(id, null));
        for (String blank : new String[]{null, " "}) {
            assertThrows(BusinessException.class, () -> service.updateAppMeta(id,
                    new AgentAppService.SaveAppCommand("app", blank, null, null, null, null, null)));
            assertThrows(BusinessException.class, () -> service.resolveRuntimeConfigByCode(blank, "t1"));
        }
        org.mockito.Mockito.verifyNoInteractions(appMapper, versionMapper);
    }
}
