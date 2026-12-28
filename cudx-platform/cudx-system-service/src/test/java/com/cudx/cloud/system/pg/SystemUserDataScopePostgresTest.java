package com.cudx.cloud.system.pg;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.system.dto.UserPageQuery;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysRoleOrgScopeEntity;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.entity.SysRoleSkillGrantEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.mapper.SysRoleSkillGrantMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import com.cudx.cloud.system.service.RolePermissionCacheService;
import com.cudx.cloud.system.service.SystemAuthService;
import com.cudx.cloud.system.service.SystemMenuService;
import com.cudx.cloud.system.service.SystemRoleService;
import com.cudx.cloud.system.service.SystemUserService;
import com.cudx.cloud.system.service.UserNameCacheService;
import com.cudx.cloud.system.service.impl.SystemAuthServiceImpl;
import com.cudx.cloud.system.service.impl.SystemOrgServiceImpl;
import com.cudx.cloud.system.service.impl.SystemRoleServiceImpl;
import com.cudx.cloud.system.service.impl.SystemUserServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;

/**
 * {@link SystemUserServiceImpl} 与真实 PostgreSQL 持久层协作集成测试：
 * <ol>
 *   <li>验证跨组织任职清空与更新后独立回读数据库的真实状态，确认范围外任职 ID、角色与组织完整保留；</li>
 *   <li>验证用户分页查询在真实 SQL 下按单条可见任职同时筛选组织与角色，避免跨任职求交集导致角色侧信道泄漏。</li>
 * </ol>
 */
@ExtendWith(SystemPostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = SystemPgTestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "cudx.mybatis.p6spy.enabled=false",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false",
                "spring.main.banner-mode=off"
        }
)
class SystemUserDataScopePostgresTest {

    private static final String EXTERNAL_URL_PROP = "cudx.pg.test.url";
    private static final String EXTERNAL_USER_PROP = "cudx.pg.test.username";
    private static final String EXTERNAL_PASS_PROP = "cudx.pg.test.password";
    private static final String TEST_TENANT = "tc_sys_dp_it";

    private static volatile PostgreSQLContainer postgresContainer;
    private static volatile Boolean dockerAvailableCache;

    @Autowired
    private SysUserMapper userMapper;
    @Autowired
    private SysUserAssignmentMapper userAssignmentMapper;
    @Autowired
    private SysOrgMapper orgMapper;
    @Autowired
    private SysRoleMapper roleMapper;
    @Autowired
    private SysRoleOrgScopeMapper roleOrgScopeMapper;
    @Autowired
    private SysRolePermissionMapper rolePermissionMapper;
    @Autowired
    private SysRoleSkillGrantMapper roleSkillGrantMapper;

    private SystemUserServiceImpl userService;
    private SystemRoleServiceImpl realRoleService;
    private SystemAuthServiceImpl authService;
    private SystemOrgServiceImpl orgService;
    private UUID orgA;
    private UUID orgB;
    private UUID operatorId;

    static boolean isDatabaseAvailable() {
        if (hasExternalDatabase()) {
            return true;
        }
        return isDockerAvailable();
    }

    private static boolean isDockerAvailable() {
        if (dockerAvailableCache != null) {
            return dockerAvailableCache;
        }
        synchronized (SystemUserDataScopePostgresTest.class) {
            if (dockerAvailableCache == null) {
                try {
                    dockerAvailableCache = DockerClientFactory.instance().isDockerAvailable();
                } catch (Exception ex) {
                    dockerAvailableCache = false;
                }
            }
            return dockerAvailableCache;
        }
    }

    private static boolean hasExternalDatabase() {
        String url = System.getProperty(EXTERNAL_URL_PROP);
        return url != null && !url.isBlank();
    }

    private static PostgreSQLContainer getOrStartContainer() {
        if (postgresContainer == null) {
            synchronized (SystemUserDataScopePostgresTest.class) {
                if (postgresContainer == null) {
                    DockerImageName image = DockerImageName.parse("pgvector/pgvector:pg18")
                            .asCompatibleSubstituteFor("postgres");
                    PostgreSQLContainer container = new PostgreSQLContainer(image)
                            .withDatabaseName("cudx_test")
                            .withUsername("cudx_test")
                            .withPassword("cudx_test");
                    container.start();
                    postgresContainer = container;
                }
            }
        }
        return postgresContainer;
    }

    @DynamicPropertySource
    static void registerDataSourceProperties(DynamicPropertyRegistry registry) {
        String url = hasExternalDatabase()
                ? System.getProperty(EXTERNAL_URL_PROP).trim()
                : getOrStartContainer().getJdbcUrl();
        String username = hasExternalDatabase()
                ? System.getProperty(EXTERNAL_USER_PROP, "postgres")
                : getOrStartContainer().getUsername();
        String password = hasExternalDatabase()
                ? System.getProperty(EXTERNAL_PASS_PROP, "postgres")
                : getOrStartContainer().getPassword();
        ensureSystemTablesInitialized(url, username, password);

        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    private static void ensureSystemTablesInitialized(String url, String username, String password) {
        String ddl = """
                CREATE SCHEMA IF NOT EXISTS system_admin;

                CREATE TABLE IF NOT EXISTS system_admin.sys_org (
                    id          UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_code    VARCHAR(64)  NOT NULL,
                    org_name    VARCHAR(128) NOT NULL,
                    parent_id   UUID,
                    parent_ids  VARCHAR(1024) NOT NULL DEFAULT '',
                    leader_id   UUID,
                    phone       VARCHAR(32)  NOT NULL DEFAULT '',
                    email       VARCHAR(128) NOT NULL DEFAULT '',
                    sort_order  INT          NOT NULL DEFAULT 0,
                    status      VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
                    remark      VARCHAR(256) NOT NULL DEFAULT '',
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS system_admin.sys_user (
                    id                 UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id          VARCHAR(64)  NOT NULL DEFAULT 'default',
                    username           VARCHAR(64)  NOT NULL,
                    password_hash      VARCHAR(255) NOT NULL,
                    nickname           VARCHAR(64)  NOT NULL,
                    email              VARCHAR(128) NOT NULL DEFAULT '',
                    status             VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
                    last_active_org_id UUID,
                    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS system_admin.sys_role (
                    id          UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
                    role_code   VARCHAR(64)  NOT NULL,
                    role_name   VARCHAR(64)  NOT NULL,
                    description VARCHAR(256) NOT NULL DEFAULT '',
                    is_admin    BOOLEAN      NOT NULL DEFAULT FALSE,
                    data_scope  VARCHAR(32)  NOT NULL DEFAULT 'SELF',
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS system_admin.sys_role_org_scope (
                    id         UUID        PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id  VARCHAR(64) NOT NULL DEFAULT 'default',
                    role_code  VARCHAR(64) NOT NULL,
                    org_id     UUID        NOT NULL,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS system_admin.sys_role_permission (
                    id         UUID        PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id  VARCHAR(64) NOT NULL DEFAULT 'default',
                    role_code  VARCHAR(64) NOT NULL,
                    perm_code  VARCHAR(128) NOT NULL,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                );

                CREATE TABLE IF NOT EXISTS system_admin.sys_role_skill_grant (
                    id         UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id  VARCHAR(64)  NOT NULL DEFAULT 'default',
                    role_code  VARCHAR(64)  NOT NULL,
                    skill_name VARCHAR(128) NOT NULL,
                    created_by VARCHAR(64)  NOT NULL DEFAULT 'system',
                    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    UNIQUE (tenant_id, role_code, skill_name)
                );

                CREATE TABLE IF NOT EXISTS system_admin.sys_user_assignment (
                    id             UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id      VARCHAR(64)  NOT NULL DEFAULT 'default',
                    user_id        UUID         NOT NULL,
                    org_id         UUID         NOT NULL,
                    role_code      VARCHAR(64)  NOT NULL,
                    position_title VARCHAR(64)  NOT NULL DEFAULT '',
                    is_primary     BOOLEAN      NOT NULL DEFAULT FALSE,
                    status         VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
                    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to initialize system_admin tables for integration test", ex);
        }
    }

    @BeforeEach
    void setUp() {
        UserContextHolder.clear();
        cleanTenantData();

        UserNameCacheService nameCache = Mockito.mock(UserNameCacheService.class);
        SystemRoleService roleService = Mockito.mock(SystemRoleService.class);
        lenient().when(roleService.normalizeRoleCode(anyString()))
                .thenAnswer(inv -> ((String) inv.getArgument(0)).trim().toUpperCase(Locale.ROOT));

        orgService = new SystemOrgServiceImpl(
                orgMapper, nameCache, roleOrgScopeMapper, userAssignmentMapper);
        userService = new SystemUserServiceImpl(
                userMapper, userAssignmentMapper, orgMapper, roleMapper, nameCache, roleService, orgService);
        userService.setRoleOrgScopeMapper(roleOrgScopeMapper);

        RolePermissionCacheService permCache = Mockito.mock(RolePermissionCacheService.class);
        lenient().when(permCache.getPermissionsForRoles(anyString(), Mockito.anyList())).thenReturn(List.of("menu:chat"));
        realRoleService = new SystemRoleServiceImpl(
                roleMapper, userAssignmentMapper, rolePermissionMapper,
                roleSkillGrantMapper, roleOrgScopeMapper, orgMapper, permCache);
        realRoleService.setOrgService(orgService);

        SystemMenuService menuService = Mockito.mock(SystemMenuService.class);
        lenient().when(menuService.resolveAuthorizedMenuTree(Mockito.anyList(), Mockito.anyBoolean()))
                .thenReturn(List.of());
        authService = new SystemAuthServiceImpl(
                userMapper, userAssignmentMapper, orgMapper, roleMapper, roleOrgScopeMapper,
                realRoleService, menuService, orgService,
                "test-jwt-secret-key-for-data-scope-integration-2026", 3600L);

        orgA = insertOrg("ORG_A", "研发部A");
        orgB = insertOrg("ORG_B", "审计部B");
        operatorId = UuidV7Util.nextId();

        insertRole("USER", "普通成员", DataScopeType.SELF, false);
        insertRole("EDITOR", "编辑员", DataScopeType.ORG, false);
        insertRole("AUDITOR", "审核员", DataScopeType.ORG, false);
        insertRole("REVIEWER", "复核员", DataScopeType.ORG, false);
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        cleanTenantData();
    }

    @Test
    @DisplayName("真实DB验证：清空跨组织员工的可管理任职后，组织A任职已删除、组织B原任职ID/角色/组织完整保留且响应不带出B")
    void clearManageableAssignments_persistsDeletionOfAAndPreservesOriginalBRecordInDb() {
        UUID empId = insertUser("emp_dual_clear", "跨部门员工甲");
        SysUserAssignmentEntity assignA = insertAssignment(empId, orgA, "USER", true);
        SysUserAssignmentEntity assignB = insertAssignment(empId, orgB, "AUDITOR", false);
        setOrgManagerContext(orgA);

        List<SystemUserService.UserAssignmentItem> response = userService.updateUserAssignments(empId, List.of());

        assertTrue(response.isEmpty(), "清空组织 A 任职后服务响应不得带出范围外的组织 B 任职");

        // 使用无过滤的真实数据库查询独立回读该员工的全部任职记录
        List<SysUserAssignmentEntity> persisted = queryAllAssignmentsInDb(empId);
        assertEquals(1, persisted.size(), "数据库中应仅保留范围外组织 B 的 1 条任职记录");
        assertFalse(persisted.stream().anyMatch(a -> assignA.getId().equals(a.getId())), "组织 A 的原任职必须已被删除");

        SysUserAssignmentEntity remainingB = persisted.getFirst();
        assertEquals(assignB.getId(), remainingB.getId(), "组织 B 的原任职主键 ID 必须保持不变");
        assertEquals(orgB, remainingB.getOrgId(), "组织 B 的归属组织必须保持不变");
        assertEquals("AUDITOR", remainingB.getRoleCode(), "组织 B 的原角色编码必须保持不变");
    }

    @Test
    @DisplayName("真实DB验证：更新跨组织员工在组织A的角色后，A的新角色已落库、B的原任职完整保留且响应只包含A")
    void updateManageableAssignments_updatesOrgAAndPreservesOriginalBRecordInDb() {
        UUID empId = insertUser("emp_dual_update", "跨部门员工乙");
        insertAssignment(empId, orgA, "USER", true);
        SysUserAssignmentEntity assignB = insertAssignment(empId, orgB, "AUDITOR", false);
        setOrgManagerContext(orgA);

        List<SystemUserService.UserAssignmentItem> response = userService.updateUserAssignments(
                empId,
                List.of(new SystemUserService.UserAssignmentCommand(orgA, "EDITOR", "高级编辑", true))
        );

        assertEquals(1, response.size(), "响应只能包含操作者可管理的组织 A 任职");
        assertEquals(orgA, response.getFirst().orgId());
        assertEquals("EDITOR", response.getFirst().roleCode());
        assertFalse(response.stream().anyMatch(a -> orgB.equals(a.orgId())));

        // 独立回读数据库中的全部任职，验证 A 新角色已写入且 B 原记录完全未受影响
        List<SysUserAssignmentEntity> persisted = queryAllAssignmentsInDb(empId);
        assertEquals(2, persisted.size(), "数据库中应同时存在组织 A 的新任职与组织 B 的原任职");

        SysUserAssignmentEntity persistedA = persisted.stream()
                .filter(a -> orgA.equals(a.getOrgId()))
                .findFirst()
                .orElseThrow();
        assertEquals("EDITOR", persistedA.getRoleCode(), "组织 A 的新角色必须已保存到数据库");
        assertEquals("高级编辑", persistedA.getPositionTitle());

        SysUserAssignmentEntity persistedB = persisted.stream()
                .filter(a -> orgB.equals(a.getOrgId()))
                .findFirst()
                .orElseThrow();
        assertEquals(assignB.getId(), persistedB.getId(), "组织 B 的原任职主键 ID 必须保持不变");
        assertEquals("AUDITOR", persistedB.getRoleCode(), "组织 B 的原角色必须保持不变");
    }

    @Test
    @DisplayName("真实DB验证：用户分页按单条可见任职同时筛选组织与角色，隔离跨组织角色侧信道且总数准确")
    void pageUsers_filtersBySingleVisibleAssignmentInRealPostgres() {
        // 员工甲：在 A 任 USER，在 B 任 AUDITOR；员工乙：在 A 任 AUDITOR
        UUID empJiaId = insertUser("emp_jia", "员工甲");
        SysUserAssignmentEntity jiaInA = insertAssignment(empJiaId, orgA, "USER", true);
        SysUserAssignmentEntity jiaInB = insertAssignment(empJiaId, orgB, "AUDITOR", false);

        UUID empYiId = insertUser("emp_yi", "员工乙");
        insertAssignment(empYiId, orgA, "AUDITOR", true);

        // 场景 1 & 2：操作者仅可见组织 A，按 AUDITOR 筛选 -> 排除员工甲，仅返回员工乙且 total=1
        setOrgManagerContext(orgA);
        UserPageQuery auditorQuery = new UserPageQuery();
        auditorQuery.setRoleCode("AUDITOR");
        auditorQuery.setPageNum(1);
        auditorQuery.setPageSize(10);

        PageResult<SystemUserService.UserItem> result1 = userService.pageUsers(auditorQuery);
        assertEquals(1L, result1.total(), "员工甲仅在不可见组织 B 任 AUDITOR，不得计入 total");
        assertEquals(List.of(empYiId), result1.records().stream().map(SystemUserService.UserItem::id).toList());
        assertEquals(1, result1.records().getFirst().assignments().size());
        assertEquals(orgA, result1.records().getFirst().assignments().getFirst().orgId());
        assertEquals("AUDITOR", result1.records().getFirst().assignments().getFirst().roleCode());

        // 场景 3：仅修改员工甲在 B 的任职（A 的数据不变），重复原查询，返回用户 ID 集合与 total 均不变化
        jiaInB.setRoleCode("REVIEWER");
        jiaInB.setUpdatedAt(OffsetDateTime.now());
        userAssignmentMapper.updateById(jiaInB);

        PageResult<SystemUserService.UserItem> resultAfterBChange = userService.pageUsers(auditorQuery);
        assertEquals(1L, resultAfterBChange.total());
        assertEquals(List.of(empYiId), resultAfterBChange.records().stream().map(SystemUserService.UserItem::id).toList());

        UserPageQuery reviewerQuery = new UserPageQuery();
        reviewerQuery.setRoleCode("REVIEWER");
        reviewerQuery.setPageNum(1);
        reviewerQuery.setPageSize(10);
        PageResult<SystemUserService.UserItem> reviewerResult = userService.pageUsers(reviewerQuery);
        assertEquals(0L, reviewerResult.total(), "不可见组织 B 的角色变更不得被操作者通过角色筛选探测到");
        assertTrue(reviewerResult.records().isEmpty());

        // 场景 4：同一人跨组织任职，同时指定组织 A 与角色 REVIEWER（两条件仅在不同任职上分别满足）-> 必须排除员工甲
        setAllOrgAdminContext();
        UserPageQuery orgAndRoleQuery = new UserPageQuery();
        orgAndRoleQuery.setOrgId(orgA);
        orgAndRoleQuery.setRoleCode("REVIEWER");
        orgAndRoleQuery.setPageNum(1);
        orgAndRoleQuery.setPageSize(10);

        PageResult<SystemUserService.UserItem> crossComboResult = userService.pageUsers(orgAndRoleQuery);
        assertEquals(0L, crossComboResult.total(), "组织与角色必须由同一条任职满足，不同任职分别满足时必须排除");
        assertTrue(crossComboResult.records().isEmpty());

        // 对照：同时指定组织 B 与角色 REVIEWER（由员工甲在 B 的同一条任职满足）-> 返回员工甲
        orgAndRoleQuery.setOrgId(orgB);
        PageResult<SystemUserService.UserItem> sameAssignmentResult = userService.pageUsers(orgAndRoleQuery);
        assertEquals(1L, sameAssignmentResult.total());
        assertEquals(List.of(empJiaId), sameAssignmentResult.records().stream().map(SystemUserService.UserItem::id).toList());
        assertTrue(sameAssignmentResult.records().getFirst().assignments().stream()
                .anyMatch(a -> orgB.equals(a.orgId()) && "REVIEWER".equals(a.roleCode())));
        assertEquals(jiaInA.getOrgId(), orgA);
    }

    @Test
    @DisplayName("真实DB验证：SELF 用户角色筛选与返回明细严格遵守同一激活组织边界")
    void pageUsers_selfUserRoleFilterAlignsWithActiveOrgAssignmentVisibility() {
        UUID selfUserId = insertUser("emp_self_dual", "跨组织本人");
        insertAssignment(selfUserId, orgA, "USER", true);
        insertAssignment(selfUserId, orgB, "AUDITOR", false);
        // 干扰用户：在 A、B 均任 AUDITOR，验证 SELF 绝不越权返回他人
        UUID otherUserId = insertUser("emp_other_auditor", "其他审核员");
        insertAssignment(otherUserId, orgA, "AUDITOR", true);
        insertAssignment(otherUserId, orgB, "AUDITOR", false);

        UserPageQuery auditorQuery = new UserPageQuery();
        auditorQuery.setRoleCode("AUDITOR");
        auditorQuery.setPageNum(1);
        auditorQuery.setPageSize(10);

        // 1. 激活组织 A：本人在 A 仅任 USER，按 AUDITOR 筛选应返回空且 total=0
        setSelfUserContext(selfUserId, orgA, "ORG_A");
        PageResult<SystemUserService.UserItem> activeAResult = userService.pageUsers(auditorQuery);
        assertEquals(0L, activeAResult.total(), "激活组织 A 时，仅组织 B 具备的角色不得匹配本人");
        assertTrue(activeAResult.records().isEmpty());

        // 对照：激活组织 A 按 USER 筛选应返回本人且明细仅含组织 A 任职
        UserPageQuery userRoleQuery = new UserPageQuery();
        userRoleQuery.setRoleCode("USER");
        userRoleQuery.setPageNum(1);
        userRoleQuery.setPageSize(10);
        PageResult<SystemUserService.UserItem> activeAUserRole = userService.pageUsers(userRoleQuery);
        assertEquals(1L, activeAUserRole.total());
        assertEquals(List.of(selfUserId), activeAUserRole.records().stream().map(SystemUserService.UserItem::id).toList());
        assertEquals(1, activeAUserRole.records().getFirst().assignments().size());
        assertEquals(orgA, activeAUserRole.records().getFirst().assignments().getFirst().orgId());
        assertEquals(List.of("USER"), activeAUserRole.records().getFirst().roleCodes());

        // 2. 切换至组织 B：本人在 B 任 AUDITOR，相同查询应仅返回本人且 total=1，明细仅含组织 B 的 AUDITOR
        setSelfUserContext(selfUserId, orgB, "ORG_B");
        PageResult<SystemUserService.UserItem> activeBResult = userService.pageUsers(auditorQuery);
        assertEquals(1L, activeBResult.total(), "切换至组织 B 后，按 AUDITOR 查询应仅返回本人");
        assertEquals(List.of(selfUserId), activeBResult.records().stream().map(SystemUserService.UserItem::id).toList());
        assertEquals(1, activeBResult.records().getFirst().assignments().size());
        assertEquals(orgB, activeBResult.records().getFirst().assignments().getFirst().orgId());
        assertEquals(List.of("AUDITOR"), activeBResult.records().getFirst().roleCodes());

        // 3. 激活组织缺失：按角色筛选应返回空且 total=0
        setSelfUserContext(selfUserId, null, null);
        PageResult<SystemUserService.UserItem> noActiveOrgResult = userService.pageUsers(auditorQuery);
        assertEquals(0L, noActiveOrgResult.total());
        assertTrue(noActiveOrgResult.records().isEmpty());
    }

    @Test
    @DisplayName("真实DB验证：角色范围非法输入与受限管理员越权修改均拒绝，原角色范围与自定义组织关联完整保留")
    void roleDataScope_invalidInputAndRestrictedEscalationPreserveDbState() {
        setAllOrgAdminContext();
        SystemRoleService.RoleItem created = realRoleService.createRole(
                new SystemRoleService.CreateRoleCommand("CUSTOM_SHARED", "共享自定义角色", "", "CUSTOM", List.of(orgA)));
        assertEquals(DataScopeType.CUSTOM.name(), created.dataScope());
        assertEquals(List.of(orgA), created.customOrgIds());

        // 为组织 A 与组织 B 各分配一名持有人，使其成为跨组织共享角色
        UUID holderA = insertUser("holder_a", "持有人A");
        UUID holderB = insertUser("holder_b", "持有人B");
        insertAssignment(holderA, orgA, "CUSTOM_SHARED", true);
        insertAssignment(holderB, orgB, "CUSTOM_SHARED", true);

        List<SysRoleOrgScopeEntity> beforeScopes = queryRoleOrgScopesInDb("CUSTOM_SHARED");
        assertEquals(1, beforeScopes.size());
        UUID originalScopeRowId = beforeScopes.getFirst().getId();

        // 1. 管理员提交 null/空白/未知 dataScope -> 400 且原 CUSTOM 与组织关联行保持不变
        for (String invalid : new String[]{null, "", "   ", "BOGUS"}) {
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> realRoleService.updateRoleDataScope("CUSTOM_SHARED", invalid, List.of()));
            assertEquals(400, ex.getCode());
            assertEquals(SystemErrorCode.ROLE_DATA_SCOPE_INVALID.messageCode(), ex.getMessageCode());
        }
        SysRoleEntity afterInvalidRole = roleMapper.selectOne(new LambdaQueryWrapper<SysRoleEntity>()
                .eq(SysRoleEntity::getTenantId, TEST_TENANT)
                .eq(SysRoleEntity::getRoleCode, "CUSTOM_SHARED"));
        assertEquals(DataScopeType.CUSTOM.name(), afterInvalidRole.getDataScope());
        List<SysRoleOrgScopeEntity> afterInvalidScopes = queryRoleOrgScopesInDb("CUSTOM_SHARED");
        assertEquals(1, afterInvalidScopes.size());
        assertEquals(originalScopeRowId, afterInvalidScopes.getFirst().getId());
        assertEquals(orgA, afterInvalidScopes.getFirst().getOrgId());

        // 2. 仅管理组织 A 的受限管理员尝试修改共享角色或超界 CUSTOM({orgA, orgB}) -> 403 且 DB 保持原值
        setOrgManagerContext(orgA);
        BusinessException sharedEx = assertThrows(BusinessException.class,
                () -> realRoleService.updateRoleDataScope("CUSTOM_SHARED", "SELF", List.of()));
        assertEquals(403, sharedEx.getCode());
        assertEquals(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN.messageCode(), sharedEx.getMessageCode());

        BusinessException partialEx = assertThrows(BusinessException.class,
                () -> realRoleService.updateRoleDataScope("CUSTOM_SHARED", "CUSTOM", List.of(orgA, orgB)));
        assertEquals(403, partialEx.getCode());
        assertEquals(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN.messageCode(), partialEx.getMessageCode());

        List<SysRoleOrgScopeEntity> afterDeniedScopes = queryRoleOrgScopesInDb("CUSTOM_SHARED");
        assertEquals(1, afterDeniedScopes.size());
        assertEquals(originalScopeRowId, afterDeniedScopes.getFirst().getId());

        // 3. 合法管理员显式提交 " self " -> 成功切换为 SELF 并清空原自定义组织关联
        setAllOrgAdminContext();
        SystemRoleService.RoleItem switched = realRoleService.updateRoleDataScope("CUSTOM_SHARED", " self ", List.of());
        assertEquals(DataScopeType.SELF.name(), switched.dataScope());
        assertTrue(switched.customOrgIds().isEmpty());
        assertTrue(queryRoleOrgScopesInDb("CUSTOM_SHARED").isEmpty());
    }

    @Test
    @DisplayName("真实DB端到端验证：从角色配置聚合到消费端，纯 CUSTOM 全停用保留空自定义边界（允许本人记录访问、拒绝组织管理）")
    void customEmptyScope_aggregationToConsumersPreservesSelfAccessAndDeniesOrgManagement() {
        UUID orgDisabled = insertOrgWithStatus("ORG_DISABLED", "停用部门", EnableStatus.DISABLED);
        UUID orgEnabledC = insertOrgWithStatus("ORG_C", "启用部门C", EnableStatus.ACTIVE);

        // 角色 1：纯 CUSTOM，仅绑定已停用组织
        insertRole("CUSTOM_EMPTY", "全停用自定义角色", DataScopeType.CUSTOM, false);
        insertRoleOrgScope("CUSTOM_EMPTY", orgDisabled);

        // 角色 2：纯 CUSTOM，绑定 1 个停用组织 + 1 个启用组织 C
        insertRole("CUSTOM_PARTIAL", "部分启用自定义角色", DataScopeType.CUSTOM, false);
        insertRoleOrgScope("CUSTOM_PARTIAL", orgDisabled);
        insertRoleOrgScope("CUSTOM_PARTIAL", orgEnabledC);

        // 角色 3：有效 ORG 角色；角色 4：原生 SELF 角色
        insertRole("PURE_ORG", "本组织角色", DataScopeType.ORG, false);
        insertRole("PURE_SELF", "原生本人角色", DataScopeType.SELF, false);

        // 场景 A：纯 CUSTOM 自定义组织全部停用
        UUID userA = insertUser("u_custom_empty", "空自定义用户");
        insertAssignment(userA, orgA, "CUSTOM_EMPTY", true);
        SystemAuthService.UserAuthDetails authA = authService.loadUserAuthByUserIdAndOrg(userA, orgA, false);
        assertEquals(DataScopeType.CUSTOM.name(), authA.dataScope(), "纯 CUSTOM 全停用应保留 CUSTOM 而非降级为 SELF");
        assertTrue(authA.allowedOrgIds().isEmpty());

        UserContext ctxA = toUserContext(authA, TEST_TENANT);
        assertTrue(ctxA.allowedOrgUuids().isEmpty(), "上下文传递不得将空 CUSTOM 集合重解释为当前激活组织");
        UserContextHolder.set(ctxA);
        // 列表可见性（DataScopeHelper 走本人过滤分支）
        LambdaQueryWrapper<SysUserAssignmentEntity> listWrapperA = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(listWrapperA, ctxA, SysUserAssignmentEntity::getOrgId, SysUserAssignmentEntity::getRoleCode);
        assertTrue(listWrapperA.getSqlSegment().contains("IS NULL"), "空 CUSTOM 列表过滤应允许本人激活组织与空组织记录");
        // 单条记录访问：本人激活组织 & 本人空组织允许，他人或其他组织拒绝
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(ctxA, orgA, userA.toString()));
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(ctxA, null, userA.toString()));
        assertThrows(BusinessException.class, () -> DataScopeValidator.assertCanAccess(ctxA, orgA, "other-user"));
        assertThrows(BusinessException.class, () -> DataScopeValidator.assertCanAccess(ctxA, orgB, userA.toString()));
        // 组织管理：空 CUSTOM 集合必须拒绝管理当前激活组织
        BusinessException manageDeniedA = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertManageableOrg(orgA));
        assertEquals(403, manageDeniedA.getCode());

        // 场景 B：纯 CUSTOM 部分启用（orgDisabled 停用 + orgEnabledC 启用）
        UUID userB = insertUser("u_custom_partial", "部分自定义用户");
        insertAssignment(userB, orgA, "CUSTOM_PARTIAL", true);
        SystemAuthService.UserAuthDetails authB = authService.loadUserAuthByUserIdAndOrg(userB, orgA, false);
        assertEquals(DataScopeType.CUSTOM.name(), authB.dataScope());
        assertEquals(List.of(orgEnabledC), authB.allowedOrgIds());
        UserContext ctxB = toUserContext(authB, TEST_TENANT);
        UserContextHolder.set(ctxB);
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(ctxB, orgEnabledC, "other-user"));
        assertDoesNotThrow(() -> DataScopeValidator.assertManageableOrg(orgEnabledC));
        assertThrows(BusinessException.class, () -> DataScopeValidator.assertManageableOrg(orgDisabled));
        assertThrows(BusinessException.class, () -> DataScopeValidator.assertManageableOrg(orgA));

        // 场景 C：全停用 CUSTOM 叠加有效 ORG 角色 -> 合并进 orgA，允许访问及管理 orgA
        UUID userC = insertUser("u_custom_plus_org", "叠加ORG用户");
        insertAssignment(userC, orgA, "CUSTOM_EMPTY", true);
        insertAssignment(userC, orgA, "PURE_ORG", false);
        SystemAuthService.UserAuthDetails authC = authService.loadUserAuthByUserIdAndOrg(userC, orgA, false);
        assertEquals(List.of(orgA), authC.allowedOrgIds());
        UserContext ctxC = toUserContext(authC, TEST_TENANT);
        UserContextHolder.set(ctxC);
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(ctxC, orgA, "other-user"));
        assertDoesNotThrow(() -> DataScopeValidator.assertManageableOrg(orgA));
        assertThrows(BusinessException.class, () -> DataScopeValidator.assertManageableOrg(orgB));

        // 场景 D：原生 SELF 角色 -> 返回 SELF，允许本人记录访问与当前激活组织，拒绝其他组织
        UUID userD = insertUser("u_pure_self", "原生本人用户");
        insertAssignment(userD, orgA, "PURE_SELF", true);
        SystemAuthService.UserAuthDetails authD = authService.loadUserAuthByUserIdAndOrg(userD, orgA, false);
        assertEquals(DataScopeType.SELF.name(), authD.dataScope());
        assertTrue(authD.allowedOrgIds().isEmpty());
        UserContext ctxD = toUserContext(authD, TEST_TENANT);
        UserContextHolder.set(ctxD);
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(ctxD, orgA, userD.toString()));
        assertThrows(BusinessException.class, () -> DataScopeValidator.assertCanAccess(ctxD, orgA, "other-user"));
        assertDoesNotThrow(() -> DataScopeValidator.assertManageableOrg(orgA));
        assertThrows(BusinessException.class, () -> DataScopeValidator.assertManageableOrg(orgB));
    }

    private UserContext toUserContext(SystemAuthService.UserAuthDetails details, String tenantId) {
        return new UserContext(
                details.id().toString(),
                details.username(),
                tenantId,
                Set.copyOf(details.roles()),
                Set.copyOf(details.permissions()),
                details.isAdmin(),
                details.activeOrgId() != null ? details.activeOrgId().toString() : null,
                details.activeOrgCode(),
                DataScopeType.fromString(details.dataScope()),
                details.allowedOrgIds().stream().map(UUID::toString).collect(java.util.stream.Collectors.toSet())
        );
    }

    private List<SysRoleOrgScopeEntity> queryRoleOrgScopesInDb(String roleCode) {
        return roleOrgScopeMapper.selectList(
                new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                        .eq(SysRoleOrgScopeEntity::getTenantId, TEST_TENANT)
                        .eq(SysRoleOrgScopeEntity::getRoleCode, roleCode)
        );
    }

    private UUID insertOrgWithStatus(String code, String name, EnableStatus status) {
        OffsetDateTime now = OffsetDateTime.now();
        SysOrgEntity org = new SysOrgEntity();
        org.setId(UuidV7Util.nextId());
        org.setTenantId(TEST_TENANT);
        org.setOrgCode(code);
        org.setOrgName(name);
        org.setParentIds("");
        org.setPhone("");
        org.setEmail("");
        org.setSortOrder(0);
        org.setStatus(status.name());
        org.setRemark("");
        org.setCreatedAt(now);
        org.setUpdatedAt(now);
        orgMapper.insert(org);
        return org.getId();
    }

    private void insertRoleOrgScope(String roleCode, UUID orgId) {
        SysRoleOrgScopeEntity sc = new SysRoleOrgScopeEntity();
        sc.setId(UuidV7Util.nextId());
        sc.setTenantId(TEST_TENANT);
        sc.setRoleCode(roleCode);
        sc.setOrgId(orgId);
        sc.setCreatedAt(OffsetDateTime.now());
        roleOrgScopeMapper.insert(sc);
    }

    private void setSelfUserContext(UUID selfUserId, UUID activeOrgId, String activeOrgCode) {
        UserContextHolder.set(new UserContext(
                selfUserId.toString(), "emp_self_dual", TEST_TENANT,
                Set.of("USER"), Set.of("menu:system:users"), false,
                activeOrgId != null ? activeOrgId.toString() : null,
                activeOrgCode,
                DataScopeType.SELF,
                activeOrgId != null ? Set.of(activeOrgId.toString()) : Set.of()
        ));
    }

    private void setOrgManagerContext(UUID managedOrgId) {
        UserContextHolder.set(new UserContext(
                operatorId.toString(), "mgr_a", TEST_TENANT,
                Set.of("ORG_MGR"), Set.of("menu:system:users", "sys:user:edit"), false,
                managedOrgId.toString(), "ORG_A", DataScopeType.ORG, Set.of(managedOrgId.toString())
        ));
    }

    private void setAllOrgAdminContext() {
        UserContextHolder.set(new UserContext(
                operatorId.toString(), "tenant_admin", TEST_TENANT,
                Set.of("ADMIN"), Set.of("menu:system:users", "sys:user:edit"), true,
                orgA.toString(), "ORG_A", DataScopeType.ALL, Set.of(orgA.toString(), orgB.toString())
        ));
    }

    private List<SysUserAssignmentEntity> queryAllAssignmentsInDb(UUID userId) {
        return userAssignmentMapper.selectList(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, TEST_TENANT)
                        .eq(SysUserAssignmentEntity::getUserId, userId)
        );
    }

    private UUID insertOrg(String code, String name) {
        OffsetDateTime now = OffsetDateTime.now();
        SysOrgEntity org = new SysOrgEntity();
        org.setId(UuidV7Util.nextId());
        org.setTenantId(TEST_TENANT);
        org.setOrgCode(code);
        org.setOrgName(name);
        org.setParentIds("");
        org.setPhone("");
        org.setEmail("");
        org.setSortOrder(0);
        org.setStatus(EnableStatus.ACTIVE.name());
        org.setRemark("");
        org.setCreatedAt(now);
        org.setUpdatedAt(now);
        orgMapper.insert(org);
        return org.getId();
    }

    private void insertRole(String code, String name, DataScopeType scope, boolean admin) {
        OffsetDateTime now = OffsetDateTime.now();
        SysRoleEntity role = new SysRoleEntity();
        role.setId(UuidV7Util.nextId());
        role.setTenantId(TEST_TENANT);
        role.setRoleCode(code);
        role.setRoleName(name);
        role.setDescription("");
        role.setAdmin(admin);
        role.setDataScope(scope.name());
        role.setCreatedAt(now);
        role.setUpdatedAt(now);
        roleMapper.insert(role);
    }

    private UUID insertUser(String username, String nickname) {
        OffsetDateTime now = OffsetDateTime.now();
        SysUserEntity user = new SysUserEntity();
        user.setId(UuidV7Util.nextId());
        user.setTenantId(TEST_TENANT);
        user.setUsername(username);
        user.setPasswordHash("{noop}test");
        user.setNickname(nickname);
        user.setEmail("");
        user.setStatus(EnableStatus.ACTIVE.name());
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        userMapper.insert(user);
        return user.getId();
    }

    private SysUserAssignmentEntity insertAssignment(UUID userId, UUID orgId, String roleCode, boolean primary) {
        OffsetDateTime now = OffsetDateTime.now();
        SysUserAssignmentEntity assign = new SysUserAssignmentEntity();
        assign.setId(UuidV7Util.nextId());
        assign.setTenantId(TEST_TENANT);
        assign.setUserId(userId);
        assign.setOrgId(orgId);
        assign.setRoleCode(roleCode);
        assign.setPositionTitle("");
        assign.setPrimary(primary);
        assign.setStatus(EnableStatus.ACTIVE.name());
        assign.setCreatedAt(now);
        assign.setUpdatedAt(now);
        userAssignmentMapper.insert(assign);
        return assign;
    }

    private void cleanTenantData() {
        userAssignmentMapper.delete(new LambdaQueryWrapper<SysUserAssignmentEntity>()
                .eq(SysUserAssignmentEntity::getTenantId, TEST_TENANT));
        roleOrgScopeMapper.delete(new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                .eq(SysRoleOrgScopeEntity::getTenantId, TEST_TENANT));
        rolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermissionEntity>()
                .eq(SysRolePermissionEntity::getTenantId, TEST_TENANT));
        roleSkillGrantMapper.delete(new LambdaQueryWrapper<SysRoleSkillGrantEntity>()
                .eq(SysRoleSkillGrantEntity::getTenantId, TEST_TENANT));
        userMapper.delete(new LambdaQueryWrapper<SysUserEntity>()
                .eq(SysUserEntity::getTenantId, TEST_TENANT));
        roleMapper.delete(new LambdaQueryWrapper<SysRoleEntity>()
                .eq(SysRoleEntity::getTenantId, TEST_TENANT));
        orgMapper.delete(new LambdaQueryWrapper<SysOrgEntity>()
                .eq(SysOrgEntity::getTenantId, TEST_TENANT));
    }
}
