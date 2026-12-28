package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.system.dto.UserPageQuery;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemRoleService;
import com.cudx.cloud.system.service.SystemUserService;
import com.cudx.cloud.system.service.UserNameCacheService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SystemUserServiceImpl} 用户管理、多组织任职与数据权限过滤单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SystemUserServiceImplTest {

    @Mock
    private SysUserMapper userMapper;
    @Mock
    private SysUserAssignmentMapper userAssignmentMapper;
    @Mock
    private SysOrgMapper orgMapper;
    @Mock
    private SysRoleMapper roleMapper;
    @Mock
    private UserNameCacheService userNameCacheService;
    @Mock
    private SystemRoleService roleService;
    @Mock
    private SystemOrgService orgService;

    private SystemUserServiceImpl service;
    private UUID orgId;
    private UUID userId;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, SysUserEntity.class);
        TableInfoHelper.initTableInfo(assistant, SysUserAssignmentEntity.class);
        TableInfoHelper.initTableInfo(assistant, SysOrgEntity.class);
        TableInfoHelper.initTableInfo(assistant, SysRoleEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new SystemUserServiceImpl(
                userMapper, userAssignmentMapper, orgMapper, roleMapper,
                userNameCacheService, roleService, orgService);
        orgId = UUID.randomUUID();
        userId = UUID.randomUUID();
        UserContextHolder.set(new UserContext(
                UUID.randomUUID().toString(), "admin", "default",
                Set.of("ADMIN"), Set.of(), true,
                orgId.toString(), "HQ", DataScopeType.ALL, Set.of(orgId.toString())
        ));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("listUsers、listActiveUserIds 与 listUserOptions 组装返回正确结果")
    void listUsers_activeIds_andOptions() {
        SysUserEntity user = buildUser(userId, "alice", "爱丽丝", "a@example.com", EnableStatus.ACTIVE.name());
        SysUserAssignmentEntity assign = buildAssignment(userId, orgId, "USER", true);
        SysOrgEntity org = buildOrg(orgId, "HQ", "总部");
        SysRoleEntity role = new SysRoleEntity();
        role.setRoleCode("USER");
        role.setRoleName("普通用户");

        when(userMapper.selectList(any())).thenReturn(List.of(user));
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(assign));
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(org));
        when(roleMapper.selectList(any())).thenReturn(List.of(role));

        List<SystemUserService.UserItem> users = service.listUsers();
        assertEquals(1, users.size());
        assertEquals("alice", users.getFirst().username());
        assertEquals(List.of("USER"), users.getFirst().roleCodes());
        assertEquals("总部", users.getFirst().assignments().getFirst().orgName());

        List<String> activeIds = service.listActiveUserIds(" ");
        assertEquals(List.of(userId.toString()), activeIds);

        Page<SysUserEntity> optPage = new Page<>(1, 10);
        optPage.setRecords(List.of(user));
        when(userMapper.selectPage(any(), any())).thenReturn(optPage);

        assertEquals(1, service.listUserOptions("ali", null, "active", 200).size());
        assertEquals(1, service.listUserOptions(null, List.of(userId), null, 0).size());
    }

    @Test
    @DisplayName("pageUsers 支持 SELF / ORG 数据权限及组织、角色、关键字、状态组合过滤")
    void pageUsers_handlesDataScopeAndFilters() {
        SysUserEntity user = buildUser(userId, "bob", "鲍勃", "b@example.com", EnableStatus.ACTIVE.name());
        SysUserAssignmentEntity assign = buildAssignment(userId, orgId, "EDITOR", true);

        // 1. ALL 权限 + 组织/角色/关键字/状态过滤
        when(orgService.resolveOrgSubtreeIds("default", orgId)).thenReturn(List.of(orgId));
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(assign));
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(buildOrg(orgId, "HQ", "总部")));
        when(roleMapper.selectList(any())).thenReturn(List.of());
        Page<SysUserEntity> page = new Page<>(1, 10);
        page.setRecords(List.of(user));
        page.setTotal(1);
        when(userMapper.selectPage(any(), any())).thenReturn(page);

        UserPageQuery q = new UserPageQuery();
        q.setKeyword("bob");
        q.setStatus("active");
        q.setRoleCode("editor");
        q.setOrgId(orgId);
        q.setPageNum(1);
        q.setPageSize(10);
        PageResult<SystemUserService.UserItem> res = service.pageUsers(q);
        assertEquals(1, res.total());
        assertEquals("bob", res.records().getFirst().username());

        // 2. SELF 数据权限：非法 userId 直接返回空页
        UserContextHolder.set(new UserContext(
                "not-a-uuid", "guest", "default",
                Set.of("GUEST"), Set.of(), false,
                orgId.toString(), "HQ", DataScopeType.SELF, Set.of()
        ));
        assertTrue(service.pageUsers(new UserPageQuery()).records().isEmpty());

        // 3. ORG 数据权限：allowedOrgs 为空返回空页
        UserContextHolder.set(new UserContext(
                userId.toString(), "mgr", "default",
                Set.of("MGR"), Set.of(), false,
                null, null, DataScopeType.ORG, Set.of()
        ));
        assertTrue(service.pageUsers(new UserPageQuery()).records().isEmpty());

        // 4. ORG 数据权限 + 组织下无成员返回空页
        UserContextHolder.set(new UserContext(
                userId.toString(), "mgr", "default",
                Set.of("MGR"), Set.of(), false,
                orgId.toString(), "HQ", DataScopeType.ORG, Set.of(orgId.toString())
        ));
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of());
        assertTrue(service.pageUsers(new UserPageQuery()).records().isEmpty());

        // 5. 未认证上下文按 Fail-Closed 返回空页
        UserContextHolder.clear();
        assertTrue(service.pageUsers(new UserPageQuery()).records().isEmpty());
    }

    @Test
    @DisplayName("createUser 校验非法入参、重名，并支持默认角色/组织任职创建")
    void createUser_validatesAndPersistsWithFallbackAssignment() {
        assertThrows(BusinessException.class, () -> service.createUser(
                new SystemUserService.CreateUserCommand("a", "123456", "昵称", "", null, null)));
        assertThrows(BusinessException.class, () -> service.createUser(
                new SystemUserService.CreateUserCommand("valid_user", "123", "昵称", "", null, null)));
        assertThrows(BusinessException.class, () -> service.createUser(
                new SystemUserService.CreateUserCommand("valid_user", "123456", "  ", "", null, null)));

        when(userMapper.selectCount(any())).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.createUser(
                new SystemUserService.CreateUserCommand("dup_user", "123456", "重名", "", null, null)));

        // 正常创建（无显式 assignments 时回落至当前激活组织 + 默认 GUEST 角色）
        when(userMapper.selectCount(any())).thenReturn(0L);
        when(roleService.normalizeRoleCode(BuiltInRoleConstants.ROLE_GUEST)).thenReturn(BuiltInRoleConstants.ROLE_GUEST);
        when(orgMapper.selectById(orgId)).thenReturn(buildOrg(orgId, "HQ", "总部"));
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(buildOrg(orgId, "HQ", "总部")));
        when(roleMapper.selectList(any())).thenReturn(List.of());

        SystemUserService.UserItem item = service.createUser(
                new SystemUserService.CreateUserCommand("New_User", "Pass1234", "新用户", "n@example.com", null, null));
        assertEquals("new_user", item.username());
        verify(userMapper).insert(any(SysUserEntity.class));
        verify(userNameCacheService).putUserName(any(), any());
    }

    @Test
    @DisplayName("updateUser、updateUserRoles、updateUserAssignments 与 deleteUser 核心分支与保护逻辑")
    void updateAndDeleteUser_enforcesGuardsAndUpdates() {
        SysUserEntity admin = buildUser(userId, "admin", "管理员", "admin@example.com", EnableStatus.ACTIVE.name());
        admin.setLastActiveOrgId(UUID.randomUUID());

        // 用户不存在
        when(userMapper.selectOne(any())).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.updateUser(
                userId, new SystemUserService.UpdateUserCommand("新名", "", "ACTIVE", null)));

        // 内置 admin 禁止禁用
        when(userMapper.selectOne(any())).thenReturn(admin);
        assertThrows(BusinessException.class, () -> service.updateUser(
                userId, new SystemUserService.UpdateUserCommand("管理员", "", "DISABLED", null)));

        // 重置密码过短
        assertThrows(BusinessException.class, () -> service.updateUser(
                userId, new SystemUserService.UpdateUserCommand("管理员", "", "ACTIVE", "123")));

        // 正常更新 + 重置密码
        service.updateUser(userId, new SystemUserService.UpdateUserCommand("超级管理员", "a@b.c", "ACTIVE", "NewPass123"));
        verify(userMapper).update(any());
        verify(userNameCacheService).putUserName(userId, "超级管理员");

        // 内置 admin 不可清空任职或去掉 ADMIN 角色
        assertThrows(BusinessException.class, () -> service.updateUserAssignments(userId, List.of()));
        when(roleService.normalizeRoleCode("USER")).thenReturn("USER");
        when(orgMapper.selectById(orgId)).thenReturn(buildOrg(orgId, "HQ", "总部"));
        assertThrows(BusinessException.class, () -> service.updateUserAssignments(
                userId, List.of(new SystemUserService.UserAssignmentCommand(orgId, "USER", "职员", true))));

        // 普通用户清空任职并清理 lastActiveOrgId
        UUID normalId = UUID.randomUUID();
        SysUserEntity normal = buildUser(normalId, "alice", "爱丽丝", "", EnableStatus.ACTIVE.name());
        normal.setLastActiveOrgId(orgId);
        when(userMapper.selectOne(any())).thenReturn(normal);
        assertTrue(service.updateUserAssignments(normalId, List.of()).isEmpty());

        // updateUserRoles 兼容方法
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(buildAssignment(normalId, orgId, "USER", true)));
        when(roleService.normalizeRoles(List.of("USER"))).thenReturn(List.of("USER"));
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(buildOrg(orgId, "HQ", "总部")));
        when(roleMapper.selectList(any())).thenReturn(List.of());
        List<String> updatedRoles = service.updateUserRoles(normalId, List.of("USER"));
        assertEquals(List.of("USER"), updatedRoles);

        // deleteUser：禁止删自己、禁止删内置 admin、正常删除普通用户
        assertThrows(BusinessException.class, () -> service.deleteUser(normalId, normalId.toString()));
        when(userMapper.selectOne(any())).thenReturn(admin);
        assertThrows(BusinessException.class, () -> service.deleteUser(userId, "other"));

        when(userMapper.selectOne(any())).thenReturn(normal);
        service.deleteUser(normalId, "other");
        verify(userMapper).deleteById(normalId);
        verify(userNameCacheService).evictUserName(normalId);

        // 删除不存在用户静默返回
        UUID missingId = UUID.randomUUID();
        when(userMapper.selectOne(any())).thenReturn(null);
        service.deleteUser(missingId, "other");
        verify(userMapper, never()).deleteById(missingId);
    }

    @Test
    @DisplayName("非管理员操作其他组织用户、管理员账号或尝试垂直提权分配高权限角色时必须拒绝")
    void nonAdminGuards_preventHorizontalAndVerticalEscalation() {
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UUID mgrId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        UUID adminTargetId = UUID.randomUUID();

        UserContextHolder.set(new UserContext(
                mgrId.toString(), "dept_mgr", "default",
                Set.of("DEPT_MGR"), Set.of("sys:user:edit", "sys:user:delete"), false,
                orgA.toString(), "ORG_A", DataScopeType.ORG, Set.of(orgA.toString())
        ));

        // 1. 跨组织修改与删除被拒绝
        SysUserEntity otherOrgUser = buildUser(targetId, "bob_b", "外部员工", "", EnableStatus.ACTIVE.name());
        when(userMapper.selectOne(any())).thenReturn(otherOrgUser);
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(buildAssignment(targetId, orgB, "USER", true)));
        when(roleMapper.selectList(any())).thenReturn(List.of());

        BusinessException crossOrgUpdate = assertThrows(BusinessException.class,
                () -> service.updateUser(targetId, new SystemUserService.UpdateUserCommand("改名", "", "ACTIVE", null)));
        assertEquals(403, crossOrgUpdate.getCode());

        BusinessException crossOrgDelete = assertThrows(BusinessException.class,
                () -> service.deleteUser(targetId, mgrId.toString()));
        assertEquals(403, crossOrgDelete.getCode());

        // 2. 尝试修改管理员账号（重置密码/禁用）被拒绝
        SysUserEntity adminUser = buildUser(adminTargetId, "admin", "系统管理员", "", EnableStatus.ACTIVE.name());
        when(userMapper.selectOne(any())).thenReturn(adminUser);
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(buildAssignment(adminTargetId, orgA, "ADMIN", true)));
        BusinessException modifyAdmin = assertThrows(BusinessException.class,
                () -> service.updateUser(adminTargetId, new SystemUserService.UpdateUserCommand("黑客", "", "ACTIVE", "123456")));
        assertEquals(403, modifyAdmin.getCode());

        // 3. 尝试给自己或同部门用户授予 ADMIN 或更宽数据权限角色（如 ALL）被拒绝（防垂直提权）
        SysUserEntity sameOrgUser = buildUser(targetId, "alice_a", "本部门员工", "", EnableStatus.ACTIVE.name());
        when(userMapper.selectOne(any())).thenReturn(sameOrgUser);
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(buildAssignment(targetId, orgA, "USER", true)));
        when(orgMapper.selectById(orgA)).thenReturn(buildOrg(orgA, "ORG_A", "研发部"));

        when(roleService.normalizeRoleCode("ADMIN")).thenReturn("ADMIN");
        BusinessException grantAdmin = assertThrows(BusinessException.class,
                () -> service.updateUserAssignments(targetId,
                        List.of(new SystemUserService.UserAssignmentCommand(orgA, "ADMIN", "超管", true))));
        assertEquals(403, grantAdmin.getCode());

        SysRoleEntity allScopeRole = new SysRoleEntity();
        allScopeRole.setRoleCode("TENANT_VIEWER");
        allScopeRole.setAdmin(false);
        allScopeRole.setDataScope(DataScopeType.ALL.name());
        when(roleService.normalizeRoleCode("TENANT_VIEWER")).thenReturn("TENANT_VIEWER");
        when(roleMapper.selectList(any())).thenReturn(List.of()).thenReturn(List.of(allScopeRole));
        BusinessException grantWiderScope = assertThrows(BusinessException.class,
                () -> service.updateUserAssignments(targetId,
                        List.of(new SystemUserService.UserAssignmentCommand(orgA, "TENANT_VIEWER", "全局", true))));
        assertEquals(403, grantWiderScope.getCode());

        // 4. 跨组织共享账号：非全量组织管理员不能删除在其他组织也有任职的账号
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(
                buildAssignment(targetId, orgA, "USER", true),
                buildAssignment(targetId, orgB, "USER", false)
        ));
        when(roleMapper.selectList(any())).thenReturn(List.of());
        BusinessException deleteShared = assertThrows(BusinessException.class,
                () -> service.deleteUser(targetId, mgrId.toString()));
        assertEquals(403, deleteShared.getCode());
    }

    private SysUserEntity buildUser(UUID id, String username, String nickname, String email, String status) {
        SysUserEntity u = new SysUserEntity();
        u.setId(id);
        u.setTenantId("default");
        u.setUsername(username);
        u.setNickname(nickname);
        u.setEmail(email);
        u.setStatus(status);
        u.setCreatedAt(OffsetDateTime.now());
        return u;
    }

    private SysUserAssignmentEntity buildAssignment(UUID uid, UUID oid, String roleCode, boolean primary) {
        SysUserAssignmentEntity a = new SysUserAssignmentEntity();
        a.setId(UUID.randomUUID());
        a.setTenantId("default");
        a.setUserId(uid);
        a.setOrgId(oid);
        a.setRoleCode(roleCode);
        a.setPrimary(primary);
        a.setStatus(EnableStatus.ACTIVE.name());
        return a;
    }

    private SysOrgEntity buildOrg(UUID id, String code, String name) {
        SysOrgEntity o = new SysOrgEntity();
        o.setId(id);
        o.setOrgCode(code);
        o.setOrgName(name);
        o.setStatus(EnableStatus.ACTIVE.name());
        return o;
    }
}
