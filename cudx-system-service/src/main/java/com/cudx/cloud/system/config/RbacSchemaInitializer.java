package com.cudx.cloud.system.config;

import com.cudx.cloud.system.security.PasswordHashUtil;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * 启动时自动确保 {@code system_admin} Schema 与完整 RBAC 表结构存在，
 * 并初始化默认角色、菜单树（含目录/菜单/按钮权限）与初始演示账号（兼容已有数据库无缝升级）。
 */
@Component
public class RbacSchemaInitializer {

    private static final Logger log = LoggerFactory.getLogger(RbacSchemaInitializer.class);
    private static final String DEFAULT_TENANT = "default";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 构造方法，注入 JDBC 模板。
     *
     * @param jdbcTemplate Spring JDBC 操作模板
     */
    public RbacSchemaInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 应用启动后执行表结构幂等建表、兼容字段升级、外键清理及初始种子数据写入。
     */
    @PostConstruct
    public void init() {
        jdbcTemplate.execute("CREATE SCHEMA IF NOT EXISTS system_admin");

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS system_admin.sys_user (
                    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
                    tenant_id     VARCHAR(64)  NOT NULL DEFAULT 'default',
                    username      VARCHAR(64)  NOT NULL UNIQUE,
                    password_hash VARCHAR(256) NOT NULL,
                    nickname      VARCHAR(128) NOT NULL,
                    email         VARCHAR(128) NOT NULL DEFAULT '',
                    status        VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
                    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                )
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS system_admin.sys_role (
                    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
                    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
                    role_code   VARCHAR(64)  NOT NULL UNIQUE,
                    role_name   VARCHAR(128) NOT NULL,
                    description TEXT         NOT NULL DEFAULT '',
                    is_admin    BOOLEAN      NOT NULL DEFAULT FALSE,
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                )
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS system_admin.sys_permission (
                    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
                    perm_code   VARCHAR(128) NOT NULL UNIQUE,
                    perm_name   VARCHAR(128) NOT NULL,
                    perm_type   VARCHAR(32)  NOT NULL DEFAULT 'MENU',
                    parent_code VARCHAR(128) NOT NULL DEFAULT '',
                    route_path  VARCHAR(128) NOT NULL DEFAULT '',
                    component   VARCHAR(128) NOT NULL DEFAULT '',
                    icon        VARCHAR(64)  NOT NULL DEFAULT '',
                    visible     BOOLEAN      NOT NULL DEFAULT TRUE,
                    status      VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
                    sort_order  INT          NOT NULL DEFAULT 0,
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                )
                """);

        // 兼容已有数据库平滑升级：补齐动态菜单路由所需字段
        jdbcTemplate.execute("ALTER TABLE system_admin.sys_permission ADD COLUMN IF NOT EXISTS route_path VARCHAR(128) NOT NULL DEFAULT ''");
        jdbcTemplate.execute("ALTER TABLE system_admin.sys_permission ADD COLUMN IF NOT EXISTS component  VARCHAR(128) NOT NULL DEFAULT ''");
        jdbcTemplate.execute("ALTER TABLE system_admin.sys_permission ADD COLUMN IF NOT EXISTS icon       VARCHAR(64)  NOT NULL DEFAULT ''");
        jdbcTemplate.execute("ALTER TABLE system_admin.sys_permission ADD COLUMN IF NOT EXISTS visible    BOOLEAN      NOT NULL DEFAULT TRUE");
        jdbcTemplate.execute("ALTER TABLE system_admin.sys_permission ADD COLUMN IF NOT EXISTS status     VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE'");

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS system_admin.sys_user_role (
                    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
                    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
                    user_id     UUID         NOT NULL,
                    role_code   VARCHAR(64)  NOT NULL,
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    UNIQUE (tenant_id, user_id, role_code)
                )
                """);
        jdbcTemplate.execute("""
                CREATE INDEX IF NOT EXISTS idx_sys_user_role_user
                    ON system_admin.sys_user_role(tenant_id, user_id)
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS system_admin.sys_role_permission (
                    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
                    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
                    role_code   VARCHAR(64)  NOT NULL,
                    perm_code   VARCHAR(128) NOT NULL,
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    UNIQUE (tenant_id, role_code, perm_code)
                )
                """);
        jdbcTemplate.execute("""
                CREATE INDEX IF NOT EXISTS idx_sys_role_perm_role
                    ON system_admin.sys_role_permission(tenant_id, role_code)
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS system_admin.sys_role_skill_grant (
                    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
                    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
                    role_code   VARCHAR(64)  NOT NULL,
                    skill_name  VARCHAR(128) NOT NULL,
                    granted_by  VARCHAR(64)  NOT NULL DEFAULT 'system',
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    UNIQUE (tenant_id, role_code, skill_name)
                )
                """);
        jdbcTemplate.execute("""
                CREATE INDEX IF NOT EXISTS idx_sys_role_skill_grant_role
                    ON system_admin.sys_role_skill_grant(tenant_id, role_code)
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS system_admin.sys_org (
                    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
                    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_code    VARCHAR(64)  NOT NULL UNIQUE,
                    org_name    VARCHAR(128) NOT NULL,
                    parent_id   UUID,
                    parent_ids  TEXT         NOT NULL DEFAULT '',
                    leader_id   UUID,
                    phone       VARCHAR(32)  NOT NULL DEFAULT '',
                    email       VARCHAR(128) NOT NULL DEFAULT '',
                    sort_order  INT          NOT NULL DEFAULT 0,
                    status      VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
                    remark      TEXT         NOT NULL DEFAULT '',
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                )
                """);
        jdbcTemplate.execute("ALTER TABLE system_admin.sys_org ADD COLUMN IF NOT EXISTS leader_id UUID");
        jdbcTemplate.execute("""
                CREATE INDEX IF NOT EXISTS idx_sys_org_parent
                    ON system_admin.sys_org(tenant_id, parent_id)
                """);
        jdbcTemplate.execute("""
                CREATE INDEX IF NOT EXISTS idx_sys_org_sort
                    ON system_admin.sys_org(tenant_id, sort_order)
                """);
        jdbcTemplate.execute("""
                CREATE INDEX IF NOT EXISTS idx_sys_org_leader
                    ON system_admin.sys_org(tenant_id, leader_id)
                """);

        // 自动清理历史版本遗留的物理外键约束（关联完整性统一由应用层事务保障）
        jdbcTemplate.execute("""
                DO $$
                DECLARE r RECORD;
                BEGIN
                    FOR r IN
                        SELECT conname, conrelid::regclass AS tbl
                        FROM pg_constraint
                        WHERE contype = 'f'
                          AND connamespace = 'system_admin'::regnamespace
                    LOOP
                        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT IF EXISTS %I', r.tbl, r.conname);
                    END LOOP;
                END $$;
                """);

        seedPermissions();
        seedRolesAndPermissions();
        seedUsers();
        seedOrgs();
    }

    /**
     * 初始化系统内置的目录、动态路由菜单与按钮权限种子数据。
     */
    private void seedPermissions() {
        // {permCode, permName, permType, parentCode, routePath, component, icon, sortOrder}
        List<Object[]> perms = List.of(
                new Object[]{"menu:chat", "对话工作台", "MENU", "", "/chat", "ChatView", "ChatDotRound", 10},
                new Object[]{"menu:knowledge", "知识库管理", "MENU", "", "/kb", "KbView", "Collection", 20},
                new Object[]{"kb:create", "新建知识库", "BUTTON", "menu:knowledge", "", "", "", 21},
                new Object[]{"kb:manage", "知识库文档维护", "BUTTON", "menu:knowledge", "", "", "", 22},
                new Object[]{"kb:delete", "删除知识库", "BUTTON", "menu:knowledge", "", "", "", 23},

                new Object[]{"menu:skills", "技能中心", "MENU", "", "/skills", "SkillsView", "MagicStick", 30},
                new Object[]{"sys:skill:grant", "角色技能赋权", "BUTTON", "menu:skills", "", "", "", 31},

                new Object[]{"menu:models", "模型管理", "MENU", "", "/models", "ModelsView", "Cpu", 40},
                new Object[]{"model:manage", "模型供应商配置", "BUTTON", "menu:models", "", "", "", 41},

                new Object[]{"menu:system", "系统管理", "DIR", "", "/system", "Layout", "Setting", 50},

                new Object[]{"menu:system:users", "用户管理", "MENU", "menu:system", "/system/users", "SystemUsersView", "User", 51},
                new Object[]{"sys:user:create", "新增用户", "BUTTON", "menu:system:users", "", "", "", 511},
                new Object[]{"sys:user:edit", "编辑用户", "BUTTON", "menu:system:users", "", "", "", 512},
                new Object[]{"sys:user:delete", "删除用户", "BUTTON", "menu:system:users", "", "", "", 513},
                new Object[]{"sys:user:manage", "用户维护操作", "BUTTON", "menu:system:users", "", "", "", 514},

                new Object[]{"menu:system:roles", "角色授权", "MENU", "menu:system", "/system/roles", "SystemRolesView", "Key", 52},
                new Object[]{"sys:role:create", "新增角色", "BUTTON", "menu:system:roles", "", "", "", 521},
                new Object[]{"sys:role:edit", "编辑角色授权", "BUTTON", "menu:system:roles", "", "", "", 522},
                new Object[]{"sys:role:delete", "删除角色", "BUTTON", "menu:system:roles", "", "", "", 523},
                new Object[]{"sys:role:manage", "角色权限操作", "BUTTON", "menu:system:roles", "", "", "", 524},

                new Object[]{"menu:system:menus", "菜单管理", "MENU", "menu:system", "/system/menus", "SystemMenusView", "Menu", 53},
                new Object[]{"sys:menu:create", "新增菜单", "BUTTON", "menu:system:menus", "", "", "", 531},
                new Object[]{"sys:menu:edit", "编辑菜单", "BUTTON", "menu:system:menus", "", "", "", 532},
                new Object[]{"sys:menu:delete", "删除菜单", "BUTTON", "menu:system:menus", "", "", "", 533},
                new Object[]{"sys:menu:manage", "菜单维护操作", "BUTTON", "menu:system:menus", "", "", "", 534},

                new Object[]{"menu:system:orgs", "组织机构", "MENU", "menu:system", "/system/orgs", "SystemOrgsView", "OfficeBuilding", 54},
                new Object[]{"sys:org:create", "新增机构", "BUTTON", "menu:system:orgs", "", "", "", 541},
                new Object[]{"sys:org:edit", "编辑机构", "BUTTON", "menu:system:orgs", "", "", "", 542},
                new Object[]{"sys:org:delete", "删除机构", "BUTTON", "menu:system:orgs", "", "", "", 543},

                new Object[]{"menu:audit", "审计中心", "DIR", "", "/audit", "", "DocumentChecked", 60},
                new Object[]{"menu:audit:overview", "审计概览", "MENU", "menu:audit", "/audit/overview", "AuditOverviewView", "DataAnalysis", 61},
                new Object[]{"audit:integrity:verify", "防篡改校验", "BUTTON", "menu:audit:overview", "", "", "", 611},
                new Object[]{"audit:alert:handle", "处置告警", "BUTTON", "menu:audit:overview", "", "", "", 612},
                new Object[]{"audit:archive:run", "执行冷热归档", "BUTTON", "menu:audit:overview", "", "", "", 613},

                new Object[]{"menu:audit:data-changes", "数据变更日志", "MENU", "menu:audit", "/audit/data-changes", "AuditDataChangesView", "Tickets", 62},
                new Object[]{"menu:audit:agent-traces", "Agent 审计轨迹", "MENU", "menu:audit", "/audit/agent-traces", "AuditAgentTracesView", "Aim", 63},
                new Object[]{"audit:export", "合规导出", "BUTTON", "menu:audit:data-changes", "", "", "", 621}
        );

        for (Object[] p : perms) {
            jdbcTemplate.update("""
                    INSERT INTO system_admin.sys_permission
                        (id, perm_code, perm_name, perm_type, parent_code, route_path, component, icon, visible, status, sort_order)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE, 'ACTIVE', ?)
                    ON CONFLICT (perm_code) DO UPDATE SET
                        perm_type  = CASE WHEN system_admin.sys_permission.perm_code = 'menu:system' THEN 'DIR' ELSE system_admin.sys_permission.perm_type END,
                        route_path = CASE WHEN system_admin.sys_permission.route_path = '' THEN EXCLUDED.route_path ELSE system_admin.sys_permission.route_path END,
                        component  = CASE WHEN system_admin.sys_permission.component  = '' THEN EXCLUDED.component  ELSE system_admin.sys_permission.component  END,
                        icon       = CASE WHEN system_admin.sys_permission.icon       = '' THEN EXCLUDED.icon       ELSE system_admin.sys_permission.icon       END
                    """, UUID.randomUUID(), p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7]);
        }

        // 清理旧的权限字典独立菜单（已由更完整的菜单管理替代）
        jdbcTemplate.update("DELETE FROM system_admin.sys_permission WHERE perm_code = 'menu:system:permissions'");
    }

    /**
     * 初始化内置角色（ADMIN/DEVELOPER/GUEST）及其默认权限绑定关系。
     */
    private void seedRolesAndPermissions() {
        List<String> allAdminPerms = List.of(
                "menu:chat", "menu:knowledge", "kb:create", "kb:manage", "kb:delete",
                "menu:skills", "sys:skill:grant",
                "menu:models", "model:manage",
                "menu:system",
                "menu:system:users", "sys:user:create", "sys:user:edit", "sys:user:delete", "sys:user:manage",
                "menu:system:roles", "sys:role:create", "sys:role:edit", "sys:role:delete", "sys:role:manage",
                "menu:system:menus", "sys:menu:create", "sys:menu:edit", "sys:menu:delete", "sys:menu:manage",
                "menu:system:orgs", "sys:org:create", "sys:org:edit", "sys:org:delete",
                "menu:audit",
                "menu:audit:overview", "audit:integrity:verify", "audit:alert:handle", "audit:archive:run",
                "menu:audit:data-changes", "menu:audit:agent-traces", "audit:export"
        );

        Integer roleCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM system_admin.sys_role WHERE tenant_id = ?",
                Integer.class, DEFAULT_TENANT
        );
        if (roleCount != null && roleCount > 0) {
            // 兼容已有库升级：确保内置 ADMIN 拥有全部菜单与按钮权限
            bindRolePermissions("ADMIN", allAdminPerms);
            return;
        }

        insertRole("ADMIN", "系统管理员", "拥有系统全量菜单、用户角色、菜单管理及技能赋权权限", true);
        insertRole("DEVELOPER", "研发工程师", "可使用对话工作台、知识库及管理员已赋权的技能", false);
        insertRole("GUEST", "普通用户", "受限访客角色，仅可访问对话工作台与已赋权技能", false);

        List<String> devPerms = List.of("menu:chat", "menu:knowledge", "kb:create", "kb:manage", "menu:skills");
        List<String> guestPerms = List.of("menu:chat", "menu:skills");

        bindRolePermissions("ADMIN", allAdminPerms);
        bindRolePermissions("DEVELOPER", devPerms);
        bindRolePermissions("GUEST", guestPerms);
        log.info("Initialized default RBAC roles, menu tree and button permissions in system_admin schema");
    }

    /**
     * 组织机构种子数据载体。
     *
     * @param id        机构主键 ID
     * @param orgCode   机构编码
     * @param orgName   机构名称
     * @param parentId  直接上级机构 ID
     * @param parentIds 祖先路径（逗号分隔）
     * @param leaderId  负责人用户 ID
     * @param phone     联系电话
     * @param email     联系邮箱
     * @param sortOrder 排序号
     * @param remark    备注说明
     */
    private record SeedOrg(
            UUID id,
            String orgCode,
            String orgName,
            UUID parentId,
            String parentIds,
            UUID leaderId,
            String phone,
            String email,
            int sortOrder,
            String remark
    ) {}

    /**
     * 演示用户种子数据载体。
     *
     * @param username    登录用户名
     * @param rawPassword 初始明文密码
     * @param nickname    用户昵称
     * @param email       电子邮箱
     * @param roleCode    初始绑定角色编码
     */
    private record SeedUser(
            String username,
            String rawPassword,
            String nickname,
            String email,
            String roleCode
    ) {}

    /**
     * 初始化默认演示用户账号及其角色绑定（仅在用户表为空时执行）。
     */
    private void seedUsers() {
        Integer userCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM system_admin.sys_user WHERE tenant_id = ?",
                Integer.class, DEFAULT_TENANT
        );
        if (userCount != null && userCount > 0) {
            return;
        }
        insertUserWithRole(new SeedUser("admin", "admin123", "系统管理员", "admin@cudx.local", "ADMIN"));
        insertUserWithRole(new SeedUser("dev", "dev123", "研发工程师", "dev@cudx.local", "DEVELOPER"));
        insertUserWithRole(new SeedUser("guest", "guest123", "普通访客", "guest@cudx.local", "GUEST"));
        log.info("Initialized default RBAC users (admin/admin123, dev/dev123, guest/guest123) in system_admin.sys_user");
    }

    /**
     * 初始化默认组织机构树种子数据（仅在机构表为空时执行）。
     */
    private void seedOrgs() {
        Integer orgCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM system_admin.sys_org WHERE tenant_id = ?",
                Integer.class, DEFAULT_TENANT
        );
        if (orgCount != null && orgCount > 0) {
            return;
        }
        UUID adminUserId = findUserIdByUsername("admin");
        UUID devUserId = findUserIdByUsername("dev");

        UUID rootId = UUID.randomUUID();
        UUID rdId = UUID.randomUUID();
        UUID aiTeamId = UUID.randomUUID();
        UUID opsId = UUID.randomUUID();

        insertOrg(new SeedOrg(rootId, "CUDX_HQ", "CUDX 智能科技总部", null, "", adminUserId, "010-88880000", "hq@cudx.local", 1, "集团总部根节点"));
        insertOrg(new SeedOrg(rdId, "CUDX_RD", "研发中心", rootId, rootId.toString(), devUserId, "010-88880001", "rd@cudx.local", 10, "核心技术与平台研发"));
        insertOrg(new SeedOrg(aiTeamId, "CUDX_RD_AI", "AI 智能体研发部", rdId, rootId + "," + rdId, devUserId, "010-88880011", "ai@cudx.local", 11, "负责 Agent 与 RAG 引擎研发"));
        insertOrg(new SeedOrg(opsId, "CUDX_OPS", "运营管理中心", rootId, rootId.toString(), adminUserId, "010-88880002", "ops@cudx.local", 20, "平台运营与客户支持"));
        log.info("Initialized default organization tree in system_admin.sys_org");
    }

    /**
     * 按用户名查询默认租户下的用户 ID。
     *
     * @param username 登录用户名
     * @return 匹配到的用户 ID，不存在时返回 {@code null}
     */
    private UUID findUserIdByUsername(String username) {
        List<UUID> ids = jdbcTemplate.queryForList(
                "SELECT id FROM system_admin.sys_user WHERE tenant_id = ? AND username = ? LIMIT 1",
                UUID.class, DEFAULT_TENANT, username
        );
        return ids.isEmpty() ? null : ids.get(0);
    }

    /**
     * 幂等插入单条组织机构种子记录。
     *
     * @param org 组织机构种子数据
     */
    private void insertOrg(SeedOrg org) {
        jdbcTemplate.update("""
                INSERT INTO system_admin.sys_org
                    (id, tenant_id, org_code, org_name, parent_id, parent_ids, leader_id, phone, email, sort_order, status, remark)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)
                ON CONFLICT (org_code) DO NOTHING
                """, org.id(), DEFAULT_TENANT, org.orgCode(), org.orgName(), org.parentId(), org.parentIds(),
                org.leaderId(), org.phone(), org.email(), org.sortOrder(), org.remark());
    }

    /**
     * 幂等插入单条系统角色种子记录。
     *
     * @param roleCode    角色编码
     * @param roleName    角色名称
     * @param description 角色描述
     * @param isAdmin     是否为管理员角色
     */
    private void insertRole(String roleCode, String roleName, String description, boolean isAdmin) {
        jdbcTemplate.update("""
                INSERT INTO system_admin.sys_role (id, tenant_id, role_code, role_name, description, is_admin)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (role_code) DO NOTHING
                """, UUID.randomUUID(), DEFAULT_TENANT, roleCode, roleName, description, isAdmin);
    }

    /**
     * 批量幂等绑定角色与权限编码的关联关系。
     *
     * @param roleCode  角色编码
     * @param permCodes 权限编码列表
     */
    private void bindRolePermissions(String roleCode, List<String> permCodes) {
        for (String perm : permCodes) {
            jdbcTemplate.update("""
                    INSERT INTO system_admin.sys_role_permission (id, tenant_id, role_code, perm_code)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING
                    """, UUID.randomUUID(), DEFAULT_TENANT, roleCode, perm);
        }
    }

    /**
     * 幂等插入单个演示用户并绑定其初始角色。
     *
     * @param user 用户种子数据
     */
    private void insertUserWithRole(SeedUser user) {
        UUID userId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO system_admin.sys_user (id, tenant_id, username, password_hash, nickname, email, status)
                VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE')
                ON CONFLICT (username) DO NOTHING
                """, userId, DEFAULT_TENANT, user.username(), PasswordHashUtil.hash(user.rawPassword()), user.nickname(), user.email());
        jdbcTemplate.update("""
                INSERT INTO system_admin.sys_user_role (id, tenant_id, user_id, role_code)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (tenant_id, user_id, role_code) DO NOTHING
                """, UUID.randomUUID(), DEFAULT_TENANT, userId, user.roleCode());
    }
}
