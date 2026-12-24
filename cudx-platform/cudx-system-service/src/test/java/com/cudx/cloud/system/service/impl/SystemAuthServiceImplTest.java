package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.enums.EnableStatus;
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
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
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
        ResponseStatusException blankEx = assertThrows(ResponseStatusException.class,
                () -> authService.login(" ", "123456"));
        assertEquals(HttpStatus.BAD_REQUEST, blankEx.getStatusCode());

        when(userMapper.selectOne(any())).thenReturn(null);
        ResponseStatusException notFoundEx = assertThrows(ResponseStatusException.class,
                () -> authService.login("unknown", "123456"));
        assertEquals(HttpStatus.UNAUTHORIZED, notFoundEx.getStatusCode());

        SysUserEntity disabledUser = buildUser("alice", "Pass@2026", EnableStatus.DISABLED.name());
        when(userMapper.selectOne(any())).thenReturn(disabledUser);
        ResponseStatusException disabledEx = assertThrows(ResponseStatusException.class,
                () -> authService.login("alice", "Pass@2026"));
        assertEquals(HttpStatus.FORBIDDEN, disabledEx.getStatusCode());

        SysUserEntity activeUser = buildUser("alice", "Pass@2026", EnableStatus.ACTIVE.name());
        when(userMapper.selectOne(any())).thenReturn(activeUser);
        ResponseStatusException wrongPwdEx = assertThrows(ResponseStatusException.class,
                () -> authService.login("alice", "WrongPass"));
        assertEquals(HttpStatus.UNAUTHORIZED, wrongPwdEx.getStatusCode());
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
        when(orgMapper.selectBatchIds(anyCollection())).thenReturn(List.of(rootOrg));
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

        ResponseStatusException forbidden = assertThrows(ResponseStatusException.class,
                () -> authService.loadUserAuthByUserIdAndOrg(user.getId(), unownedOrg, true));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());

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

        ResponseStatusException shortEx = assertThrows(ResponseStatusException.class,
                () -> authService.changePassword(user.getId().toString(), "OldPass@1", "123"));
        assertEquals(HttpStatus.BAD_REQUEST, shortEx.getStatusCode());

        when(userMapper.selectById(user.getId())).thenReturn(user);
        ResponseStatusException wrongOldEx = assertThrows(ResponseStatusException.class,
                () -> authService.changePassword(user.getId().toString(), "WrongOld", "NewPass@2"));
        assertEquals(HttpStatus.BAD_REQUEST, wrongOldEx.getStatusCode());

        authService.changePassword(user.getId().toString(), "OldPass@1", "NewPass@2");
        verify(userMapper).update(any());
    }

    @Test
    @DisplayName("生产环境禁止内置演示账号（dev/guest）登录与认证加载")
    void prodEnvironment_rejectsDemoAccounts() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        authService.setEnvironment(prodEnv);

        ResponseStatusException devEx = assertThrows(ResponseStatusException.class,
                () -> authService.login("dev", "dev123"));
        assertEquals(HttpStatus.FORBIDDEN, devEx.getStatusCode());

        ResponseStatusException guestEx = assertThrows(ResponseStatusException.class,
                () -> authService.loadUserAuthByUsername("guest"));
        assertEquals(HttpStatus.FORBIDDEN, guestEx.getStatusCode());
    }

    @Test
    @DisplayName("生产环境禁止仍使用默认演示密码 admin123 的管理员登录")
    void prodEnvironment_rejectsDefaultDemoPasswordOnAdmin() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        authService.setEnvironment(prodEnv);

        SysUserEntity weakAdmin = buildUser("admin", "admin123", EnableStatus.ACTIVE.name());
        when(userMapper.selectOne(any())).thenReturn(weakAdmin);

        ResponseStatusException loginEx = assertThrows(ResponseStatusException.class,
                () -> authService.login("admin", "admin123"));
        assertEquals(HttpStatus.FORBIDDEN, loginEx.getStatusCode());

        ResponseStatusException loadEx = assertThrows(ResponseStatusException.class,
                () -> authService.loadUserAuthByUsername("admin"));
        assertEquals(HttpStatus.FORBIDDEN, loadEx.getStatusCode());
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
}
