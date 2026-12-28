package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysRoleOrgScopeEntity;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.entity.SysRoleSkillGrantEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.mapper.SysRoleSkillGrantMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.service.AuthScopeCacheService;
import com.cudx.cloud.system.service.RolePermissionCacheService;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemRoleService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 系统角色、功能权限授权、数据权限范围与 Agent 技能白名单服务实现。
 */
@Service
public class SystemRoleServiceImpl implements SystemRoleService {

    private static final String DEFAULT_TENANT = TenantConstants.DEFAULT_TENANT;
    private static final String DEFAULT_CHAT_MENU_CODE = "menu:chat";

    private final SysRoleMapper roleMapper;
    private final SysUserAssignmentMapper userAssignmentMapper;
    private final SysRolePermissionMapper rolePermissionMapper;
    private final SysRoleSkillGrantMapper roleSkillGrantMapper;
    private final SysRoleOrgScopeMapper roleOrgScopeMapper;
    private final SysOrgMapper orgMapper;
    private final RolePermissionCacheService rolePermissionCacheService;
    private AuthScopeCacheService authScopeCacheService;
    private SystemOrgService orgService;

    /**
     * 构造方法，注入角色、组织机构、角色授权关联访问组件与权限缓存服务。
     *
     * @param roleMapper                 角色数据访问接口
     * @param userAssignmentMapper       用户组织角色任职访问接口
     * @param rolePermissionMapper       角色权限关联访问接口
     * @param roleSkillGrantMapper       角色技能授权访问接口
     * @param roleOrgScopeMapper         角色自定义数据权限组织访问接口
     * @param orgMapper                  组织机构数据访问接口
     * @param rolePermissionCacheService 角色权限缓存服务
     */
    @Autowired
    public SystemRoleServiceImpl(
            SysRoleMapper roleMapper,
            SysUserAssignmentMapper userAssignmentMapper,
            SysRolePermissionMapper rolePermissionMapper,
            SysRoleSkillGrantMapper roleSkillGrantMapper,
            SysRoleOrgScopeMapper roleOrgScopeMapper,
            SysOrgMapper orgMapper,
            RolePermissionCacheService rolePermissionCacheService
    ) {
        this.roleMapper = roleMapper;
        this.userAssignmentMapper = userAssignmentMapper;
        this.rolePermissionMapper = rolePermissionMapper;
        this.roleSkillGrantMapper = roleSkillGrantMapper;
        this.roleOrgScopeMapper = roleOrgScopeMapper;
        this.orgMapper = orgMapper;
        this.rolePermissionCacheService = rolePermissionCacheService;
    }

    /**
     * 兼容构造方法（供既有单元测试调用）。
     */
    public SystemRoleServiceImpl(
            SysRoleMapper roleMapper,
            SysUserAssignmentMapper userAssignmentMapper,
            SysRolePermissionMapper rolePermissionMapper,
            SysRoleSkillGrantMapper roleSkillGrantMapper,
            SysRoleOrgScopeMapper roleOrgScopeMapper,
            RolePermissionCacheService rolePermissionCacheService
    ) {
        this(roleMapper, userAssignmentMapper, rolePermissionMapper,
                roleSkillGrantMapper, roleOrgScopeMapper, null, rolePermissionCacheService);
    }

    /**
     * 可选注入动态权限快照缓存服务，用于在角色数据权限/功能权限变更或删除后推进租户版本号。
     *
     * @param authScopeCacheService 动态权限快照缓存服务
     */
    @Autowired(required = false)
    public void setAuthScopeCacheService(AuthScopeCacheService authScopeCacheService) {
        this.authScopeCacheService = authScopeCacheService;
    }

    /**
     * 可选注入组织机构服务，用于在校验 {@code ORG_AND_CHILD} 角色配置上限时展开组织子树。
     *
     * @param orgService 组织机构服务
     */
    @Autowired(required = false)
    public void setOrgService(SystemOrgService orgService) {
        this.orgService = orgService;
    }

    /**
     * 查询默认租户下的所有角色及其已绑定的权限编码和技能白名单。
     *
     * @return 角色详情列表
     */
    @Override
    public List<RoleItem> listRoles() {
        String tenantId = resolveCurrentTenantId();
        List<SysRoleEntity> roleEntities = roleMapper.selectList(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, tenantId)
                        .orderByDesc(SysRoleEntity::getAdmin)
                        .orderByAsc(SysRoleEntity::getCreatedAt)
        );
        List<SysRolePermissionEntity> permEntities = rolePermissionMapper.selectList(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, tenantId)
                        .orderByAsc(SysRolePermissionEntity::getPermCode)
        );
        Map<String, List<String>> permMap = new HashMap<>();
        for (SysRolePermissionEntity rp : permEntities) {
            permMap.computeIfAbsent(rp.getRoleCode(), k -> new ArrayList<>()).add(rp.getPermCode());
        }

        List<SysRoleSkillGrantEntity> skillEntities = roleSkillGrantMapper.selectList(
                new LambdaQueryWrapper<SysRoleSkillGrantEntity>()
                        .eq(SysRoleSkillGrantEntity::getTenantId, tenantId)
                        .orderByAsc(SysRoleSkillGrantEntity::getSkillName)
        );
        Map<String, List<String>> skillMap = new HashMap<>();
        for (SysRoleSkillGrantEntity sg : skillEntities) {
            skillMap.computeIfAbsent(sg.getRoleCode(), k -> new ArrayList<>()).add(sg.getSkillName());
        }

        List<SysRoleOrgScopeEntity> scopeEntities = roleOrgScopeMapper.selectList(
                new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                        .eq(SysRoleOrgScopeEntity::getTenantId, tenantId)
        );
        Map<String, List<UUID>> customOrgMap = new HashMap<>();
        for (SysRoleOrgScopeEntity sc : scopeEntities) {
            customOrgMap.computeIfAbsent(sc.getRoleCode(), k -> new ArrayList<>()).add(sc.getOrgId());
        }

        List<RoleItem> result = new ArrayList<>();
        for (SysRoleEntity r : roleEntities) {
            String effectiveScope = (r.getDataScope() != null && !r.getDataScope().isBlank())
                    ? r.getDataScope()
                    : (Boolean.TRUE.equals(r.getAdmin()) ? DataScopeType.ALL.name() : DataScopeType.ORG_AND_CHILD.name());
            result.add(new RoleItem(
                    r.getId(),
                    r.getRoleCode(),
                    r.getRoleName(),
                    r.getDescription() != null ? r.getDescription() : "",
                    Boolean.TRUE.equals(r.getAdmin()),
                    effectiveScope,
                    customOrgMap.getOrDefault(r.getRoleCode(), List.of()),
                    permMap.getOrDefault(r.getRoleCode(), List.of()),
                    skillMap.getOrDefault(r.getRoleCode(), List.of())
            ));
        }
        return result;
    }

    /**
     * 创建新角色并默认授予基础对话菜单权限及数据权限范围。
     *
     * @param cmd 新增角色命令
     * @return 新创建的角色信息
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public RoleItem createRole(CreateRoleCommand cmd) {
        String rawRoleCode = cmd.roleCode();
        String roleName = cmd.roleName();
        String description = cmd.description();
        if (rawRoleCode == null || rawRoleCode.isBlank()) {
            // 角色编码不能为空
            throw BusinessException.of(SystemErrorCode.ROLE_CODE_REQUIRED);
        }
        if (roleName == null || roleName.isBlank()) {
            // 角色名称不能为空
            throw BusinessException.of(SystemErrorCode.ROLE_NAME_REQUIRED);
        }
        String roleCode = rawRoleCode.trim().toUpperCase(Locale.ROOT);
        if (!roleCode.matches("^[A-Z0-9_-]{2,64}$")) {
            // 角色编码仅支持 2-64 位大写字母、数字、下划线或短横线
            throw BusinessException.of(SystemErrorCode.ROLE_CODE_INVALID);
        }
        String tenantId = resolveCurrentTenantId();
        Long dup = roleMapper.selectCount(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, tenantId)
                        .eq(SysRoleEntity::getRoleCode, roleCode)
        );
        if (dup != null && dup > 0) {
            // 角色编码已存在: {0}
            throw BusinessException.of(SystemErrorCode.ROLE_CODE_EXISTS, roleCode);
        }

        UserContext ctx = requireAuthenticatedUser();
        DataScopeType scope = (cmd.dataScope() == null)
                ? DataScopeType.ORG_AND_CHILD
                : parseDataScopeStrict(cmd.dataScope());
        Set<UUID> validatedCustomOrgs = validateAndDeduplicateCustomOrgs(tenantId, scope, cmd.customOrgIds());
        assertCanConfigureRoleDataScope(new RoleScopeConfigCheck(ctx, tenantId, null, scope, validatedCustomOrgs));

        OffsetDateTime now = OffsetDateTime.now();
        SysRoleEntity entity = new SysRoleEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setRoleCode(roleCode);
        entity.setRoleName(roleName.trim());
        entity.setDescription(description != null ? description.trim() : "");
        entity.setAdmin(false);
        entity.setDataScope(scope.name());
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        roleMapper.insert(entity);

        List<UUID> savedCustomOrgs = persistRoleCustomOrgs(roleCode, scope, validatedCustomOrgs, now);

        // 新建角色默认授予基础对话菜单权限，避免登录后空白
        SysRolePermissionEntity defaultPerm = new SysRolePermissionEntity();
        defaultPerm.setId(UuidV7Util.nextId());
        defaultPerm.setTenantId(tenantId);
        defaultPerm.setRoleCode(roleCode);
        defaultPerm.setPermCode(DEFAULT_CHAT_MENU_CODE);
        defaultPerm.setCreatedAt(now);
        rolePermissionMapper.insert(defaultPerm);
        rolePermissionCacheService.evictRole(tenantId, roleCode);

        return new RoleItem(
                entity.getId(),
                roleCode,
                entity.getRoleName(),
                entity.getDescription(),
                false,
                scope.name(),
                savedCustomOrgs,
                List.of(DEFAULT_CHAT_MENU_CODE),
                List.of()
        );
    }

    /**
     * 更新指定角色的数据权限范围及自定义组织集合。
     *
     * @param rawRoleCode  原始角色编码
     * @param dataScope    目标数据权限范围
     * @param customOrgIds 自定义组织 ID 列表（仅 {@code CUSTOM} 时保存）
     * @return 更新后的角色信息
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public RoleItem updateRoleDataScope(String rawRoleCode, String dataScope, List<UUID> customOrgIds) {
        UserContext ctx = requireAuthenticatedUser();
        String tenantId = resolveCurrentTenantId();
        String roleCode = normalizeRoleCode(rawRoleCode);
        SysRoleEntity role = roleMapper.selectOne(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, tenantId)
                        .eq(SysRoleEntity::getRoleCode, roleCode)
        );
        if (role == null) {
            // 角色不存在: {0}
            throw BusinessException.of(SystemErrorCode.ROLE_NOT_FOUND, roleCode);
        }
        DataScopeType scope = parseDataScopeStrict(dataScope);
        if (Boolean.TRUE.equals(role.getAdmin()) && scope != DataScopeType.ALL) {
            // 内置系统管理员角色的数据权限必须保持为 ALL
            throw BusinessException.of(SystemErrorCode.ROLE_BUILTIN_ADMIN_SCOPE_LOCKED);
        }
        Set<UUID> validatedCustomOrgs = validateAndDeduplicateCustomOrgs(tenantId, scope, customOrgIds);
        assertCanConfigureRoleDataScope(new RoleScopeConfigCheck(ctx, tenantId, role, scope, validatedCustomOrgs));

        OffsetDateTime now = OffsetDateTime.now();
        roleMapper.update(
                new LambdaUpdateWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getId, role.getId())
                        .set(SysRoleEntity::getDataScope, scope.name())
                        .set(SysRoleEntity::getUpdatedAt, now)
        );
        List<UUID> savedCustomOrgs = persistRoleCustomOrgs(roleCode, scope, validatedCustomOrgs, now);
        invalidateTenantAuthScope(tenantId);
        List<String> perms = resolvePermissionsForRoles(List.of(roleCode));
        List<String> skills = resolveAllowedSkills(List.of(roleCode)).skillNames();
        return new RoleItem(
                role.getId(),
                roleCode,
                role.getRoleName(),
                role.getDescription() != null ? role.getDescription() : "",
                Boolean.TRUE.equals(role.getAdmin()),
                scope.name(),
                savedCustomOrgs,
                perms,
                skills
        );
    }

    /**
     * 全量替换指定角色的功能权限绑定，内置 ADMIN 角色自动保底角色授权入口权限。
     *
     * @param rawRoleCode 原始角色编码
     * @param permCodes   目标权限编码列表
     * @return 生效的权限编码列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<String> updateRolePermissions(String rawRoleCode, List<String> permCodes) {
        String roleCode = normalizeRoleCode(rawRoleCode);
        ensureRoleExists(roleCode);
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (permCodes != null) {
            for (String p : permCodes) {
                if (p != null && !p.isBlank()) {
                    normalized.add(p.trim());
                }
            }
        }
        if (BuiltInRoleConstants.ROLE_ADMIN.equals(roleCode)) {
            // 仅保底角色授权入口防止管理员把自己永久锁死在权限配置页外，其余所有菜单与按钮权限均按实际勾选生效
            normalized.add("menu:system");
            normalized.add("menu:system:roles");
            normalized.add("sys:role:manage");
            normalized.add("sys:role:auth");
        }

        String tenantId = resolveCurrentTenantId();
        rolePermissionMapper.delete(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, tenantId)
                        .eq(SysRolePermissionEntity::getRoleCode, roleCode)
        );
        OffsetDateTime now = OffsetDateTime.now();
        for (String perm : normalized) {
            SysRolePermissionEntity rp = new SysRolePermissionEntity();
            rp.setId(UuidV7Util.nextId());
            rp.setTenantId(tenantId);
            rp.setRoleCode(roleCode);
            rp.setPermCode(perm);
            rp.setCreatedAt(now);
            rolePermissionMapper.insert(rp);
        }
        rolePermissionCacheService.evictRole(tenantId, roleCode);
        invalidateTenantAuthScope(tenantId);
        return new ArrayList<>(normalized);
    }

    /**
     * 全量替换指定角色允许使用的 Agent 技能白名单。
     *
     * @param rawRoleCode 原始角色编码
     * @param skillNames  目标技能名称列表
     * @param operator    操作人用户名
     * @return 生效的技能名称列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<String> updateRoleSkills(String rawRoleCode, List<String> skillNames, String operator) {
        String roleCode = normalizeRoleCode(rawRoleCode);
        ensureRoleExists(roleCode);

        String tenantId = resolveCurrentTenantId();
        roleSkillGrantMapper.delete(
                new LambdaQueryWrapper<SysRoleSkillGrantEntity>()
                        .eq(SysRoleSkillGrantEntity::getTenantId, tenantId)
                        .eq(SysRoleSkillGrantEntity::getRoleCode, roleCode)
        );
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (skillNames != null) {
            for (String s : skillNames) {
                if (s != null && !s.isBlank()) {
                    normalized.add(s.trim());
                }
            }
        }
        String createdBy = (operator != null && !operator.isBlank())
                ? operator.trim() : BuiltInRoleConstants.USERNAME_ADMIN;
        OffsetDateTime now = OffsetDateTime.now();
        for (String skill : normalized) {
            SysRoleSkillGrantEntity grant = new SysRoleSkillGrantEntity();
            grant.setId(UuidV7Util.nextId());
            grant.setTenantId(tenantId);
            grant.setRoleCode(roleCode);
            grant.setSkillName(skill);
            grant.setCreatedBy(createdBy);
            grant.setCreatedAt(now);
            roleSkillGrantMapper.insert(grant);
        }
        return new ArrayList<>(normalized);
    }

    /**
     * 级联删除指定角色及其关联的用户任职、数据范围、功能权限与技能授权记录（内置 ADMIN 角色不可删除）。
     *
     * @param rawRoleCode 原始角色编码
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRole(String rawRoleCode) {
        String roleCode = normalizeRoleCode(rawRoleCode);
        if (BuiltInRoleConstants.ROLE_ADMIN.equals(roleCode)) {
            // 内置系统管理员角色不可删除
            throw BusinessException.of(SystemErrorCode.ROLE_BUILTIN_ADMIN_DELETE_FORBIDDEN);
        }
        String tenantId = resolveCurrentTenantId();
        userAssignmentMapper.delete(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                        .eq(SysUserAssignmentEntity::getRoleCode, roleCode)
        );
        roleOrgScopeMapper.delete(
                new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                        .eq(SysRoleOrgScopeEntity::getTenantId, tenantId)
                        .eq(SysRoleOrgScopeEntity::getRoleCode, roleCode)
        );
        rolePermissionMapper.delete(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, tenantId)
                        .eq(SysRolePermissionEntity::getRoleCode, roleCode)
        );
        roleSkillGrantMapper.delete(
                new LambdaQueryWrapper<SysRoleSkillGrantEntity>()
                        .eq(SysRoleSkillGrantEntity::getTenantId, tenantId)
                        .eq(SysRoleSkillGrantEntity::getRoleCode, roleCode)
        );
        roleMapper.delete(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, tenantId)
                        .eq(SysRoleEntity::getRoleCode, roleCode)
        );
        rolePermissionCacheService.evictRole(tenantId, roleCode);
        invalidateTenantAuthScope(tenantId);
    }

    private void invalidateTenantAuthScope(String tenantId) {
        if (authScopeCacheService != null) {
            authScopeCacheService.invalidateTenant(tenantId);
        }
    }

    /**
     * 解析指定角色集合在当前租户下是否包含管理员角色以及允许使用的去重技能白名单。
     *
     * @param rawRoles 原始角色编码列表
     * @return 技能白名单解析结果
     */
    @Override
    public AllowedSkillsResult resolveAllowedSkills(List<String> rawRoles) {
        List<String> roles = normalizeRoles(rawRoles);
        if (roles.isEmpty()) {
            return new AllowedSkillsResult(List.of(), false, List.of());
        }
        String tenantId = resolveCurrentTenantId();
        Long adminCount = roleMapper.selectCount(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, tenantId)
                        .eq(SysRoleEntity::getAdmin, true)
                        .in(SysRoleEntity::getRoleCode, roles)
        );
        boolean isAdmin = adminCount != null && adminCount > 0;

        List<String> allowedSkills = roleSkillGrantMapper.selectList(
                        new LambdaQueryWrapper<SysRoleSkillGrantEntity>()
                                .eq(SysRoleSkillGrantEntity::getTenantId, tenantId)
                                .in(SysRoleSkillGrantEntity::getRoleCode, roles)
                                .orderByAsc(SysRoleSkillGrantEntity::getSkillName)
                ).stream()
                .map(SysRoleSkillGrantEntity::getSkillName)
                .distinct()
                .toList();
        return new AllowedSkillsResult(roles, isAdmin, allowedSkills);
    }

    /**
     * 汇总指定角色集合在当前租户下拥有的全部去重权限编码。
     *
     * @param rawRoles 原始角色编码列表
     * @return 去重后的权限编码列表
     */
    @Override
    public List<String> resolvePermissionsForRoles(List<String> rawRoles) {
        List<String> roles = normalizeRoles(rawRoles);
        if (roles.isEmpty()) {
            return List.of();
        }
        return rolePermissionCacheService.getPermissionsForRoles(resolveCurrentTenantId(), roles);
    }

    /**
     * 解析当前请求上下文中的租户标识（未透传时回退默认租户以兼容登录前内部鉴权流程）。
     *
     * @return 生效的租户标识
     */
    private String resolveCurrentTenantId() {
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.tenantId() != null && !ctx.tenantId().isBlank()) {
            return ctx.tenantId().trim();
        }
        return DEFAULT_TENANT;
    }

    /**
     * 校验指定角色编码在默认租户下是否存在，不存在时抛出非法参数异常。
     *
     * @param roleCode 规范化后的角色编码
     */
    @Override
    public void ensureRoleExists(String roleCode) {
        String tenantId = resolveCurrentTenantId();
        Long exists = roleMapper.selectCount(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, tenantId)
                        .eq(SysRoleEntity::getRoleCode, roleCode)
        );
        if (exists == null || exists == 0) {
            // 角色不存在: {0}
            throw BusinessException.of(SystemErrorCode.ROLE_NOT_FOUND, roleCode);
        }
    }

    /**
     * 校验非空并规范化单个角色编码为去空白大写形式。
     *
     * @param rawRoleCode 原始角色编码
     * @return 规范化后的角色编码
     */
    @Override
    public String normalizeRoleCode(String rawRoleCode) {
        if (rawRoleCode == null || rawRoleCode.isBlank()) {
            // 角色编码不能为空
            throw BusinessException.of(SystemErrorCode.ROLE_CODE_REQUIRED);
        }
        return rawRoleCode.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 拆分逗号分隔的角色编码列表，执行去空白、转大写与保序去重处理。
     *
     * @param rawRoles 原始角色编码列表
     * @return 规范化且去重后的角色编码列表
     */
    @Override
    public List<String> normalizeRoles(List<String> rawRoles) {
        if (rawRoles == null || rawRoles.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String item : rawRoles) {
            if (item == null || item.isBlank()) {
                continue;
            }
            for (String part : item.split(",")) {
                if (!part.isBlank()) {
                    set.add(part.trim().toUpperCase(Locale.ROOT));
                }
            }
        }
        return new ArrayList<>(set);
    }

    private record RoleScopeConfigCheck(
            UserContext operator,
            String tenantId,
            SysRoleEntity existingRole,
            DataScopeType targetScope,
            Set<UUID> validatedCustomOrgs
    ) {}

    /**
     * 获取当前已认证操作人上下文，未认证时按 Fail-Closed 策略拒绝。
     *
     * @return 当前用户上下文
     */
    private UserContext requireAuthenticatedUser() {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            // 未登录或身份凭证无效，请重新登录
            throw BusinessException.of(CommonErrorCode.AUTH_UNAUTHENTICATED);
        }
        return ctx;
    }

    /**
     * 严格解析角色数据权限配置输入，拒绝缺失、空白或未知值，避免静默降级覆盖原配置。
     *
     * @param rawDataScope 请求传入的数据权限字符串
     * @return 合法的数据权限枚举
     */
    private DataScopeType parseDataScopeStrict(String rawDataScope) {
        return DataScopeType.parseStrict(rawDataScope)
                .orElseThrow(() -> {
                    // 无效的数据权限范围，仅支持 ALL、ORG_AND_CHILD、CUSTOM、ORG、SELF
                    return BusinessException.of(SystemErrorCode.ROLE_DATA_SCOPE_INVALID);
                });
    }

    /**
     * 校验当前操作者是否有权配置目标角色的数据权限范围（与人员任职分配保持同一授权上限，
     * 防止受限管理员借修改共享角色或超界自定义组织实现横向/垂直提权）。
     *
     * @param check 角色数据权限配置校验参数
     */
    private void assertCanConfigureRoleDataScope(RoleScopeConfigCheck check) {
        UserContext ctx = check.operator();
        SysRoleEntity existingRole = check.existingRole();
        DataScopeType targetScope = check.targetScope();

        if (existingRole != null && Boolean.TRUE.equals(existingRole.getAdmin()) && !ctx.admin()) {
            // 无权配置超出自身数据权限范围或影响范围外组织的角色
            throw BusinessException.of(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN);
        }
        if (ctx.canAccessAllOrgs()) {
            return;
        }
        if (targetScope == DataScopeType.ALL) {
            // 无权配置超出自身数据权限范围或影响范围外组织的角色
            throw BusinessException.of(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN);
        }

        DataScopeType operatorScope = ctx.effectiveDataScope();
        Set<UUID> operatorAllowedOrgs = ctx.allowedOrgUuids();
        Set<UUID> holderOrgIds = existingRole != null
                ? resolveActiveRoleHolderOrgIds(check.tenantId(), existingRole.getRoleCode())
                : Set.of();

        // 修改已有共享角色时，该角色所有现存有效持有人均须处于操作者可管组织集合内
        if (!holderOrgIds.isEmpty() && !operatorAllowedOrgs.containsAll(holderOrgIds)) {
            // 无权配置超出自身数据权限范围或影响范围外组织的角色
            throw BusinessException.of(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN);
        }

        if (targetScope == DataScopeType.SELF) {
            return;
        }
        if (operatorScope == DataScopeType.SELF || operatorAllowedOrgs.isEmpty()) {
            // 无权配置超出自身数据权限范围或影响范围外组织的角色
            throw BusinessException.of(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN);
        }
        if (targetScope == DataScopeType.CUSTOM) {
            if (check.validatedCustomOrgs().isEmpty()
                    || !operatorAllowedOrgs.containsAll(check.validatedCustomOrgs())) {
                // 无权配置超出自身数据权限范围或影响范围外组织的角色
                throw BusinessException.of(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN);
            }
            return;
        }
        if (targetScope == DataScopeType.ORG_AND_CHILD) {
            if (orgService == null) {
                // 无权配置超出自身数据权限范围或影响范围外组织的角色
                throw BusinessException.of(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN);
            }
            Set<UUID> orgsToCheck = new LinkedHashSet<>(holderOrgIds);
            if (orgsToCheck.isEmpty() && ctx.activeOrgUuid() != null) {
                orgsToCheck.add(ctx.activeOrgUuid());
            }
            if (orgsToCheck.isEmpty()) {
                // 无权配置超出自身数据权限范围或影响范围外组织的角色
                throw BusinessException.of(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN);
            }
            for (UUID targetOrgId : orgsToCheck) {
                List<UUID> subtree = orgService.resolveOrgSubtreeIds(check.tenantId(), targetOrgId);
                if (subtree == null || subtree.isEmpty() || !operatorAllowedOrgs.containsAll(subtree)) {
                    // 无权配置超出自身数据权限范围或影响范围外组织的角色
                    throw BusinessException.of(SystemErrorCode.ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN);
                }
            }
        }
    }

    /**
     * 查询指定角色在当前租户下所有有效任职涉及的去重组织 ID 集合。
     *
     * @param tenantId 当前租户 ID
     * @param roleCode 角色编码
     * @return 受影响的任职组织 ID 集合
     */
    private Set<UUID> resolveActiveRoleHolderOrgIds(String tenantId, String roleCode) {
        List<SysUserAssignmentEntity> assignments = userAssignmentMapper.selectList(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .select(SysUserAssignmentEntity::getOrgId)
                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                        .eq(SysUserAssignmentEntity::getRoleCode, roleCode)
                        .eq(SysUserAssignmentEntity::getStatus, EnableStatus.ACTIVE.name())
        );
        if (assignments == null || assignments.isEmpty()) {
            return Set.of();
        }
        Set<UUID> orgIds = new LinkedHashSet<>();
        for (SysUserAssignmentEntity a : assignments) {
            if (a != null && a.getOrgId() != null) {
                orgIds.add(a.getOrgId());
            }
        }
        return orgIds;
    }

    /**
     * 校验并去重自定义数据权限组织集合（仅 {@code CUSTOM} 范围要求非空且所有组织在当前租户下启用）。
     *
     * @param tenantId     当前租户 ID
     * @param scope        目标数据权限范围
     * @param customOrgIds 原始自定义组织 ID 列表
     * @return 去重校验后的组织 ID 集合
     */
    private Set<UUID> validateAndDeduplicateCustomOrgs(
            String tenantId,
            DataScopeType scope,
            List<UUID> customOrgIds
    ) {
        if (scope != DataScopeType.CUSTOM) {
            return Set.of();
        }
        LinkedHashSet<UUID> dedup = new LinkedHashSet<>();
        if (customOrgIds != null) {
            for (UUID orgId : customOrgIds) {
                if (orgId != null) {
                    dedup.add(orgId);
                }
            }
        }
        if (dedup.isEmpty()) {
            // 自定义数据权限至少需要选择一个组织机构
            throw BusinessException.of(SystemErrorCode.ROLE_CUSTOM_ORGS_REQUIRED);
        }
        validateActiveCustomOrgs(tenantId, dedup);
        return dedup;
    }

    /**
     * 持久化角色自定义数据权限组织列表（先清后插，仅 {@code CUSTOM} 范围写入明细）。
     *
     * @param roleCode            角色编码
     * @param scope               数据权限范围
     * @param validatedCustomOrgs 已校验的去重组织 ID 集合
     * @param now                 当前时间
     * @return 实际保存的去重组织 ID 列表
     */
    private List<UUID> persistRoleCustomOrgs(
            String roleCode,
            DataScopeType scope,
            Set<UUID> validatedCustomOrgs,
            OffsetDateTime now
    ) {
        String tenantId = resolveCurrentTenantId();
        roleOrgScopeMapper.delete(
                new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                        .eq(SysRoleOrgScopeEntity::getTenantId, tenantId)
                        .eq(SysRoleOrgScopeEntity::getRoleCode, roleCode)
        );
        if (scope != DataScopeType.CUSTOM) {
            return List.of();
        }
        for (UUID orgId : validatedCustomOrgs) {
            SysRoleOrgScopeEntity sc = new SysRoleOrgScopeEntity();
            sc.setId(UuidV7Util.nextId());
            sc.setTenantId(tenantId);
            sc.setRoleCode(roleCode);
            sc.setOrgId(orgId);
            sc.setCreatedAt(now);
            roleOrgScopeMapper.insert(sc);
        }
        return new ArrayList<>(validatedCustomOrgs);
    }

    /**
     * 校验自定义数据权限勾选的组织机构全部存在、归属当前租户且处于启用状态。
     *
     * @param tenantId 当前租户 ID
     * @param orgIds   去重后的目标组织 ID 集合
     */
    private void validateActiveCustomOrgs(String tenantId, Set<UUID> orgIds) {
        if (orgMapper == null || orgIds.isEmpty()) {
            return;
        }
        List<SysOrgEntity> existingOrgs = orgMapper.selectBatchIds(orgIds);
        long validCount = existingOrgs.stream()
                .filter(Objects::nonNull)
                .filter(org -> tenantId.equals(org.getTenantId()) || org.getTenantId() == null)
                .filter(org -> EnableStatus.isActive(org.getStatus()))
                .map(SysOrgEntity::getId)
                .distinct()
                .count();
        if (validCount != orgIds.size()) {
            // 所选自定义组织不存在或已停用
            throw BusinessException.of(SystemErrorCode.ROLE_CUSTOM_ORG_INVALID);
        }
    }
}
