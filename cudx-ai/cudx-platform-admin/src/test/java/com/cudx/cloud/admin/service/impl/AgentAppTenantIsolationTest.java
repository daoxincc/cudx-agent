package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.admin.entity.AgentAppEntity;
import com.cudx.cloud.admin.entity.AgentAppVersionEntity;
import com.cudx.cloud.admin.entity.RoleAssetGrantEntity;
import com.cudx.cloud.admin.mapper.AgentAppMapper;
import com.cudx.cloud.admin.mapper.AgentAppVersionAssetMapper;
import com.cudx.cloud.admin.mapper.AgentAppVersionMapper;
import com.cudx.cloud.admin.mapper.RoleAssetGrantMapper;
import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AgentAppServiceImpl} 多租户隔离与跨角色/私有资产越权（IDOR）防护单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AgentAppTenantIsolationTest {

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

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), AgentAppEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new AgentAppServiceImpl(appMapper, versionMapper, versionAssetMapper, promptService, grantMapper, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("租户 B 尝试读取、修改、保存草稿、发布或删除租户 A 的 Agent 应用时全部被拦截且零写操作")
    void crossTenantMutations_areBlockedWithoutSideEffects() {
        UUID tenantAAppId = UUID.randomUUID();
        UserContextHolder.set(userContext("u-tenant-b", "tenant-b", Set.of("ADMIN"), Set.of(), true));
        // 按 tenant-b 条件查库返回 null（租户 A 的数据对租户 B 不可见）
        when(appMapper.selectOne(any())).thenReturn(null);

        BusinessException detailEx = assertThrows(BusinessException.class,
                () -> service.getAppDetail(tenantAAppId));
        assertEquals(404, detailEx.getCode());

        AgentAppService.SaveAppCommand metaCmd = new AgentAppService.SaveAppCommand(
                "app-a", "篡改名称", "Cpu", "desc", "CHAT", "TENANT", "ACTIVE");
        BusinessException updateEx = assertThrows(BusinessException.class,
                () -> service.updateAppMeta(tenantAAppId, metaCmd));
        assertEquals(404, updateEx.getCode());

        AgentAppService.SaveDraftCommand draftCmd = new AgentAppService.SaveDraftCommand(
                null, null, "hijack", List.of(), List.of(), List.of(), List.of(),
                false, false, "", List.of());
        BusinessException draftEx = assertThrows(BusinessException.class,
                () -> service.saveDraft(tenantAAppId, draftCmd));
        assertEquals(404, draftEx.getCode());

        BusinessException publishEx = assertThrows(BusinessException.class,
                () -> service.publishApp(tenantAAppId));
        assertEquals(404, publishEx.getCode());

        BusinessException deleteEx = assertThrows(BusinessException.class,
                () -> service.deleteApp(tenantAAppId));
        assertEquals(404, deleteEx.getCode());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<AgentAppEntity>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(appMapper, atLeast(5)).selectOne(captor.capture());
        for (LambdaQueryWrapper<AgentAppEntity> qw : captor.getAllValues()) {
            qw.getSqlSegment();
            assertTrue(qw.getParamNameValuePairs().containsValue("tenant-b"),
                    "跨租户查询必须显式绑定当前用户租户 tenant-b，防止漏租户过滤");
        }

        verify(appMapper, never()).updateById(any(AgentAppEntity.class));
        verify(appMapper, never()).delete(any());
        verify(versionMapper, never()).insert(any(AgentAppVersionEntity.class));
        verify(versionMapper, never()).delete(any());
        verify(grantMapper, never()).delete(any());
    }

    @Test
    @DisplayName("停用反例：已停用（DISABLED）的 Agent 即使有已发布版本，运行期按 ID/Code 解析均必须返回 403")
    void resolveRuntimeConfig_blocksDisabledAppByIdAndCode() {
        UUID appId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        AgentAppEntity disabledApp = buildApp(appId, "tenant-a", "owner-a", VisibilityScope.TENANT, versionId);
        disabledApp.setStatus(EnableStatus.DISABLED.name());

        UserContextHolder.set(userContext("owner-a", "tenant-a", Set.of("ADMIN"), Set.of(), true));
        when(appMapper.selectOne(any())).thenReturn(disabledApp);

        BusinessException byIdEx = assertThrows(BusinessException.class,
                () -> service.resolveRuntimeConfig(appId, "tenant-a", false));
        assertEquals(403, byIdEx.getCode());

        BusinessException byCodeEx = assertThrows(BusinessException.class,
                () -> service.resolveRuntimeConfigByCode(disabledApp.getAppCode(), "tenant-a"));
        assertEquals(403, byCodeEx.getCode());

        verify(versionMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("内部运行期配置解析：租户 B 携带登录上下文伪造租户 A 参数时拒绝跨租户访问")
    void resolveRuntimeConfig_blocksCrossTenantSpoofing() {
        UUID appId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        AgentAppEntity tenantAApp = buildApp(appId, "tenant-a", "owner-a", VisibilityScope.TENANT, versionId);

        UserContextHolder.set(userContext("u-b", "tenant-b", Set.of("USER"), Set.of(), false));
        when(appMapper.selectOne(any())).thenReturn(tenantAApp);

        BusinessException byIdEx = assertThrows(BusinessException.class,
                () -> service.resolveRuntimeConfig(appId, "tenant-a", false));
        assertEquals(403, byIdEx.getCode());

        BusinessException byCodeEx = assertThrows(BusinessException.class,
                () -> service.resolveRuntimeConfigByCode("app-a", "tenant-a"));
        assertEquals(403, byCodeEx.getCode());

        verify(versionMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("同租户私有应用（PRIVATE）：拒绝非创建人越权访问，放行创建人")
    void resolveRuntimeConfig_enforcesPrivateVisibility() {
        UUID appId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        AgentAppEntity privateApp = buildApp(appId, "tenant-a", "creator-1", VisibilityScope.PRIVATE, versionId);
        AgentAppVersionEntity published = buildPublishedVersion(versionId, appId, "tenant-a");

        when(appMapper.selectOne(any())).thenReturn(privateApp);

        // 非创建人（普通用户）被拒绝
        UserContextHolder.set(userContext("other-user", "tenant-a", Set.of("USER"), Set.of(), false));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolveRuntimeConfig(appId, "tenant-a", false));
        assertEquals(403, ex.getCode());

        // 创建人放行
        UserContextHolder.set(userContext("creator-1", "tenant-a", Set.of("USER"), Set.of(), false));
        when(versionMapper.selectById(versionId)).thenReturn(published);
        AgentAppRuntimeConfig config = service.resolveRuntimeConfig(appId, "tenant-a", false);
        assertNotNull(config);
        assertEquals(appId, config.appId());
    }

    @Test
    @DisplayName("同租户配置角色白名单的应用：优先按白名单校验，无授权角色拒绝，具备授权角色放行")
    void resolveRuntimeConfig_enforcesRoleWhitelistOverTenantVisibility() {
        UUID appId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        AgentAppEntity roleApp = buildApp(appId, "tenant-a", "creator-1", VisibilityScope.TENANT, versionId);
        AgentAppVersionEntity published = buildPublishedVersion(versionId, appId, "tenant-a");

        RoleAssetGrantEntity grant = new RoleAssetGrantEntity();
        grant.setTenantId("tenant-a");
        grant.setAssetId(appId.toString());
        grant.setRoleCode("FINANCE_ANALYST");

        when(appMapper.selectOne(any())).thenReturn(roleApp);
        when(grantMapper.selectList(any())).thenReturn(List.of(grant));

        // 不在角色白名单内的用户被拒绝
        UserContextHolder.set(userContext("u-sales", "tenant-a", Set.of("SALES"), Set.of(), false));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolveRuntimeConfig(appId, "tenant-a", false));
        assertEquals(403, ex.getCode());

        // 命中授权角色的用户放行
        UserContextHolder.set(userContext("u-fin", "tenant-a", Set.of("FINANCE_ANALYST"), Set.of(), false));
        when(versionMapper.selectById(versionId)).thenReturn(published);
        AgentAppRuntimeConfig config = service.resolveRuntimeConfig(appId, "tenant-a", false);
        assertNotNull(config);
        assertEquals(appId, config.appId());
    }

    @Test
    @DisplayName("同租户组织可见应用（ORG）：拒绝授权组织外的用户，放行所属组织内用户")
    void resolveRuntimeConfig_enforcesOrgVisibility() {
        UUID appId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        AgentAppEntity orgApp = buildApp(appId, "tenant-a", "creator-1", VisibilityScope.ORG, versionId);
        orgApp.setOrgId(orgA);
        AgentAppVersionEntity published = buildPublishedVersion(versionId, appId, "tenant-a");

        when(appMapper.selectOne(any())).thenReturn(orgApp);
        when(grantMapper.selectList(any())).thenReturn(List.of());

        // 仅允许访问组织 B 的用户被拒绝
        UserContextHolder.set(new UserContext(
                "u-org-b", "u-org-b", "tenant-a",
                Set.of("USER"), Set.of(), false,
                orgB.toString(), "ORG_B", DataScopeType.ORG_AND_CHILD, Set.of(orgB.toString())
        ));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolveRuntimeConfig(appId, "tenant-a", false));
        assertEquals(403, ex.getCode());

        // 允许访问组织 A 的用户放行
        UserContextHolder.set(new UserContext(
                "u-org-a", "u-org-a", "tenant-a",
                Set.of("USER"), Set.of(), false,
                orgA.toString(), "ORG_A", DataScopeType.ORG_AND_CHILD, Set.of(orgA.toString())
        ));
        when(versionMapper.selectById(versionId)).thenReturn(published);
        AgentAppRuntimeConfig config = service.resolveRuntimeConfig(appId, "tenant-a", false);
        assertNotNull(config);
        assertEquals(appId, config.appId());
    }

    @Test
    @DisplayName("草稿调试权限防护：普通用户禁止以 useDraft=true 越权调试他人全租户可见应用的草稿")
    void resolveRuntimeConfig_blocksUnauthorizedDraftDebug() {
        UUID appId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        AgentAppEntity tenantApp = buildApp(appId, "tenant-a", "creator-1", VisibilityScope.TENANT, versionId);

        when(appMapper.selectOne(any())).thenReturn(tenantApp);
        UserContextHolder.set(userContext("u-viewer", "tenant-a", Set.of("USER"), Set.of("ai:chat:use"), false));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.resolveRuntimeConfig(appId, "tenant-a", true));
        assertEquals(403, ex.getCode());
        verify(versionMapper, never()).selectOne(any());
    }

    @Test
    @DisplayName("缺失登录态或租户标识为空时按 Fail-Closed 策略返回 401")
    void listApps_failsClosedWhenUnauthenticatedOrMissingTenant() {
        // 无上下文
        UserContextHolder.clear();
        BusinessException noCtxEx = assertThrows(BusinessException.class, () -> service.listApps(null));
        assertEquals(401, noCtxEx.getCode());

        // 租户标识为空白
        UserContextHolder.set(userContext("u-1", "   ", Set.of("USER"), Set.of(), false));
        BusinessException blankTenantEx = assertThrows(BusinessException.class, () -> service.listApps(null));
        assertEquals(401, blankTenantEx.getCode());
    }

    private static UserContext userContext(String userId, String tenantId,
                                           Set<String> roles, Set<String> perms, boolean admin) {
        return new UserContext(
                userId, userId, tenantId,
                roles, perms, admin,
                null, null, DataScopeType.SELF, Set.of()
        );
    }

    private static AgentAppEntity buildApp(UUID appId, String tenantId, String createdBy,
                                           VisibilityScope visibility, UUID publishedVersionId) {
        AgentAppEntity app = new AgentAppEntity();
        app.setId(appId);
        app.setTenantId(tenantId);
        app.setAppCode("app-" + appId.toString().substring(0, 6));
        app.setName("测试应用");
        app.setMode("CHAT");
        app.setVisibility(visibility.name());
        app.setStatus(EnableStatus.ACTIVE.name());
        app.setCreatedBy(createdBy);
        app.setPublishedVersionId(publishedVersionId);
        return app;
    }

    private static AgentAppVersionEntity buildPublishedVersion(UUID versionId, UUID appId, String tenantId) {
        AgentAppVersionEntity v = new AgentAppVersionEntity();
        v.setId(versionId);
        v.setAppId(appId);
        v.setTenantId(tenantId);
        v.setVersionNo(1);
        v.setDraft(false);
        v.setSystemPromptOverride("system prompt");
        v.setMemoryConfig("{\"enabled\":true}");
        v.setGuardrailConfig("{\"webSearchEnabled\":false}");
        return v;
    }
}
