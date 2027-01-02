package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysRoleOrgScopeEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemUserService;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 系统用户与任职数据权限守卫。
 * <p>
 * 负责租户解析、登录态校验、跨组织用户管理防横向越权校验，
 * 以及委派角色时的组织子集与防垂直提权校验。
 */
final class SystemUserScopeGuard {

    private final SysUserAssignmentMapper userAssignmentMapper;
    private final SysOrgMapper orgMapper;
    private final SysRoleMapper roleMapper;
    private final SystemOrgService orgService;
    private SysRoleOrgScopeMapper roleOrgScopeMapper;

    /**
     * 构造方法，注入组织、角色、任职数据访问接口与组织领域服务。
     *
     * @param userAssignmentMapper 用户多组织任职访问接口
     * @param orgMapper            组织机构访问接口
     * @param roleMapper           角色数据访问接口
     * @param orgService           组织机构管理服务
     */
    SystemUserScopeGuard(
            SysUserAssignmentMapper userAssignmentMapper,
            SysOrgMapper orgMapper,
            SysRoleMapper roleMapper,
            SystemOrgService orgService
    ) {
        this.userAssignmentMapper = userAssignmentMapper;
        this.orgMapper = orgMapper;
        this.roleMapper = roleMapper;
        this.orgService = orgService;
    }

    /**
     * 设置可选的角色自定义组织范围数据访问接口。
     *
     * @param roleOrgScopeMapper 角色自定义组织范围 Mapper
     */
    void setRoleOrgScopeMapper(SysRoleOrgScopeMapper roleOrgScopeMapper) {
        this.roleOrgScopeMapper = roleOrgScopeMapper;
    }

    /**
     * 解析当前请求上下文中的租户标识（未透传时回退默认租户）。
     *
     * @return 生效的租户标识
     */
    String resolveCurrentTenantId() {
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.tenantId() != null && !ctx.tenantId().isBlank()) {
            return ctx.tenantId().trim();
        }
        return TenantConstants.DEFAULT_TENANT;
    }

    /**
     * 获取当前已认证操作人上下文，未认证时按 Fail-Closed 策略拒绝。
     *
     * @return 当前用户上下文
     */
    UserContext requireAuthenticatedUser() {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            // 未登录或身份凭证无效，请重新登录
            throw BusinessException.of(CommonErrorCode.AUTH_UNAUTHENTICATED);
        }
        return ctx;
    }

    /**
     * 判断指定组织 ID 是否处于当前操作人的可写组织范围内。
     *
     * @param orgId 目标组织 ID
     * @param ctx   当前操作人上下文
     * @return 允许操作返回 {@code true}
     */
    boolean canWriteOrg(UUID orgId, UserContext ctx) {
        if (orgId == null) {
            return false;
        }
        if (ctx.canAccessAllOrgs()) {
            return true;
        }
        if (ctx.effectiveDataScope() == DataScopeType.SELF) {
            return Objects.equals(orgId, ctx.activeOrgUuid());
        }
        return ctx.allowedOrgUuids().contains(orgId);
    }

    /**
     * 校验当前操作人是否有权管理目标用户（防跨组织横向越权、防非管理员操作管理员账号、防误删跨组织共享账号）。
     *
     * @param targetUser     目标用户实体
     * @param ctx            当前操作人上下文
     * @param requireFullOwn 是否要求目标用户全部任职均处于操作人权限范围内（删除账号时为 {@code true}）
     * @return 目标用户既有任职列表
     */
    List<SysUserAssignmentEntity> assertCanManageUser(
            SysUserEntity targetUser,
            UserContext ctx,
            boolean requireFullOwn
    ) {
        if (ctx.admin()) {
            return List.of();
        }
        String tenantId = resolveCurrentTenantId();
        List<SysUserAssignmentEntity> targetAssignments = userAssignmentMapper.selectList(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                        .eq(SysUserAssignmentEntity::getUserId, targetUser.getId())
        );
        if (isTargetAdminUser(targetUser, targetAssignments)) {
            // 非管理员无权修改或删除管理员账号
            throw BusinessException.of(SystemErrorCode.USER_ADMIN_MANAGE_FORBIDDEN);
        }
        if (ctx.canAccessAllOrgs()) {
            return targetAssignments;
        }
        if (ctx.effectiveDataScope() == DataScopeType.SELF) {
            if (!Objects.equals(ctx.userId(), targetUser.getId().toString())) {
                // 无权操作当前数据权限范围之外的用户
                throw BusinessException.of(SystemErrorCode.USER_MANAGE_SCOPE_DENIED);
            }
            return targetAssignments;
        }
        Set<UUID> allowedOrgs = ctx.allowedOrgUuids();
        boolean hasManageableOrg = targetAssignments.stream()
                .anyMatch(a -> a.getOrgId() != null && allowedOrgs.contains(a.getOrgId()));
        boolean isSelf = Objects.equals(ctx.userId(), targetUser.getId().toString());
        if (!hasManageableOrg && !isSelf) {
            // 无权操作当前数据权限范围之外的用户
            throw BusinessException.of(SystemErrorCode.USER_MANAGE_SCOPE_DENIED);
        }
        if (requireFullOwn) {
            boolean hasOutOfScopeOrg = targetAssignments.stream()
                    .anyMatch(a -> a.getOrgId() != null && !allowedOrgs.contains(a.getOrgId()));
            if (hasOutOfScopeOrg) {
                // 无权操作当前数据权限范围之外的用户
                throw BusinessException.of(SystemErrorCode.USER_MANAGE_SCOPE_DENIED);
            }
        }
        return targetAssignments;
    }

    /**
     * 校验当前操作人是否有权授予目标任职中的角色集合（基于目标组织与角色的实际生效组织集合校验子集包含关系，防横向/垂直提权）。
     *
     * @param targetAssignments 目标任职命令集合
     * @param ctx               当前操作人上下文
     */
    void assertCanAssignRoles(Collection<SystemUserService.UserAssignmentCommand> targetAssignments, UserContext ctx) {
        if (ctx.admin() || targetAssignments == null || targetAssignments.isEmpty()) {
            return;
        }
        Set<String> targetRoleCodes = targetAssignments.stream()
                .map(SystemUserService.UserAssignmentCommand::roleCode)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (targetRoleCodes.stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase)) {
            // 无权授予管理员角色或超出自身数据权限范围的角色
            throw BusinessException.of(SystemErrorCode.USER_ASSIGN_ROLE_ESCALATION_FORBIDDEN);
        }
        String tenantId = resolveCurrentTenantId();
        List<SysRoleEntity> roleEntities = roleMapper.selectList(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, tenantId)
                        .in(SysRoleEntity::getRoleCode, targetRoleCodes)
        );
        Map<String, SysRoleEntity> roleMap = new HashMap<>();
        Set<String> customRoleCodes = new LinkedHashSet<>();
        for (SysRoleEntity role : roleEntities) {
            if (Boolean.TRUE.equals(role.getAdmin())) {
                // 无权授予管理员角色或超出自身数据权限范围的角色
                throw BusinessException.of(SystemErrorCode.USER_ASSIGN_ROLE_ESCALATION_FORBIDDEN);
            }
            roleMap.put(role.getRoleCode(), role);
            if (DataScopeType.fromString(role.getDataScope()) == DataScopeType.CUSTOM) {
                customRoleCodes.add(role.getRoleCode());
            }
        }
        if (ctx.canAccessAllOrgs()) {
            return;
        }

        DataScopeType operatorScope = ctx.effectiveDataScope();
        Set<UUID> operatorAllowedOrgs = ctx.allowedOrgUuids();
        Map<String, Set<UUID>> customRoleOrgMap = resolveActiveCustomRoleOrgs(tenantId, customRoleCodes);
        Map<UUID, List<UUID>> subtreeCache = new HashMap<>();

        // 逐条核验待授予角色的实际生效组织集合是否为当前操作人可管组织集合的子集，防止横向或垂直越权委派
        for (SystemUserService.UserAssignmentCommand cmd : targetAssignments) {
            SysRoleEntity role = roleMap.get(cmd.roleCode());
            if (role == null) {
                continue;
            }
            DataScopeType roleScope = DataScopeType.fromString(role.getDataScope());
            if (roleScope == DataScopeType.ALL) {
                // 无权授予管理员角色或超出自身数据权限范围的角色
                throw BusinessException.of(SystemErrorCode.USER_ASSIGN_ROLE_ESCALATION_FORBIDDEN);
            }
            if (roleScope == DataScopeType.SELF) {
                continue;
            }
            if (operatorScope == DataScopeType.SELF) {
                // 无权授予管理员角色或超出自身数据权限范围的角色
                throw BusinessException.of(SystemErrorCode.USER_ASSIGN_ROLE_ESCALATION_FORBIDDEN);
            }
            if (roleScope == DataScopeType.ORG) {
                if (!operatorAllowedOrgs.contains(cmd.orgId())) {
                    // 无权授予管理员角色或超出自身数据权限范围的角色
                    throw BusinessException.of(SystemErrorCode.USER_ASSIGN_ROLE_ESCALATION_FORBIDDEN);
                }
            } else if (roleScope == DataScopeType.ORG_AND_CHILD) {
                List<UUID> subtree = subtreeCache.computeIfAbsent(
                        cmd.orgId(), oid -> orgService.resolveOrgSubtreeIds(tenantId, oid));
                if (subtree == null || subtree.isEmpty() || !operatorAllowedOrgs.containsAll(subtree)) {
                    // 无权授予管理员角色或超出自身数据权限范围的角色
                    throw BusinessException.of(SystemErrorCode.USER_ASSIGN_ROLE_ESCALATION_FORBIDDEN);
                }
            } else if (roleScope == DataScopeType.CUSTOM) {
                Set<UUID> customOrgs = customRoleOrgMap.getOrDefault(role.getRoleCode(), Set.of());
                if (customOrgs.isEmpty() || !operatorAllowedOrgs.containsAll(customOrgs)) {
                    // 无权授予管理员角色或超出自身数据权限范围的角色
                    throw BusinessException.of(SystemErrorCode.USER_ASSIGN_ROLE_ESCALATION_FORBIDDEN);
                }
            }
        }
    }

    /**
     * 判断目标用户是否为管理员账号（内置 admin 用户名或持有任意 {@code is_admin = true} 角色）。
     *
     * @param targetUser        目标用户实体
     * @param targetAssignments 目标用户任职列表
     * @return 为管理员返回 {@code true}
     */
    private boolean isTargetAdminUser(SysUserEntity targetUser, List<SysUserAssignmentEntity> targetAssignments) {
        if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(targetUser.getUsername())) {
            return true;
        }
        if (targetAssignments == null || targetAssignments.isEmpty()) {
            return false;
        }
        Set<String> roleCodes = targetAssignments.stream()
                .map(SysUserAssignmentEntity::getRoleCode)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (roleCodes.stream().anyMatch(BuiltInRoleConstants.ROLE_ADMIN::equalsIgnoreCase)) {
            return true;
        }
        if (roleCodes.isEmpty()) {
            return false;
        }
        String tenantId = resolveCurrentTenantId();
        List<SysRoleEntity> roles = roleMapper.selectList(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, tenantId)
                        .in(SysRoleEntity::getRoleCode, roleCodes)
        );
        return roles.stream().anyMatch(r -> Boolean.TRUE.equals(r.getAdmin()));
    }

    /**
     * 批量解析自定义数据权限角色在当前租户下实际生效的启用组织 ID 集合。
     *
     * @param tenantId        租户 ID
     * @param customRoleCodes 自定义范围角色编码集合
     * @return 角色编码到有效启用组织 ID 集合的映射
     */
    private Map<String, Set<UUID>> resolveActiveCustomRoleOrgs(String tenantId, Set<String> customRoleCodes) {
        if (customRoleCodes == null || customRoleCodes.isEmpty()) {
            return Map.of();
        }
        if (roleOrgScopeMapper == null) {
            // 无权授予管理员角色或超出自身数据权限范围的角色
            throw BusinessException.of(SystemErrorCode.USER_ASSIGN_ROLE_ESCALATION_FORBIDDEN);
        }
        List<SysRoleOrgScopeEntity> scopes = roleOrgScopeMapper.selectList(
                new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                        .eq(SysRoleOrgScopeEntity::getTenantId, tenantId)
                        .in(SysRoleOrgScopeEntity::getRoleCode, customRoleCodes)
        );
        if (scopes == null || scopes.isEmpty()) {
            return Map.of();
        }
        Set<UUID> rawOrgIds = scopes.stream()
                .map(SysRoleOrgScopeEntity::getOrgId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<UUID> activeOrgIds = new HashSet<>();
        if (!rawOrgIds.isEmpty()) {
            for (SysOrgEntity org : orgMapper.selectBatchIds(rawOrgIds)) {
                if (org != null
                        && Objects.equals(tenantId, org.getTenantId())
                        && EnableStatus.isActive(org.getStatus())) {
                    activeOrgIds.add(org.getId());
                }
            }
        }
        Map<String, Set<UUID>> result = new HashMap<>();
        for (SysRoleOrgScopeEntity sc : scopes) {
            if (sc.getOrgId() != null && activeOrgIds.contains(sc.getOrgId())) {
                result.computeIfAbsent(sc.getRoleCode(), k -> new LinkedHashSet<>()).add(sc.getOrgId());
            }
        }
        return result;
    }
}
