package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysRoleOrgScopeEntity;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.entity.SysRoleSkillGrantEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.mapper.SysRoleSkillGrantMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.service.RolePermissionCacheService;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemRoleService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SystemRoleServiceImpl} 角色、权限、数据范围与技能白名单服务单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SystemRoleServiceImplTest {

    @Mock
    private SysRoleMapper roleMapper;
    @Mock
    private SysUserAssignmentMapper userAssignmentMapper;
    @Mock
    private SysRolePermissionMapper rolePermissionMapper;
    @Mock
    private SysRoleSkillGrantMapper roleSkillGrantMapper;
    @Mock
    private SysRoleOrgScopeMapper roleOrgScopeMapper;
    @Mock
    private SysOrgMapper orgMapper;
    @Mock
    private RolePermissionCacheService cacheService;
    @Mock
    private SystemOrgService orgService;

    private SystemRoleServiceImpl service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRoleEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRolePermissionEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRoleSkillGrantEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRoleOrgScopeEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysUserAssignmentEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new SystemRoleServiceImpl(
                roleMapper, userAssignmentMapper, rolePermissionMapper,
                roleSkillGrantMapper, roleOrgScopeMapper, orgMapper, cacheService);
        service.setOrgService(orgService);
        UserContextHolder.set(new UserContext(
                UUID.randomUUID().toString(), "admin", "default",
                Set.of("ADMIN"), Set.of("sys:role:create", "sys:role:edit", "sys:role:auth"), true,
                UUID.randomUUID().toString(), "HQ", DataScopeType.ALL, Set.of()
        ));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("角色列表应聚合权限编码、技能白名单与自定义组织数据范围")
    void listRoles_aggregatesRelations() {
        UUID orgId = UUID.randomUUID();
        SysRoleEntity role = buildRole(UUID.randomUUID(), "OPS", false, "CUSTOM");
        SysRolePermissionEntity rp = new SysRolePermissionEntity();
        rp.setRoleCode("OPS");
        rp.setPermCode("menu:chat");
        SysRoleSkillGrantEntity sg = new SysRoleSkillGrantEntity();
        sg.setRoleCode("OPS");
        sg.setSkillName("sql_query");
        SysRoleOrgScopeEntity sc = new SysRoleOrgScopeEntity();
        sc.setRoleCode("OPS");
        sc.setOrgId(orgId);

        when(roleMapper.selectList(any())).thenReturn(List.of(role));
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(rp));
        when(roleSkillGrantMapper.selectList(any())).thenReturn(List.of(sg));
        when(roleOrgScopeMapper.selectList(any())).thenReturn(List.of(sc));

        List<SystemRoleService.RoleItem> items = service.listRoles();
        assertEquals(1, items.size());
        assertEquals(List.of("menu:chat"), items.getFirst().permCodes());
        assertEquals(List.of("sql_query"), items.getFirst().skillNames());
        assertEquals(List.of(orgId), items.getFirst().customOrgIds());
    }

    @Test
    @DisplayName("创建角色、更新数据权限、权限授权（含 ADMIN 保底）、技能授权及级联删除应正常工作")
    void roleLifecycleAndAdminGuards() {
        // 校验非法编码
        assertThrows(BusinessException.class, () -> service.createRole(
                new SystemRoleService.CreateRoleCommand("a", "太短", "", null, null)));

        UUID customOrg = UUID.randomUUID();
        SysOrgEntity activeOrg = new SysOrgEntity();
        activeOrg.setId(customOrg);
        activeOrg.setTenantId("default");
        activeOrg.setStatus(EnableStatus.ACTIVE.name());
        when(roleMapper.selectCount(any())).thenReturn(0L);
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(activeOrg));
        SystemRoleService.RoleItem created = service.createRole(
                new SystemRoleService.CreateRoleCommand("ops_mgr", "运维经理", "desc", "CUSTOM", List.of(customOrg)));
        assertEquals("OPS_MGR", created.roleCode());
        assertEquals(List.of("menu:chat"), created.permCodes());
        assertEquals(List.of(customOrg), created.customOrgIds());
        verify(cacheService).evictRole("default", "OPS_MGR");

        // CUSTOM 范围未选组织或包含已停用组织时必须拒绝
        SysRoleEntity customTarget = buildRole(UUID.randomUUID(), "OPS_MGR", false, "ORG");
        when(roleMapper.selectOne(any())).thenReturn(customTarget);
        BusinessException emptyCustomEx = assertThrows(BusinessException.class,
                () -> service.updateRoleDataScope("OPS_MGR", DataScopeType.CUSTOM.name(), List.of()));
        assertEquals(SystemErrorCode.ROLE_CUSTOM_ORGS_REQUIRED.messageCode(), emptyCustomEx.getMessageCode());

        SysOrgEntity disabledOrg = new SysOrgEntity();
        disabledOrg.setId(customOrg);
        disabledOrg.setTenantId("default");
        disabledOrg.setStatus(EnableStatus.DISABLED.name());
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(disabledOrg));
        BusinessException invalidCustomEx = assertThrows(BusinessException.class,
                () -> service.updateRoleDataScope("OPS_MGR", DataScopeType.CUSTOM.name(), List.of(customOrg)));
        assertEquals(SystemErrorCode.ROLE_CUSTOM_ORG_INVALID.messageCode(), invalidCustomEx.getMessageCode());

        // ADMIN 数据范围不可降级
        SysRoleEntity adminRole = buildRole(UUID.randomUUID(), BuiltInRoleConstants.ROLE_ADMIN, true, "ALL");
        when(roleMapper.selectOne(any())).thenReturn(adminRole);
        assertThrows(BusinessException.class,
                () -> service.updateRoleDataScope("ADMIN", DataScopeType.SELF.name(), List.of()));

        // 普通角色更新数据范围
        SysRoleEntity opsRole = buildRole(UUID.randomUUID(), "OPS_MGR", false, "ORG");
        when(roleMapper.selectOne(any())).thenReturn(opsRole);
        when(cacheService.getPermissionsForRoles("default", List.of("OPS_MGR"))).thenReturn(List.of("menu:chat"));
        when(roleSkillGrantMapper.selectList(any())).thenReturn(List.of());
        SystemRoleService.RoleItem updatedScope = service.updateRoleDataScope("ops_mgr", "ORG_AND_CHILD", List.of());
        assertEquals("ORG_AND_CHILD", updatedScope.dataScope());

        // ADMIN 权限更新自动保底核心角色授权入口
        when(roleMapper.selectCount(any())).thenReturn(1L);
        List<String> adminPerms = service.updateRolePermissions("ADMIN", List.of("menu:chat"));
        assertTrue(adminPerms.contains("menu:system:roles"));
        assertTrue(adminPerms.contains("sys:role:auth"));

        // 技能白名单更新
        List<String> skills = service.updateRoleSkills("OPS_MGR", List.of("skill_a", "skill_a", " "), "alice");
        assertEquals(List.of("skill_a"), skills);

        // 内置 ADMIN 不可删除；普通角色级联删除
        assertThrows(BusinessException.class, () -> service.deleteRole("ADMIN"));
        service.deleteRole("ops_mgr");
        verify(userAssignmentMapper).delete(any());
        verify(roleMapper).delete(any());
        verify(cacheService, org.mockito.Mockito.times(2)).evictRole("default", "OPS_MGR");
    }

    @Test
    @DisplayName("角色规范化、技能白名单解析与权限解析应正确去重并识别管理员")
    void resolveRolesSkillsAndPermissions() {
        assertEquals(List.of("ADMIN", "OPS"), service.normalizeRoles(List.of("admin, ops", "OPS", " ")));
        assertTrue(service.resolvePermissionsForRoles(List.of()).isEmpty());
        assertFalse(service.resolveAllowedSkills(List.of()).isAdmin());

        when(roleMapper.selectCount(any())).thenReturn(1L);
        SysRoleSkillGrantEntity grant = new SysRoleSkillGrantEntity();
        grant.setSkillName("rag_search");
        when(roleSkillGrantMapper.selectList(any())).thenReturn(List.of(grant));

        SystemRoleService.AllowedSkillsResult res = service.resolveAllowedSkills(List.of("admin,ops"));
        assertTrue(res.isAdmin());
        assertEquals(List.of("rag_search"), res.skillNames());
    }

    @Test
    @DisplayName("角色范围配置严格校验输入：null/空白/未知值拒绝且不改动原配置，合法小写 SELF 与创建省略默认值均生效")
    void roleDataScope_strictInputValidationPreservesExistingState() {
        SysRoleEntity existingCustom = buildRole(UUID.randomUUID(), "CUSTOM_ROLE", false, "CUSTOM");
        when(roleMapper.selectOne(any())).thenReturn(existingCustom);

        for (String invalid : new String[]{null, "", "   ", "INVALID_SCOPE"}) {
            clearInvocations(roleMapper, roleOrgScopeMapper);
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.updateRoleDataScope("CUSTOM_ROLE", invalid, List.of()));
            assertEquals(400, ex.getCode());
            assertEquals(SystemErrorCode.ROLE_DATA_SCOPE_INVALID.messageCode(), ex.getMessageCode());
            verify(roleMapper, never()).update(any());
            verify(roleOrgScopeMapper, never()).delete(any());
            verify(roleOrgScopeMapper, never()).insert(any(SysRoleOrgScopeEntity.class));
        }

        // 显式提交合法小写带空白的 " self " 应成功更新为 SELF
        when(cacheService.getPermissionsForRoles("default", List.of("CUSTOM_ROLE"))).thenReturn(List.of("menu:chat"));
        when(roleSkillGrantMapper.selectList(any())).thenReturn(List.of());
        SystemRoleService.RoleItem updatedToSelf = service.updateRoleDataScope("CUSTOM_ROLE", " self ", List.of());
        assertEquals(DataScopeType.SELF.name(), updatedToSelf.dataScope());

        // createRole 省略 dataScope(null) 保留默认 ORG_AND_CHILD，显式传入空白或未知值严格拒绝
        when(roleMapper.selectCount(any())).thenReturn(0L);
        SystemRoleService.RoleItem defaultCreated = service.createRole(
                new SystemRoleService.CreateRoleCommand("NEW_DEF", "默认角色", "", null, null));
        assertEquals(DataScopeType.ORG_AND_CHILD.name(), defaultCreated.dataScope());

        for (String invalid : new String[]{"", "   ", "UNKNOWN"}) {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.createRole(
                    new SystemRoleService.CreateRoleCommand("BAD_ROLE", "非法范围", "", invalid, null)));
            assertEquals(400, ex.getCode());
            assertEquals(SystemErrorCode.ROLE_DATA_SCOPE_INVALID.messageCode(), ex.getMessageCode());
        }
    }

    @Test
    @DisplayName("受限操作者配置角色数据权限须遵守与分配任职一致的授权上限，共享角色与超界组织变更均被拒绝且不写库")
    void roleDataScope_enforcesOperatorScopeCeilingAndSharedRoleHolders() {
        UUID orgA = UUID.randomUUID();
        UUID orgA1 = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UUID orgB1 = UUID.randomUUID();
        UUID operatorId = UUID.randomUUID();

        // 操作者仅拥有 ORG_AND_CHILD(orgA -> [orgA, orgA1])
        UserContextHolder.set(new UserContext(
                operatorId.toString(), "dept_mgr", "default",
                Set.of("DEPT_MGR"), Set.of("sys:role:create", "sys:role:edit"), false,
                orgA.toString(), "ORG_A", DataScopeType.ORG_AND_CHILD, Set.of(orgA.toString(), orgA1.toString())
        ));

        SysRoleEntity sharedRole = buildRole(UUID.randomUUID(), "SHARED_ROLE", false, "ORG");
        when(roleMapper.selectOne(any())).thenReturn(sharedRole);

        // 1. 共享角色有持有人位于范围外组织 orgB -> 即使尝试改为 SELF 或 ORG 也拒绝且不写库
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(
                assignment(orgA, "SHARED_ROLE"),
                assignment(orgB, "SHARED_ROLE")
        ));
        clearInvocations(roleMapper, roleOrgScopeMapper);
        BusinessException sharedEx = assertThrows(BusinessException.class,
                () -> service.updateRoleDataScope("SHARED_ROLE", "ORG", List.of()));
        assertEquals(403, sharedEx.getCode());
        assertEquals(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN.messageCode(), sharedEx.getMessageCode());
        verify(roleMapper, never()).update(any());
        verify(roleOrgScopeMapper, never()).delete(any());

        // 2. 持有人分属 orgA 与 orgA1，但 orgA1 子树包含未授权组织 orgB1 -> 设为 ORG_AND_CHILD 被拒绝且不写库
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(
                assignment(orgA, "SHARED_ROLE"),
                assignment(orgA1, "SHARED_ROLE")
        ));
        when(orgService.resolveOrgSubtreeIds("default", orgA)).thenReturn(List.of(orgA, orgA1));
        when(orgService.resolveOrgSubtreeIds("default", orgA1)).thenReturn(List.of(orgA1, orgB1));
        clearInvocations(roleMapper, roleOrgScopeMapper);
        BusinessException subtreeEx = assertThrows(BusinessException.class,
                () -> service.updateRoleDataScope("SHARED_ROLE", "ORG_AND_CHILD", List.of()));
        assertEquals(403, subtreeEx.getCode());
        assertEquals(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN.messageCode(), subtreeEx.getMessageCode());
        verify(roleMapper, never()).update(any());

        // 3. CUSTOM 集合部分超界 {orgA, orgB} -> 拒绝且不写库
        SysOrgEntity activeA = activeOrg(orgA);
        SysOrgEntity activeB = activeOrg(orgB);
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(activeA, activeB));
        clearInvocations(roleMapper, roleOrgScopeMapper);
        BusinessException customOverlapEx = assertThrows(BusinessException.class,
                () -> service.updateRoleDataScope("SHARED_ROLE", "CUSTOM", List.of(orgA, orgB)));
        assertEquals(403, customOverlapEx.getCode());
        assertEquals(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN.messageCode(), customOverlapEx.getMessageCode());
        verify(roleMapper, never()).update(any());
        verify(roleOrgScopeMapper, never()).delete(any());

        // 4. 合法授权范围内修改：CUSTOM({orgA1}) 属于 [orgA, orgA1] 子集且持有人均在范围内 -> 允许
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(activeOrg(orgA1)));
        when(cacheService.getPermissionsForRoles("default", List.of("SHARED_ROLE"))).thenReturn(List.of("menu:chat"));
        when(roleSkillGrantMapper.selectList(any())).thenReturn(List.of());
        SystemRoleService.RoleItem ok = service.updateRoleDataScope("SHARED_ROLE", "CUSTOM", List.of(orgA1));
        assertEquals(DataScopeType.CUSTOM.name(), ok.dataScope());
        assertEquals(List.of(orgA1), ok.customOrgIds());

        // 5. 创建角色同样不得超出操作者上限（尝试创建 ALL 拒绝）
        when(roleMapper.selectCount(any())).thenReturn(0L);
        BusinessException createAllEx = assertThrows(BusinessException.class, () -> service.createRole(
                new SystemRoleService.CreateRoleCommand("OVER_ALL", "越权全局", "", "ALL", null)));
        assertEquals(403, createAllEx.getCode());
        assertEquals(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN.messageCode(), createAllEx.getMessageCode());
    }

    private SysUserAssignmentEntity assignment(UUID orgId, String roleCode) {
        SysUserAssignmentEntity a = new SysUserAssignmentEntity();
        a.setTenantId("default");
        a.setOrgId(orgId);
        a.setRoleCode(roleCode);
        a.setStatus(EnableStatus.ACTIVE.name());
        return a;
    }

    private SysOrgEntity activeOrg(UUID id) {
        SysOrgEntity org = new SysOrgEntity();
        org.setId(id);
        org.setTenantId("default");
        org.setStatus(EnableStatus.ACTIVE.name());
        return org;
    }

    private SysRoleEntity buildRole(UUID id, String code, boolean admin, String dataScope) {
        SysRoleEntity r = new SysRoleEntity();
        r.setId(id);
        r.setTenantId("default");
        r.setRoleCode(code);
        r.setRoleName(code);
        r.setAdmin(admin);
        r.setDataScope(dataScope);
        return r;
    }
}
