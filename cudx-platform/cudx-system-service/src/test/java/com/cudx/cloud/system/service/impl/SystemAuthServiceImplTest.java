package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.security.AuthScopeSnapshot;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.JwtTokenUtil;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysRoleOrgScopeEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import com.cudx.cloud.system.security.PasswordHashUtil;
import com.cudx.cloud.system.service.AuthScopeCacheService;
import com.cudx.cloud.system.service.SystemAuthService;
import com.cudx.cloud.system.service.SystemMenuService;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemRoleService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.system.enums.SystemErrorCode;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SystemAuthServiceImpl} 登录认证、多组织切换越权拦截、数据范围计算与密码修改单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SystemAuthServiceImplTest {

    private static final String JWT_SECRET = "cudx-unit-test-jwt-secret-key-2026";

    @Mock
    private SysUserMapper userMapper;
    @Mock
    private SysUserAssignmentMapper userAssignmentMapper;
    @Mock
    private SysOrgMapper orgMapper;
    @Mock
    private SysRoleMapper roleMapper;
    @Mock
    private SysRoleOrgScopeMapper roleOrgScopeMapper;
    @Mock
    private SystemRoleService roleService;
    @Mock
    private SystemMenuService menuService;
    @Mock
    private SystemOrgService orgService;

    private SystemAuthServiceImpl authService;

    @BeforeAll
    static void initMybatisMeta() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, SysUserEntity.class);
    }

    @BeforeEach
    void setUp() {
        authService = new SystemAuthServiceImpl(
                userMapper, userAssignmentMapper, orgMapper, roleMapper, roleOrgScopeMapper,
                roleService, menuService, orgService, JWT_SECRET, 3600L
        );
    }

    @Test
    @DisplayName("登录时校验空参数、不存在用户、禁用账号与错误密码")
    void login_validatesCredentialsAndAccountStatus() {
        BusinessException blankEx = assertThrows(BusinessException.class,
                () -> authService.login(" ", "123456"));
        assertEquals(400, blankEx.getHttpStatus());
        assertEquals(SystemErrorCode.AUTH_CREDENTIALS_REQUIRED.messageCode(), blankEx.getMessageCode());

        when(userMapper.selectOne(any())).thenReturn(null);
        BusinessException notFoundEx = assertThrows(BusinessException.class,
                () -> authService.login("unknown", "123456"));
        assertEquals(401, notFoundEx.getHttpStatus());

        SysUserEntity disabledUser = buildUser("alice", "Pass@2026", EnableStatus.DISABLED.name());
        when(userMapper.selectOne(any())).thenReturn(disabledUser);
        BusinessException disabledEx = assertThrows(BusinessException.class,
                () -> authService.login("alice", "Pass@2026"));
        assertEquals(403, disabledEx.getHttpStatus());

        SysUserEntity activeUser = buildUser("alice", "Pass@2026", EnableStatus.ACTIVE.name());
        when(userMapper.selectOne(any())).thenReturn(activeUser);
        BusinessException wrongPwdEx = assertThrows(BusinessException.class,
                () -> authService.login("alice", "WrongPass"));
        assertEquals(401, wrongPwdEx.getHttpStatus());
    }

    @Test
    @DisplayName("登录成功时签发有效 JWT 并合并多角色 ORG_AND_CHILD 与 CUSTOM 数据权限范围")
    void login_issuesJwtAndMergesRoleDataScopes() {
        SysUserEntity user = buildUser("manager", "Pass@2026", EnableStatus.ACTIVE.name());
        UUID orgRoot = UUID.randomUUID();
        UUID orgChild = UUID.randomUUID();
        UUID orgCustom = UUID.randomUUID();

        SysUserAssignmentEntity a1 = buildAssignment(user.getId(), orgRoot, "DEPT_LEAD", true);
        SysUserAssignmentEntity a2 = buildAssignment(user.getId(), orgRoot, "CROSS_AUDITOR", false);
        SysOrgEntity rootOrg = buildOrg(orgRoot, "DEPT_A", "研发中心");

        SysRoleEntity leadRole = new SysRoleEntity();
        leadRole.setRoleCode("DEPT_LEAD");
        leadRole.setDataScope(DataScopeType.ORG_AND_CHILD.name());
        SysRoleEntity customRole = new SysRoleEntity();
        customRole.setRoleCode("CROSS_AUDITOR");
        customRole.setDataScope(DataScopeType.CUSTOM.name());

        SysRoleOrgScopeEntity customScope = new SysRoleOrgScopeEntity();
        customScope.setRoleCode("CROSS_AUDITOR");
        customScope.setOrgId(orgCustom);

        when(userMapper.selectOne(any())).thenReturn(user);
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(a1, a2));
        SysOrgEntity customOrg = buildOrg(orgCustom, "DEPT_CUSTOM", "审计协作部");
        when(orgMapper.selectBatchIds(anyCollection())).thenReturn(List.of(rootOrg, customOrg));
        when(roleService.resolveAllowedSkills(List.of("DEPT_LEAD", "CROSS_AUDITOR")))
                .thenReturn(new SystemRoleService.AllowedSkillsResult(
                        List.of("DEPT_LEAD", "CROSS_AUDITOR"), false, List.of("sql-helper")));
        when(roleService.resolvePermissionsForRoles(List.of("DEPT_LEAD", "CROSS_AUDITOR")))
                .thenReturn(List.of("sys:user:read"));
        when(menuService.resolveAuthorizedMenuTree(List.of("sys:user:read"), false)).thenReturn(List.of());
        when(roleMapper.selectList(any())).thenReturn(List.of(leadRole, customRole));
        when(orgService.resolveOrgSubtreeIds("default", orgRoot)).thenReturn(List.of(orgRoot, orgChild));
        when(roleOrgScopeMapper.selectList(any())).thenReturn(List.of(customScope));

        SystemAuthService.LoginResult result = authService.login("manager", "Pass@2026");

        assertEquals(DataScopeType.ORG_AND_CHILD.name(), result.user().dataScope());
        assertEquals(List.of(orgRoot, orgChild, orgCustom), result.user().allowedOrgIds());

        Optional<JwtTokenUtil.JwtClaims> parsed = JwtTokenUtil.parseAndVerify(result.accessToken(), JWT_SECRET);
        assertTrue(parsed.isPresent());
        assertEquals(user.getId().toString(), parsed.get().userId());
        assertEquals("manager", parsed.get().username());
    }

    @Test
    @DisplayName("CUSTOM 角色勾选的组织全部停用或为空时，应保留 CUSTOM 空集合（不升格为本组织，也不降级为 SELF 放行组织管理）")
    void login_customScopeWithNoActiveOrgPreservesEmptyCustomScope() {
        SysUserEntity user = buildUser("auditor", "Pass@2026", EnableStatus.ACTIVE.name());
        UUID activeOrgId = UUID.randomUUID();
        UUID disabledCustomOrgId = UUID.randomUUID();

        SysUserAssignmentEntity assignment = buildAssignment(user.getId(), activeOrgId, "CUSTOM_ONLY", true);
        SysOrgEntity activeOrg = buildOrg(activeOrgId, "DEPT_A", "研发部");
        SysOrgEntity disabledCustomOrg = buildOrg(disabledCustomOrgId, "DEPT_OLD", "已撤销部门");
        disabledCustomOrg.setStatus(EnableStatus.DISABLED.name());

        SysRoleEntity customRole = new SysRoleEntity();
        customRole.setRoleCode("CUSTOM_ONLY");
        customRole.setDataScope(DataScopeType.CUSTOM.name());

        SysRoleOrgScopeEntity scopeRow = new SysRoleOrgScopeEntity();
        scopeRow.setRoleCode("CUSTOM_ONLY");
        scopeRow.setOrgId(disabledCustomOrgId);

        when(userMapper.selectOne(any())).thenReturn(user);
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(assignment));
        when(orgMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(activeOrg))
                .thenReturn(List.of(disabledCustomOrg));
        when(roleService.resolveAllowedSkills(List.of("CUSTOM_ONLY")))
                .thenReturn(new SystemRoleService.AllowedSkillsResult(List.of("CUSTOM_ONLY"), false, List.of()));
        when(roleService.resolvePermissionsForRoles(List.of("CUSTOM_ONLY"))).thenReturn(List.of());
        when(menuService.resolveAuthorizedMenuTree(List.of(), false)).thenReturn(List.of());
        when(roleMapper.selectList(any())).thenReturn(List.of(customRole));
        when(roleOrgScopeMapper.selectList(any())).thenReturn(List.of(scopeRow));

        SystemAuthService.LoginResult result = authService.login("auditor", "Pass@2026");

        assertEquals(DataScopeType.CUSTOM.name(), result.user().dataScope());
        assertTrue(result.user().allowedOrgIds().isEmpty());
    }

    @Test
    @DisplayName("严格切换组织（strict=true）时禁止切换至未任职组织，合法切换时持久化 lastActiveOrgId")
    void loadUserAuthByUserIdAndOrg_enforcesStrictOrgSwitch() {
        SysUserEntity user = buildUser("bob", "Pass@2026", EnableStatus.ACTIVE.name());
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UUID unownedOrg = UUID.randomUUID();
        user.setLastActiveOrgId(orgA);

        SysUserAssignmentEntity a1 = buildAssignment(user.getId(), orgA, "USER", true);
        SysUserAssignmentEntity a2 = buildAssignment(user.getId(), orgB, "APPROVER", false);

        when(userMapper.selectById(user.getId())).thenReturn(user);
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(a1, a2));
        when(orgMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(buildOrg(orgA, "ORG_A", "组织A"), buildOrg(orgB, "ORG_B", "组织B")));

        BusinessException forbidden = assertThrows(BusinessException.class,
                () -> authService.loadUserAuthByUserIdAndOrg(user.getId(), unownedOrg, true));
        assertEquals(403, forbidden.getHttpStatus());

        when(roleService.resolveAllowedSkills(List.of("APPROVER")))
                .thenReturn(new SystemRoleService.AllowedSkillsResult(List.of("APPROVER"), false, List.of()));
        when(roleService.resolvePermissionsForRoles(List.of("APPROVER"))).thenReturn(List.of("wf:task:handle"));
        when(menuService.resolveAuthorizedMenuTree(List.of("wf:task:handle"), false)).thenReturn(List.of());
        when(roleMapper.selectList(any())).thenReturn(List.of());

        SystemAuthService.UserAuthDetails switched = authService.loadUserAuthByUserIdAndOrg(user.getId(), orgB, true);
        assertEquals(orgB, switched.activeOrgId());
        assertEquals("ORG_B", switched.activeOrgCode());
        assertEquals(orgB, user.getLastActiveOrgId());
        verify(userMapper).update(any());
    }

    @Test
    @DisplayName("修改密码时校验长度与原密码，通过后执行定向局部更新")
    void changePassword_validatesOldPasswordAndUpdatesHash() {
        SysUserEntity user = buildUser("alice", "OldPass@1", EnableStatus.ACTIVE.name());

        BusinessException shortEx = assertThrows(BusinessException.class,
                () -> authService.changePassword(user.getId().toString(), "OldPass@1", "123"));
        assertEquals(400, shortEx.getHttpStatus());

        when(userMapper.selectById(user.getId())).thenReturn(user);
        BusinessException wrongOldEx = assertThrows(BusinessException.class,
                () -> authService.changePassword(user.getId().toString(), "WrongOld", "NewPass@2"));
        assertEquals(400, wrongOldEx.getHttpStatus());

        authService.changePassword(user.getId().toString(), "OldPass@1", "NewPass@2");
        verify(userMapper).update(any());
    }

    @Test
    @DisplayName("生产环境禁止内置演示账号（dev/guest）登录与认证加载")
    void prodEnvironment_rejectsDemoAccounts() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        authService.setEnvironment(prodEnv);

        BusinessException devEx = assertThrows(BusinessException.class,
                () -> authService.login("dev", "dev123"));
        assertEquals(403, devEx.getHttpStatus());

        BusinessException guestEx = assertThrows(BusinessException.class,
                () -> authService.loadUserAuthByUsername("guest"));
        assertEquals(403, guestEx.getHttpStatus());
    }

    @Test
    @DisplayName("生产环境禁止仍使用默认演示密码 admin123 的管理员登录")
    void prodEnvironment_rejectsDefaultDemoPasswordOnAdmin() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        authService.setEnvironment(prodEnv);

        SysUserEntity weakAdmin = buildUser("admin", "admin123", EnableStatus.ACTIVE.name());
        when(userMapper.selectOne(any())).thenReturn(weakAdmin);

        BusinessException loginEx = assertThrows(BusinessException.class,
                () -> authService.login("admin", "admin123"));
        assertEquals(403, loginEx.getHttpStatus());

        BusinessException loadEx = assertThrows(BusinessException.class,
                () -> authService.loadUserAuthByUsername("admin"));
        assertEquals(403, loadEx.getHttpStatus());
    }

    @Test
    @DisplayName("动态权限快照实时解析：禁用账号或当前组织任职被撤除返回失效快照，正常用户返回最新范围并落盘缓存")
    void resolveAuthScopeSnapshot_handlesRevokedDisabledAndActiveUser() {
        AuthScopeCacheService cacheService = mock(AuthScopeCacheService.class);
        authService.setAuthScopeCacheService(cacheService);

        UUID orgId = UUID.randomUUID();
        SysUserEntity disabledUser = buildUser("locked", "Pass@2026", EnableStatus.DISABLED.name());
        when(cacheService.currentVersion("default", disabledUser.getId())).thenReturn("4:2");
        when(userMapper.selectById(disabledUser.getId())).thenReturn(disabledUser);

        AuthScopeSnapshot disabledSnap = authService.resolveAuthScopeSnapshot("default", disabledUser.getId(), orgId);
        assertFalse(disabledSnap.active());
        assertEquals("4:2", disabledSnap.version());
        verify(cacheService).cacheSnapshot("default", disabledUser.getId(), orgId, disabledSnap);

        // 账号启用但当前激活组织任职已被撤除 -> 返回 active=false 失效快照
        SysUserEntity activeUser = buildUser("bob", "Pass@2026", EnableStatus.ACTIVE.name());
        when(cacheService.currentVersion("default", activeUser.getId())).thenReturn("5:3");
        when(userMapper.selectById(activeUser.getId())).thenReturn(activeUser);
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of());

        AuthScopeSnapshot revokedOrgSnap = authService.resolveAuthScopeSnapshot("default", activeUser.getId(), orgId);
        assertFalse(revokedOrgSnap.active());
        assertEquals("5:3", revokedOrgSnap.version());

        // 有效任职 -> 返回最新权限与数据范围并写入快照缓存
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of(buildAssignment(activeUser.getId(), orgId, "STAFF", true)));
        when(orgMapper.selectBatchIds(anyCollection())).thenReturn(List.of(buildOrg(orgId, "FIN", "财务部")));
        when(roleService.resolveAllowedSkills(List.of("STAFF")))
                .thenReturn(new SystemRoleService.AllowedSkillsResult(List.of("STAFF"), false, List.of()));
        when(roleService.resolvePermissionsForRoles(List.of("STAFF"))).thenReturn(List.of("menu:chat"));
        when(menuService.resolveAuthorizedMenuTree(List.of("menu:chat"), false)).thenReturn(List.of());
        SysRoleEntity roleEntity = new SysRoleEntity();
        roleEntity.setRoleCode("STAFF");
        roleEntity.setDataScope(DataScopeType.ORG.name());
        when(roleMapper.selectList(any())).thenReturn(List.of(roleEntity));

        AuthScopeSnapshot validSnap = authService.resolveAuthScopeSnapshot("default", activeUser.getId(), orgId);
        assertTrue(validSnap.active());
        assertEquals(DataScopeType.ORG.name(), validSnap.dataScope());
        assertEquals(List.of(orgId.toString()), validSnap.allowedOrgIds());
        assertEquals(List.of("STAFF"), validSnap.roles());
        verify(cacheService).cacheSnapshot("default", activeUser.getId(), orgId, validSnap);
    }

    private SysUserEntity buildUser(String username, String rawPassword, String status) {
        SysUserEntity user = new SysUserEntity();
        user.setId(UUID.randomUUID());
        user.setTenantId("default");
        user.setUsername(username);
        user.setNickname(username);
        user.setPasswordHash(PasswordHashUtil.hash(rawPassword));
        user.setStatus(status);
        return user;
    }

    private SysUserAssignmentEntity buildAssignment(UUID userId, UUID orgId, String roleCode, boolean primary) {
        SysUserAssignmentEntity entity = new SysUserAssignmentEntity();
        entity.setId(UUID.randomUUID());
        entity.setTenantId("default");
        entity.setUserId(userId);
        entity.setOrgId(orgId);
        entity.setRoleCode(roleCode);
        entity.setPrimary(primary);
        entity.setStatus(EnableStatus.ACTIVE.name());
        return entity;
    }

    private SysOrgEntity buildOrg(UUID id, String code, String name) {
        SysOrgEntity org = new SysOrgEntity();
        org.setId(id);
        org.setTenantId("default");
        org.setOrgCode(code);
        org.setOrgName(name);
        org.setStatus(EnableStatus.ACTIVE.name());
        return org;
    }

    /** 续签不得从第二次查询拼接另一份租户身份。 */
    @Test
    void refreshUsesOneUserSnapshot() {
        var user = buildUser("alice", "sample", EnableStatus.ACTIVE.name());
        user.setTenantId("tenant-a");
        when(userMapper.selectById(user.getId())).thenReturn(user).thenReturn(null);
        when(userAssignmentMapper.selectList(any())).thenReturn(List.of());

        var result = authService.refreshSession(user.getId().toString());
        var claims = JwtTokenUtil.parseAndVerify(result.accessToken(), JWT_SECRET).orElseThrow();
        assertEquals("tenant-a", claims.tenantId());
        assertEquals(user.getId().toString(), claims.userId());
        verify(userMapper).selectById(user.getId());
    }

    /** 空身份和错误格式均按业务错误处理。 */
    @Test
    void profileRejectsMissingAndMalformedId() {
        assertEquals(SystemErrorCode.AUTH_NOT_LOGGED_IN.messageCode(),
                assertThrows(BusinessException.class, () -> authService.getUserProfile(" ")).getMessageCode());
        assertEquals(SystemErrorCode.AUTH_INVALID_USER_IDENTITY.messageCode(),
                assertThrows(BusinessException.class, () -> authService.getUserProfile("invalid")).getMessageCode());
    }

    /** 已删除及已停用用户不可重新签发会话。 */
    @Test
    void refreshRequiresActiveUser() {
        var user = buildUser("alice", "sample", EnableStatus.DISABLED.name());
        when(userMapper.selectById(user.getId())).thenReturn(null).thenReturn(user);
        var id = user.getId().toString();
        assertEquals(SystemErrorCode.AUTH_USER_NOT_FOUND_OR_DELETED.messageCode(),
                assertThrows(BusinessException.class, () -> authService.refreshSession(id)).getMessageCode());
        assertEquals(SystemErrorCode.AUTH_ACCOUNT_DISABLED.messageCode(),
                assertThrows(BusinessException.class, () -> authService.refreshSession(id)).getMessageCode());
    }
}
