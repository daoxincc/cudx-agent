package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import com.cudx.cloud.system.service.AuthScopeCacheService;
import com.cudx.cloud.system.service.SystemRoleService;
import com.cudx.cloud.system.service.SystemUserService;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 系统用户多组织任职编排与视图组装协作者。
 * <p>
 * 负责用户多组织任职的替换、跨组织范围保护、默认组织解析、视图批量装配及权限缓存失效通知。
 */
final class SystemUserAssignmentSupport {

    private final SysUserMapper userMapper;
    private final SysUserAssignmentMapper userAssignmentMapper;
    private final SysOrgMapper orgMapper;
    private final SysRoleMapper roleMapper;
    private final SystemRoleService roleService;
    private final SystemUserScopeGuard scopeGuard;
    private AuthScopeCacheService authScopeCacheService;

    /**
     * 任职协作者依赖集合。
     *
     * @param userMapper           用户数据访问接口
     * @param userAssignmentMapper 用户多组织任职访问接口
     * @param orgMapper            组织机构访问接口
     * @param roleMapper           角色数据访问接口
     * @param roleService          角色管理服务
     * @param scopeGuard           数据权限守卫
     */
    record Dependencies(
            SysUserMapper userMapper,
            SysUserAssignmentMapper userAssignmentMapper,
            SysOrgMapper orgMapper,
            SysRoleMapper roleMapper,
            SystemRoleService roleService,
            SystemUserScopeGuard scopeGuard
    ) {
    }

    /**
     * 构造方法，注入任职管理所需依赖。
     *
     * @param deps 任职协作者依赖集合
     */
    SystemUserAssignmentSupport(Dependencies deps) {
        this.userMapper = deps.userMapper();
        this.userAssignmentMapper = deps.userAssignmentMapper();
        this.orgMapper = deps.orgMapper();
        this.roleMapper = deps.roleMapper();
        this.roleService = deps.roleService();
        this.scopeGuard = deps.scopeGuard();
    }

    /**
     * 设置可选的动态权限快照缓存服务。
     *
     * @param authScopeCacheService 动态权限快照缓存服务
     */
    void setAuthScopeCacheService(AuthScopeCacheService authScopeCacheService) {
        this.authScopeCacheService = authScopeCacheService;
    }

    /**
     * 若权限快照缓存服务已装配，则精准递增指定用户的权限版本号使状态或任职变更立即生效。
     *
     * @param tenantId 租户标识
     * @param userId   用户主键 ID
     */
    void invalidateUserAuthScope(String tenantId, UUID userId) {
        if (authScopeCacheService != null) {
            authScopeCacheService.invalidateUser(tenantId, userId);
        }
    }

    /**
     * 替换指定用户的组织任职关系：校验数据权限边界与角色防垂直提权，并在非全量组织权限下保护操作人无权触碰的其他组织任职。
     *
     * @param existing     目标用户实体
     * @param assignments  目标任职列表
     * @param newlyCreated 是否为新建用户初始化任职
     * @return 生效的任职展示项列表
     */
    List<SystemUserService.UserAssignmentItem> replaceUserAssignments(
            SysUserEntity existing,
            List<SystemUserService.UserAssignmentCommand> assignments,
            boolean newlyCreated
    ) {
        UserContext ctx = scopeGuard.requireAuthenticatedUser();
        String tenantId = scopeGuard.resolveCurrentTenantId();
        UUID userId = existing.getId();
        List<SysUserAssignmentEntity> existingAssignments = newlyCreated
                ? List.of()
                : scopeGuard.assertCanManageUser(existing, ctx, false);

        List<SysUserAssignmentEntity> preservedOutOfScope = new ArrayList<>();
        Set<UUID> manageableExistingOrgIds = new HashSet<>();
        if (!newlyCreated && !ctx.canAccessAllOrgs()) {
            for (SysUserAssignmentEntity row : existingAssignments) {
                if (scopeGuard.canWriteOrg(row.getOrgId(), ctx)) {
                    manageableExistingOrgIds.add(row.getOrgId());
                } else {
                    preservedOutOfScope.add(row);
                }
            }
        }

        if (assignments == null || assignments.isEmpty()) {
            clearAssignmentsInScope(
                    new ClearScopeCommand(existing, ctx, tenantId, newlyCreated, preservedOutOfScope, manageableExistingOrgIds));
            return List.of();
        }

        // 规范化与去重 (orgId, roleCode)，同时强制校验可写组织边界与防越权委派
        Map<String, SystemUserService.UserAssignmentCommand> dedup = new LinkedHashMap<>();
        UUID primaryOrgId = null;
        boolean hasAdminRole = preservedOutOfScope.stream()
                .anyMatch(r -> BuiltInRoleConstants.ROLE_ADMIN.equalsIgnoreCase(r.getRoleCode()));
        for (SystemUserService.UserAssignmentCommand item : assignments) {
            if (item == null || item.orgId() == null) {
                // 任职组织不能为空
                throw BusinessException.of(SystemErrorCode.USER_ASSIGNMENT_ORG_REQUIRED);
            }
            String roleCode = roleService.normalizeRoleCode(item.roleCode());
            roleService.ensureRoleExists(roleCode);
            ensureOrgExists(item.orgId());
            DataScopeValidator.assertManageableOrg(item.orgId());
            if (BuiltInRoleConstants.ROLE_ADMIN.equals(roleCode)) {
                hasAdminRole = true;
            }
            if (item.primary() && primaryOrgId == null) {
                primaryOrgId = item.orgId();
            }
            String key = item.orgId() + ":" + roleCode;
            dedup.putIfAbsent(key, new SystemUserService.UserAssignmentCommand(
                    item.orgId(),
                    roleCode,
                    item.positionTitle() != null ? item.positionTitle().trim() : "",
                    item.primary()
            ));
        }
        scopeGuard.assertCanAssignRoles(dedup.values(), ctx);
        if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername()) && !hasAdminRole) {
            // 内置系统管理员账号必须至少保留一条 ADMIN 角色任职
            throw BusinessException.of(SystemErrorCode.USER_BUILTIN_ADMIN_ROLE_REQUIRED);
        }
        if (primaryOrgId == null) {
            primaryOrgId = dedup.values().iterator().next().orgId();
        }

        if (ctx.canAccessAllOrgs() || newlyCreated) {
            userAssignmentMapper.delete(
                    new LambdaQueryWrapper<SysUserAssignmentEntity>()
                            .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                            .eq(SysUserAssignmentEntity::getUserId, userId)
            );
        } else if (!manageableExistingOrgIds.isEmpty()) {
            userAssignmentMapper.delete(
                    new LambdaQueryWrapper<SysUserAssignmentEntity>()
                            .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                            .eq(SysUserAssignmentEntity::getUserId, userId)
                            .in(SysUserAssignmentEntity::getOrgId, manageableExistingOrgIds)
            );
        }

        List<SysUserAssignmentEntity> inserted = new ArrayList<>();
        boolean preservedHasPrimary = preservedOutOfScope.stream().anyMatch(r -> Boolean.TRUE.equals(r.getPrimary()));
        for (SystemUserService.UserAssignmentCommand cmd : dedup.values()) {
            SysUserAssignmentEntity row = new SysUserAssignmentEntity();
            row.setId(UuidV7Util.nextId());
            row.setTenantId(tenantId);
            row.setUserId(userId);
            row.setOrgId(cmd.orgId());
            row.setRoleCode(cmd.roleCode());
            row.setPositionTitle(cmd.positionTitle());
            row.setPrimary(!preservedHasPrimary && primaryOrgId.equals(cmd.orgId()));
            row.setStatus(EnableStatus.ACTIVE.name());
            userAssignmentMapper.insert(row);
            inserted.add(row);
        }

        List<SysUserAssignmentEntity> effectiveAll = new ArrayList<>(preservedOutOfScope.size() + inserted.size());
        effectiveAll.addAll(preservedOutOfScope);
        effectiveAll.addAll(inserted);

        // 若管理员撤除了用户上次激活的组织，清理 last_active_org_id，下次登录自动降级为首个有效组织
        if (existing.getLastActiveOrgId() != null) {
            boolean stillAssigned = effectiveAll.stream()
                    .anyMatch(row -> existing.getLastActiveOrgId().equals(row.getOrgId()));
            if (!stillAssigned) {
                clearLastActiveOrgIfNeeded(existing);
            }
        }
        if (!newlyCreated) {
            invalidateUserAuthScope(tenantId, userId);
        }
        return buildAssignmentItemMap(inserted).getOrDefault(userId, List.of());
    }

    /**
     * 批量查询用户实体对应的多组织任职并组装为 {@link SystemUserService.UserItem} 列表。
     *
     * @param userEntities 用户实体列表
     * @return 组装后的用户展示项列表
     */
    List<SystemUserService.UserItem> assembleUserItems(List<SysUserEntity> userEntities) {
        if (userEntities == null || userEntities.isEmpty()) {
            return List.of();
        }
        String tenantId = scopeGuard.resolveCurrentTenantId();
        List<UUID> userIds = userEntities.stream().map(SysUserEntity::getId).toList();
        List<SysUserAssignmentEntity> assignmentRows = userAssignmentMapper.selectList(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                        .in(SysUserAssignmentEntity::getUserId, userIds)
                        .orderByDesc(SysUserAssignmentEntity::getPrimary)
                        .orderByAsc(SysUserAssignmentEntity::getCreatedAt)
        );
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.isAuthenticated() && !ctx.canAccessAllOrgs()) {
            assignmentRows = assignmentRows.stream()
                    .filter(row -> scopeGuard.canWriteOrg(row.getOrgId(), ctx))
                    .toList();
        }
        Map<UUID, List<SystemUserService.UserAssignmentItem>> assignmentMap = buildAssignmentItemMap(assignmentRows);

        List<SystemUserService.UserItem> result = new ArrayList<>(userEntities.size());
        for (SysUserEntity u : userEntities) {
            List<SystemUserService.UserAssignmentItem> items = assignmentMap.getOrDefault(u.getId(), List.of());
            List<String> roleCodes = items.stream()
                    .map(SystemUserService.UserAssignmentItem::roleCode)
                    .distinct()
                    .toList();
            result.add(new SystemUserService.UserItem(
                    u.getId(),
                    u.getUsername(),
                    u.getNickname(),
                    u.getEmail() != null ? u.getEmail() : "",
                    u.getStatus(),
                    roleCodes,
                    items,
                    u.getCreatedAt() != null ? u.getCreatedAt().toString() : ""
            ));
        }
        return result;
    }

    /**
     * 解析默认挂载的组织 ID（优先当前操作人激活组织，其次首个根组织）。
     *
     * @return 默认组织 ID
     */
    UUID resolveDefaultOrgIdForAssignment() {
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.activeOrgUuid() != null) {
            return ctx.activeOrgUuid();
        }
        String tenantId = scopeGuard.resolveCurrentTenantId();
        List<SysOrgEntity> rootOrgs = orgMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<SysOrgEntity>()
                        .eq(SysOrgEntity::getTenantId, tenantId)
                        .orderByAsc(SysOrgEntity::getSortOrder)
        ).getRecords();
        SysOrgEntity rootOrg = rootOrgs.isEmpty() ? null : rootOrgs.get(0);
        if (rootOrg == null) {
            // 系统尚未初始化组织机构，请先创建组织
            throw BusinessException.of(SystemErrorCode.USER_ORG_NOT_INITIALIZED);
        }
        return rootOrg.getId();
    }

    /**
     * 清空目标用户在当前操作人权限范围内任职的命令参数。
     *
     * @param existing                 目标用户实体
     * @param ctx                      当前操作人上下文
     * @param tenantId                 租户 ID
     * @param newlyCreated             是否为新建用户
     * @param preservedOutOfScope      权限范围外需保留的任职列表
     * @param manageableExistingOrgIds 权限范围内可管理的组织 ID 集合
     */
    private record ClearScopeCommand(
            SysUserEntity existing,
            UserContext ctx,
            String tenantId,
            boolean newlyCreated,
            List<SysUserAssignmentEntity> preservedOutOfScope,
            Set<UUID> manageableExistingOrgIds
    ) {
    }

    /**
     * 当目标任职列表为空时，按操作人权限范围清空用户任职并维护 lastActiveOrgId 与权限缓存。
     *
     * @param cmd 清空任职范围命令
     */
    private void clearAssignmentsInScope(ClearScopeCommand cmd) {
        SysUserEntity existing = cmd.existing();
        UUID userId = existing.getId();
        if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername())) {
            // 内置系统管理员账号必须至少保留一条 ADMIN 角色任职
            throw BusinessException.of(SystemErrorCode.USER_BUILTIN_ADMIN_ROLE_REQUIRED);
        }
        if (cmd.ctx().canAccessAllOrgs()) {
            userAssignmentMapper.delete(
                    new LambdaQueryWrapper<SysUserAssignmentEntity>()
                            .eq(SysUserAssignmentEntity::getTenantId, cmd.tenantId())
                            .eq(SysUserAssignmentEntity::getUserId, userId)
            );
            clearLastActiveOrgIfNeeded(existing);
            if (!cmd.newlyCreated()) {
                invalidateUserAuthScope(cmd.tenantId(), userId);
            }
            return;
        }
        if (!cmd.manageableExistingOrgIds().isEmpty()) {
            userAssignmentMapper.delete(
                    new LambdaQueryWrapper<SysUserAssignmentEntity>()
                            .eq(SysUserAssignmentEntity::getTenantId, cmd.tenantId())
                            .eq(SysUserAssignmentEntity::getUserId, userId)
                            .in(SysUserAssignmentEntity::getOrgId, cmd.manageableExistingOrgIds())
            );
        }
        if (existing.getLastActiveOrgId() != null
                && cmd.preservedOutOfScope().stream().noneMatch(r -> existing.getLastActiveOrgId().equals(r.getOrgId()))) {
            clearLastActiveOrgIfNeeded(existing);
        }
        if (!cmd.newlyCreated()) {
            invalidateUserAuthScope(cmd.tenantId(), userId);
        }
    }

    /**
     * 批量补齐组织名称与角色名称，按用户 ID 分组构造任职展示项映射。
     *
     * @param rows 任职实体列表
     * @return 按用户 ID 分组的任职展示项映射
     */
    private Map<UUID, List<SystemUserService.UserAssignmentItem>> buildAssignmentItemMap(
            List<SysUserAssignmentEntity> rows
    ) {
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Set<UUID> orgIds = rows.stream().map(SysUserAssignmentEntity::getOrgId).collect(Collectors.toSet());
        Map<UUID, SysOrgEntity> orgMap = new HashMap<>();
        if (!orgIds.isEmpty()) {
            for (SysOrgEntity o : orgMapper.selectBatchIds(orgIds)) {
                orgMap.put(o.getId(), o);
            }
        }
        Set<String> roleCodes = rows.stream().map(SysUserAssignmentEntity::getRoleCode).collect(Collectors.toSet());
        Map<String, String> roleNameMap = new HashMap<>();
        if (!roleCodes.isEmpty()) {
            String tenantId = scopeGuard.resolveCurrentTenantId();
            List<SysRoleEntity> roleEntities = roleMapper.selectList(
                    new LambdaQueryWrapper<SysRoleEntity>()
                            .eq(SysRoleEntity::getTenantId, tenantId)
                            .in(SysRoleEntity::getRoleCode, roleCodes)
            );
            for (SysRoleEntity r : roleEntities) {
                roleNameMap.put(r.getRoleCode(), r.getRoleName());
            }
        }
        Map<UUID, List<SystemUserService.UserAssignmentItem>> map = new HashMap<>();
        for (SysUserAssignmentEntity a : rows) {
            SysOrgEntity org = orgMap.get(a.getOrgId());
            map.computeIfAbsent(a.getUserId(), k -> new ArrayList<>()).add(new SystemUserService.UserAssignmentItem(
                    a.getId(),
                    a.getOrgId(),
                    org != null ? org.getOrgCode() : "",
                    org != null ? org.getOrgName() : "未知组织",
                    a.getRoleCode(),
                    roleNameMap.getOrDefault(a.getRoleCode(), a.getRoleCode()),
                    a.getPositionTitle() != null ? a.getPositionTitle() : "",
                    Boolean.TRUE.equals(a.getPrimary()),
                    a.getStatus() != null ? a.getStatus() : EnableStatus.ACTIVE.name()
            ));
        }
        return map;
    }

    /**
     * 校验组织机构是否存在。
     *
     * @param orgId 组织主键 ID
     */
    private void ensureOrgExists(UUID orgId) {
        String tenantId = scopeGuard.resolveCurrentTenantId();
        SysOrgEntity org = orgMapper.selectById(orgId);
        if (org == null || (org.getTenantId() != null && !tenantId.equals(org.getTenantId()))) {
            // 组织机构不存在: {0}
            throw BusinessException.of(SystemErrorCode.USER_ORG_NOT_FOUND, orgId);
        }
    }

    /**
     * 清空用户的上次激活组织 ID（仅当当前值非空时执行局部更新）。
     *
     * @param user 用户实体
     */
    private void clearLastActiveOrgIfNeeded(SysUserEntity user) {
        if (user.getLastActiveOrgId() == null) {
            return;
        }
        userMapper.update(
                new LambdaUpdateWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getId, user.getId())
                        .set(SysUserEntity::getLastActiveOrgId, null)
                        .set(SysUserEntity::getUpdatedAt, OffsetDateTime.now())
        );
        user.setLastActiveOrgId(null);
    }
}
