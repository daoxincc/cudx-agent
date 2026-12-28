package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysRoleOrgScopeEntity;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.entity.SysRoleSkillGrantEntity;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.mapper.SysRoleSkillGrantMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.service.RolePermissionCacheService;
import com.cudx.cloud.system.service.SystemRoleService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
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

    private SystemRoleServiceImpl service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRoleEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRolePermissionEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRoleSkillGrantEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRoleOrgScopeEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new SystemRoleServiceImpl(
                roleMapper, userAssignmentMapper, rolePermissionMapper,
                roleSkillGrantMapper, roleOrgScopeMapper, orgMapper, cacheService);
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
