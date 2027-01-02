package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.system.dto.UserPageQuery;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import com.cudx.cloud.system.security.PasswordHashUtil;
import com.cudx.cloud.system.service.AuthScopeCacheService;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemRoleService;
import com.cudx.cloud.system.service.SystemUserService;
import com.cudx.cloud.system.service.UserNameCacheService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 系统用户与多组织任职管理服务实现。
 * <p>
 * 负责对外提供用户查询、创建、编辑、删除与角色/任职维护事务入口，
 * 将数据权限与防提权守卫委托给 {@link SystemUserScopeGuard}，
 * 将多组织任职替换与视图组装委托给 {@link SystemUserAssignmentSupport}。
 */
@Service
public class SystemUserServiceImpl implements SystemUserService {

    private static final String DEFAULT_TENANT = TenantConstants.DEFAULT_TENANT;
    private static final int MIN_PASSWORD_LENGTH = 6;
    private static final int MAX_PAGE_SIZE = 100;

    private final SysUserMapper userMapper;
    private final SysUserAssignmentMapper userAssignmentMapper;
    private final UserNameCacheService userNameCacheService;
    private final SystemRoleService roleService;
    private final SystemOrgService orgService;
    private final SystemUserScopeGuard scopeGuard;
    private final SystemUserAssignmentSupport assignmentSupport;

    /**
     * 构造方法，注入用户、任职、组织、角色数据访问组件与关联领域服务。
     *
     * @param userMapper           用户数据访问接口
     * @param userAssignmentMapper 用户多组织任职访问接口
     * @param orgMapper            组织机构访问接口
     * @param roleMapper           角色数据访问接口
     * @param userNameCacheService 用户名称缓存服务
     * @param roleService          角色管理服务
     * @param orgService           组织机构管理服务
     */
    public SystemUserServiceImpl(
            SysUserMapper userMapper,
            SysUserAssignmentMapper userAssignmentMapper,
            SysOrgMapper orgMapper,
            SysRoleMapper roleMapper,
            UserNameCacheService userNameCacheService,
            SystemRoleService roleService,
            SystemOrgService orgService
    ) {
        this.userMapper = userMapper;
        this.userAssignmentMapper = userAssignmentMapper;
        this.userNameCacheService = userNameCacheService;
        this.roleService = roleService;
        this.orgService = orgService;
        this.scopeGuard = new SystemUserScopeGuard(userAssignmentMapper, orgMapper, roleMapper, orgService);
        this.assignmentSupport = new SystemUserAssignmentSupport(new SystemUserAssignmentSupport.Dependencies(
                userMapper, userAssignmentMapper, orgMapper, roleMapper, roleService, this.scopeGuard));
    }

    /**
     * 可选注入动态权限快照缓存服务，用于在用户状态变更、任职变更或删除用户后精准推进单用户版本号。
     *
     * @param authScopeCacheService 动态权限快照缓存服务
     */
    @Autowired(required = false)
    public void setAuthScopeCacheService(AuthScopeCacheService authScopeCacheService) {
        this.assignmentSupport.setAuthScopeCacheService(authScopeCacheService);
    }

    /**
     * 可选注入角色自定义组织范围数据访问接口，用于在委派 CUSTOM 角色时校验实际生效组织集合包含关系。
     *
     * @param roleOrgScopeMapper 角色自定义组织范围 Mapper
     */
    @Autowired(required = false)
    public void setRoleOrgScopeMapper(SysRoleOrgScopeMapper roleOrgScopeMapper) {
        this.scopeGuard.setRoleOrgScopeMapper(roleOrgScopeMapper);
    }

    /**
     * 查询默认租户下的全量用户列表并组装关联角色与任职信息。
     *
     * @return 用户列表
     */
    @Override
    public List<UserItem> listUsers() {
        String tenantId = scopeGuard.resolveCurrentTenantId();
        List<SysUserEntity> userEntities = userMapper.selectList(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, tenantId)
                        .orderByAsc(SysUserEntity::getCreatedAt)
        );
        return assignmentSupport.assembleUserItems(userEntities);
    }

    /**
     * 按关键字、状态、角色与组织筛选条件分页查询用户列表（受当前激活组织数据权限约束）。
     *
     * @param query 分页与筛选参数
     * @return 用户分页结果
     */
    @Override
    public PageResult<UserItem> pageUsers(UserPageQuery query) {
        UserPageQuery q = query != null ? query : new UserPageQuery();
        int safePageNum = Math.max(1, q.getPageNum());
        int safePageSize = Math.min(MAX_PAGE_SIZE, Math.max(1, q.getPageSize()));

        // 1. 施加当前激活组织的数据权限过滤（未认证上下文按 Fail-Closed 返回空页）
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            return PageResult.empty(safePageNum, safePageSize);
        }
        String tenantId = scopeGuard.resolveCurrentTenantId();
        Set<UUID> allowedUserIds = resolveScopedUserIds(ctx, tenantId, q.getRoleCode(), q.getOrgId());
        if (allowedUserIds != null && allowedUserIds.isEmpty()) {
            return PageResult.empty(safePageNum, safePageSize);
        }

        LambdaQueryWrapper<SysUserEntity> wrapper = new LambdaQueryWrapper<SysUserEntity>()
                .eq(SysUserEntity::getTenantId, tenantId);
        if (q.getKeyword() != null && !q.getKeyword().isBlank()) {
            String kw = q.getKeyword().trim();
            wrapper.and(w -> w
                    .like(SysUserEntity::getUsername, kw)
                    .or()
                    .like(SysUserEntity::getNickname, kw)
                    .or()
                    .like(SysUserEntity::getEmail, kw)
            );
        }
        if (q.getStatus() != null && !q.getStatus().isBlank()) {
            wrapper.eq(SysUserEntity::getStatus, q.getStatus().trim().toUpperCase(Locale.ROOT));
        }
        if (allowedUserIds != null) {
            wrapper.in(SysUserEntity::getId, allowedUserIds);
        }
        wrapper.orderByDesc(SysUserEntity::getCreatedAt);

        Page<SysUserEntity> page = userMapper.selectPage(new Page<>(safePageNum, safePageSize), wrapper);
        List<UserItem> items = assignmentSupport.assembleUserItems(page.getRecords());
        return PageResult.of(items, page.getTotal(), page.getCurrent(), page.getSize());
    }

    /**
     * 查询指定租户下全部启用状态用户的 ID 字符串列表（供内部微服务全员通知展开使用）。
     *
     * @param tenantId 租户 ID（为空时默认使用 default）
     * @return 启用状态用户 ID 列表
     */
    @Override
    public List<String> listActiveUserIds(String tenantId) {
        String effectiveTenant = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : DEFAULT_TENANT;
        return userMapper.selectList(
                        new LambdaQueryWrapper<SysUserEntity>()
                                .select(SysUserEntity::getId)
                                .eq(SysUserEntity::getTenantId, effectiveTenant)
                                .eq(SysUserEntity::getStatus, EnableStatus.ACTIVE.name())
                ).stream()
                .map(SysUserEntity::getId)
                .filter(Objects::nonNull)
                .map(UUID::toString)
                .distinct()
                .toList();
    }

    /**
     * 查询脱敏用户下拉选项，优先支持按 ID 集合精确回显或按状态与关键字模糊检索。
     *
     * @param keyword 模糊检索关键字
     * @param ids     指定回显的用户 ID 集合
     * @param status  账号状态筛选条件
     * @param limit   返回条数上限（自动限制在 1~100）
     * @return 脱敏用户下拉选项列表
     */
    @Override
    public List<UserOption> listUserOptions(String keyword, List<UUID> ids, String status, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), MAX_PAGE_SIZE);
        String tenantId = scopeGuard.resolveCurrentTenantId();
        LambdaQueryWrapper<SysUserEntity> wrapper = new LambdaQueryWrapper<SysUserEntity>()
                .select(SysUserEntity::getId, SysUserEntity::getUsername, SysUserEntity::getNickname, SysUserEntity::getStatus)
                .eq(SysUserEntity::getTenantId, tenantId);

        if (ids != null && !ids.isEmpty()) {
            wrapper.in(SysUserEntity::getId, ids);
        } else {
            if (status != null && !status.isBlank()) {
                wrapper.eq(SysUserEntity::getStatus, status.trim().toUpperCase(Locale.ROOT));
            }
            if (keyword != null && !keyword.isBlank()) {
                String kw = keyword.trim();
                wrapper.and(w -> w.like(SysUserEntity::getNickname, kw)
                        .or().like(SysUserEntity::getUsername, kw)
                        .or().like(SysUserEntity::getEmail, kw));
            }
        }
        wrapper.orderByAsc(SysUserEntity::getNickname).orderByAsc(SysUserEntity::getUsername);
        Page<SysUserEntity> page = userMapper.selectPage(new Page<>(1, safeLimit, false), wrapper);
        return page.getRecords().stream()
                .map(u -> new UserOption(u.getId(), u.getUsername(), u.getNickname(), u.getStatus()))
                .toList();
    }

    /**
     * 校验参数并创建系统用户，同时绑定初始组织任职、刷新名称缓存并上报审计日志。
     *
     * @param cmd 新增用户命令
     * @return 新创建的用户展示项
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新增用户")
    public UserItem createUser(CreateUserCommand cmd) {
        String username = cmd.username();
        String password = cmd.password();
        String nickname = cmd.nickname();
        String email = cmd.email();
        if (username == null || !username.trim().matches("^[a-zA-Z0-9._-]{3,64}$")) {
            // 用户名仅支持 3-64 位字母、数字、点、下划线或短横线
            throw BusinessException.of(SystemErrorCode.USER_USERNAME_INVALID);
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            // 初始密码长度不能少于 6 位
            throw BusinessException.of(SystemErrorCode.USER_INIT_PASSWORD_TOO_SHORT);
        }
        if (nickname == null || nickname.isBlank()) {
            // 用户昵称不能为空
            throw BusinessException.of(SystemErrorCode.USER_NICKNAME_REQUIRED);
        }
        String normalizedUsername = username.trim().toLowerCase(Locale.ROOT);
        Long dup = userMapper.selectCount(
                new LambdaQueryWrapper<SysUserEntity>().eq(SysUserEntity::getUsername, normalizedUsername)
        );
        if (dup != null && dup > 0) {
            // 用户名已存在: {0}
            throw BusinessException.of(SystemErrorCode.USER_USERNAME_EXISTS, normalizedUsername);
        }

        String tenantId = scopeGuard.resolveCurrentTenantId();
        OffsetDateTime now = OffsetDateTime.now();
        SysUserEntity entity = new SysUserEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setUsername(normalizedUsername);
        entity.setPasswordHash(PasswordHashUtil.hash(password));
        entity.setNickname(nickname.trim());
        entity.setEmail(email != null ? email.trim() : "");
        entity.setStatus(EnableStatus.ACTIVE.name());
        userMapper.insert(entity);
        userNameCacheService.putUserName(entity.getId(), entity.getNickname());

        List<UserAssignmentItem> savedAssignments;
        if (cmd.assignments() != null && !cmd.assignments().isEmpty()) {
            savedAssignments = assignmentSupport.replaceUserAssignments(entity, cmd.assignments(), true);
        } else {
            List<String> roles = cmd.roleCodes() != null && !cmd.roleCodes().isEmpty()
                    ? cmd.roleCodes()
                    : List.of(BuiltInRoleConstants.ROLE_GUEST);
            UUID defaultOrgId = assignmentSupport.resolveDefaultOrgIdForAssignment();
            List<UserAssignmentCommand> fallback = roles.stream()
                    .map(rc -> new UserAssignmentCommand(defaultOrgId, rc, "", true))
                    .toList();
            savedAssignments = assignmentSupport.replaceUserAssignments(entity, fallback, true);
        }

        List<String> assignedRoles = savedAssignments.stream().map(UserAssignmentItem::roleCode).distinct().toList();
        return new UserItem(
                entity.getId(),
                normalizedUsername,
                entity.getNickname(),
                entity.getEmail(),
                EnableStatus.ACTIVE.name(),
                assignedRoles,
                savedAssignments,
                now.toString()
        );
    }

    /**
     * 更新用户昵称、邮箱、账号状态或重置密码，并同步名称缓存与审计日志。
     *
     * @param userId 用户 ID
     * @param cmd    更新用户命令
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "编辑用户信息", snapshot = true)
    public void updateUser(UUID userId, UpdateUserCommand cmd) {
        String nickname = cmd.nickname();
        String email = cmd.email();
        String status = cmd.status();
        String newPassword = cmd.newPassword();
        String tenantId = scopeGuard.resolveCurrentTenantId();
        SysUserEntity existing = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, tenantId)
                        .eq(SysUserEntity::getId, userId)
        );
        if (existing == null) {
            // 用户不存在
            throw BusinessException.of(SystemErrorCode.USER_NOT_FOUND);
        }
        scopeGuard.assertCanManageUser(existing, scopeGuard.requireAuthenticatedUser(), false);
        EnableStatus effectiveStatus = EnableStatus.parseOrDefault(status);
        if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername())
                && effectiveStatus != EnableStatus.ACTIVE) {
            // 内置系统管理员账号不可禁用
            throw BusinessException.of(SystemErrorCode.USER_BUILTIN_ADMIN_DISABLE_FORBIDDEN);
        }

        LambdaUpdateWrapper<SysUserEntity> wrapper = new LambdaUpdateWrapper<SysUserEntity>()
                .eq(SysUserEntity::getTenantId, tenantId)
                .eq(SysUserEntity::getId, userId)
                .set(SysUserEntity::getEmail, email != null ? email.trim() : "")
                .set(SysUserEntity::getStatus, effectiveStatus.name())
                .set(SysUserEntity::getUpdatedAt, OffsetDateTime.now());
        if (nickname != null && !nickname.isBlank()) {
            wrapper.set(SysUserEntity::getNickname, nickname.trim());
        }
        if (newPassword != null && !newPassword.isBlank()) {
            if (newPassword.length() < MIN_PASSWORD_LENGTH) {
                // 重置密码长度不能少于 6 位
                throw BusinessException.of(SystemErrorCode.USER_RESET_PASSWORD_TOO_SHORT);
            }
            wrapper.set(SysUserEntity::getPasswordHash, PasswordHashUtil.hash(newPassword));
        }
        userMapper.update(wrapper);
        if (!Objects.equals(existing.getStatus(), effectiveStatus.name())) {
            assignmentSupport.invalidateUserAuthScope(tenantId, userId);
        }
        if (nickname != null && !nickname.isBlank()) {
            userNameCacheService.putUserName(userId, nickname.trim());
        }
    }

    /**
     * 兼容旧接口：全量替换指定用户在默认组织下的角色绑定。
     *
     * @param userId    用户 ID
     * @param roleCodes 目标角色编码列表
     * @return 规范化后生效的角色编码列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<String> updateUserRoles(UUID userId, List<String> roleCodes) {
        String tenantId = scopeGuard.resolveCurrentTenantId();
        List<SysUserAssignmentEntity> existing = userAssignmentMapper.selectList(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                        .eq(SysUserAssignmentEntity::getUserId, userId)
                        .orderByDesc(SysUserAssignmentEntity::getPrimary)
                        .orderByAsc(SysUserAssignmentEntity::getCreatedAt)
        );
        UUID targetOrgId = existing.stream()
                .map(SysUserAssignmentEntity::getOrgId)
                .findFirst()
                .orElseGet(assignmentSupport::resolveDefaultOrgIdForAssignment);
        List<String> normalized = roleService.normalizeRoles(roleCodes);
        List<UserAssignmentCommand> cmds = normalized.stream()
                .map(rc -> new UserAssignmentCommand(targetOrgId, rc, "", true))
                .toList();
        return updateUserAssignments(userId, cmds).stream()
                .map(UserAssignmentItem::roleCode)
                .distinct()
                .toList();
    }

    /**
     * 全量替换指定用户的多组织任职关系（用户-组织-角色三元模型）。
     *
     * @param userId      用户 ID
     * @param assignments 目标任职列表
     * @return 生效的任职展示项列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<UserAssignmentItem> updateUserAssignments(UUID userId, List<UserAssignmentCommand> assignments) {
        String tenantId = scopeGuard.resolveCurrentTenantId();
        SysUserEntity existing = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, tenantId)
                        .eq(SysUserEntity::getId, userId)
        );
        if (existing == null) {
            // 用户不存在
            throw BusinessException.of(SystemErrorCode.USER_NOT_FOUND);
        }
        return assignmentSupport.replaceUserAssignments(existing, assignments, false);
    }

    /**
     * 删除指定用户及其任职绑定并清理名称缓存（禁止删除当前登录账号和内置管理员账号）。
     *
     * @param userId         待删除用户 ID
     * @param operatorUserId 当前操作人用户 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteUser(UUID userId, String operatorUserId) {
        if (operatorUserId != null && operatorUserId.equalsIgnoreCase(userId.toString())) {
            // 不能删除当前登录账号
            throw BusinessException.of(SystemErrorCode.USER_SELF_DELETE_FORBIDDEN);
        }
        String tenantId = scopeGuard.resolveCurrentTenantId();
        SysUserEntity existing = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, tenantId)
                        .eq(SysUserEntity::getId, userId)
        );
        if (existing == null) {
            return;
        }
        if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername())) {
            // 内置系统管理员账号不可删除
            throw BusinessException.of(SystemErrorCode.USER_BUILTIN_ADMIN_DELETE_FORBIDDEN);
        }
        scopeGuard.assertCanManageUser(existing, scopeGuard.requireAuthenticatedUser(), true);
        userAssignmentMapper.delete(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                        .eq(SysUserAssignmentEntity::getUserId, userId)
        );
        userMapper.deleteById(userId);
        userNameCacheService.evictUserName(userId);
        assignmentSupport.invalidateUserAuthScope(tenantId, userId);
    }

    /**
     * 根据当前操作人数据权限、筛选组织（含子组织）与角色条件解析允许返回的用户 ID 集合。
     * <p>
     * 返回 {@code null} 表示无需按用户 ID 集合收窄（全量可见）；返回空集合表示结果必为空页。
     *
     * @param ctx         当前用户上下文
     * @param tenantId    租户 ID
     * @param roleCode    角色筛选条件
     * @param filterOrgId 组织筛选条件
     * @return 允许查询的用户 ID 集合，无需收窄时返回 {@code null}
     */
    private Set<UUID> resolveScopedUserIds(UserContext ctx, String tenantId, String roleCode, UUID filterOrgId) {
        UUID selfOnlyUserId = null;
        Set<UUID> effectiveOrgIds = null;
        String normalizedRole = (roleCode != null && !roleCode.isBlank())
                ? roleCode.trim().toUpperCase(Locale.ROOT)
                : null;

        if (!ctx.canAccessAllOrgs()) {
            if (ctx.effectiveDataScope() == DataScopeType.SELF) {
                try {
                    selfOnlyUserId = UUID.fromString(ctx.userId());
                } catch (IllegalArgumentException ex) {
                    return Set.of();
                }
                UUID activeOrg = ctx.activeOrgUuid();
                if (activeOrg != null) {
                    effectiveOrgIds = new LinkedHashSet<>(Set.of(activeOrg));
                } else if (filterOrgId != null || normalizedRole != null) {
                    // SELF 无激活组织时没有任何可见任职，按组织或角色筛选必须返回空页
                    return Set.of();
                }
            } else {
                Set<UUID> allowedOrgs = ctx.allowedOrgUuids();
                if (allowedOrgs.isEmpty()) {
                    return Set.of();
                }
                effectiveOrgIds = new LinkedHashSet<>(allowedOrgs);
            }
        }

        // 将筛选组织（含子组织）与可见组织集合求交集，确保仅在可见组织内筛选
        if (filterOrgId != null) {
            List<UUID> subtree = orgService.resolveOrgSubtreeIds(tenantId, filterOrgId);
            if (subtree == null || subtree.isEmpty()) {
                return Set.of();
            }
            if (effectiveOrgIds == null) {
                effectiveOrgIds = new LinkedHashSet<>(subtree);
            } else {
                effectiveOrgIds.retainAll(subtree);
                if (effectiveOrgIds.isEmpty()) {
                    return Set.of();
                }
            }
        }

        // 按单条可见任职同时匹配组织范围与角色条件，避免跨任职按 userId 求交集导致角色侧信道泄漏
        if (effectiveOrgIds != null || normalizedRole != null) {
            LambdaQueryWrapper<SysUserAssignmentEntity> assignWrapper = new LambdaQueryWrapper<SysUserAssignmentEntity>()
                    .select(SysUserAssignmentEntity::getUserId)
                    .eq(SysUserAssignmentEntity::getTenantId, tenantId);
            if (selfOnlyUserId != null) {
                assignWrapper.eq(SysUserAssignmentEntity::getUserId, selfOnlyUserId);
            }
            if (effectiveOrgIds != null) {
                assignWrapper.in(SysUserAssignmentEntity::getOrgId, effectiveOrgIds);
            }
            if (normalizedRole != null) {
                assignWrapper.eq(SysUserAssignmentEntity::getRoleCode, normalizedRole);
            }
            return userAssignmentMapper.selectList(assignWrapper).stream()
                    .map(SysUserAssignmentEntity::getUserId)
                    .collect(Collectors.toSet());
        }
        return selfOnlyUserId != null ? Set.of(selfOnlyUserId) : null;
    }
}
