package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.system.dto.UserPageQuery;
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
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemRoleService;
import com.cudx.cloud.system.service.SystemUserService;
import com.cudx.cloud.system.service.UserNameCacheService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 系统用户与多组织任职管理服务实现。
 */
@Service
public class SystemUserServiceImpl implements SystemUserService {

    private static final String DEFAULT_TENANT = TenantConstants.DEFAULT_TENANT;
    private static final int MIN_PASSWORD_LENGTH = 6;
    private static final int MAX_PAGE_SIZE = 100;

    private final SysUserMapper userMapper;
    private final SysUserAssignmentMapper userAssignmentMapper;
    private final SysOrgMapper orgMapper;
    private final SysRoleMapper roleMapper;
    private final UserNameCacheService userNameCacheService;
    private final SystemRoleService roleService;
    private final SystemOrgService orgService;
    private AuthScopeCacheService authScopeCacheService;
    private SysRoleOrgScopeMapper roleOrgScopeMapper;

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
        this.orgMapper = orgMapper;
        this.roleMapper = roleMapper;
        this.userNameCacheService = userNameCacheService;
        this.roleService = roleService;
        this.orgService = orgService;
    }

    /**
     * 可选注入动态权限快照缓存服务，用于在用户状态变更、任职变更或删除用户后精准推进单用户版本号。
     *
     * @param authScopeCacheService 动态权限快照缓存服务
     */
    @Autowired(required = false)
    public void setAuthScopeCacheService(AuthScopeCacheService authScopeCacheService) {
        this.authScopeCacheService = authScopeCacheService;
    }

    /**
     * 可选注入角色自定义组织范围数据访问接口，用于在委派 CUSTOM 角色时校验实际生效组织集合包含关系。
     *
     * @param roleOrgScopeMapper 角色自定义组织范围 Mapper
     */
    @Autowired(required = false)
    public void setRoleOrgScopeMapper(SysRoleOrgScopeMapper roleOrgScopeMapper) {
        this.roleOrgScopeMapper = roleOrgScopeMapper;
    }

    /**
     * 查询默认租户下的全量用户列表并组装关联角色与任职信息。
     *
     * @return 用户列表
     */
    @Override
    public List<UserItem> listUsers() {
        String tenantId = resolveCurrentTenantId();
        List<SysUserEntity> userEntities = userMapper.selectList(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, tenantId)
                        .orderByAsc(SysUserEntity::getCreatedAt)
        );
        return assembleUserItems(userEntities);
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
        String keyword = q.getKeyword();
        String status = q.getStatus();
        String roleCode = q.getRoleCode();
        UUID filterOrgId = q.getOrgId();
        int safePageNum = Math.max(1, q.getPageNum());
        int safePageSize = Math.min(MAX_PAGE_SIZE, Math.max(1, q.getPageSize()));

        Set<UUID> allowedUserIds = null;

        // 1. 施加当前激活组织的数据权限过滤（未认证上下文按 Fail-Closed 返回空页）
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            return PageResult.empty(safePageNum, safePageSize);
        }
        String tenantId = resolveCurrentTenantId();
        if (!ctx.canAccessAllOrgs()) {
            if (ctx.effectiveDataScope() == DataScopeType.SELF) {
                try {
                    allowedUserIds = Set.of(UUID.fromString(ctx.userId()));
                } catch (IllegalArgumentException ex) {
                    return PageResult.empty(safePageNum, safePageSize);
                }
            } else {
                Set<UUID> allowedOrgs = ctx.allowedOrgUuids();
                if (allowedOrgs.isEmpty()) {
                    return PageResult.empty(safePageNum, safePageSize);
                }
                Set<UUID> scopeUserIds = userAssignmentMapper.selectList(
                                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                                        .select(SysUserAssignmentEntity::getUserId)
                                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                                        .in(SysUserAssignmentEntity::getOrgId, allowedOrgs)
                        ).stream()
                        .map(SysUserAssignmentEntity::getUserId)
                        .collect(Collectors.toSet());
                if (scopeUserIds.isEmpty()) {
                    return PageResult.empty(safePageNum, safePageSize);
                }
                allowedUserIds = scopeUserIds;
            }
        }

        // 2. 按筛选组织（含子组织）缩小范围
        if (filterOrgId != null) {
            List<UUID> subtree = orgService.resolveOrgSubtreeIds(tenantId, filterOrgId);
            Set<UUID> orgUserIds = userAssignmentMapper.selectList(
                            new LambdaQueryWrapper<SysUserAssignmentEntity>()
                                    .select(SysUserAssignmentEntity::getUserId)
                                    .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                                    .in(SysUserAssignmentEntity::getOrgId, subtree)
                    ).stream()
                    .map(SysUserAssignmentEntity::getUserId)
                    .collect(Collectors.toSet());
            allowedUserIds = intersectUserIds(allowedUserIds, orgUserIds);
            if (allowedUserIds.isEmpty()) {
                return PageResult.empty(safePageNum, safePageSize);
            }
        }

        // 3. 按筛选角色缩小范围
        if (roleCode != null && !roleCode.isBlank()) {
            String normalizedRole = roleCode.trim().toUpperCase(Locale.ROOT);
            Set<UUID> roleUserIds = userAssignmentMapper.selectList(
                            new LambdaQueryWrapper<SysUserAssignmentEntity>()
                                    .select(SysUserAssignmentEntity::getUserId)
                                    .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                                    .eq(SysUserAssignmentEntity::getRoleCode, normalizedRole)
                    ).stream()
                    .map(SysUserAssignmentEntity::getUserId)
                    .collect(Collectors.toSet());
            allowedUserIds = intersectUserIds(allowedUserIds, roleUserIds);
            if (allowedUserIds.isEmpty()) {
                return PageResult.empty(safePageNum, safePageSize);
            }
        }

        LambdaQueryWrapper<SysUserEntity> wrapper = new LambdaQueryWrapper<SysUserEntity>()
                .eq(SysUserEntity::getTenantId, tenantId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w
                    .like(SysUserEntity::getUsername, kw)
                    .or()
                    .like(SysUserEntity::getNickname, kw)
                    .or()
                    .like(SysUserEntity::getEmail, kw)
            );
        }
        if (status != null && !status.isBlank()) {
            wrapper.eq(SysUserEntity::getStatus, status.trim().toUpperCase(Locale.ROOT));
        }
        if (allowedUserIds != null) {
            wrapper.in(SysUserEntity::getId, allowedUserIds);
        }
        wrapper.orderByDesc(SysUserEntity::getCreatedAt);

        Page<SysUserEntity> page = userMapper.selectPage(new Page<>(safePageNum, safePageSize), wrapper);
        List<UserItem> items = assembleUserItems(page.getRecords());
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
        String tenantId = resolveCurrentTenantId();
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

        String tenantId = resolveCurrentTenantId();
        OffsetDateTime now = OffsetDateTime.now();
        SysUserEntity entity = new SysUserEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setUsername(normalizedUsername);
        entity.setPasswordHash(PasswordHashUtil.hash(password));
        entity.setNickname(nickname.trim());
        entity.setEmail(email != null ? email.trim() : "");
        entity.setStatus(EnableStatus.ACTIVE.name());
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        userMapper.insert(entity);
        userNameCacheService.putUserName(entity.getId(), entity.getNickname());

        List<UserAssignmentItem> savedAssignments;
        if (cmd.assignments() != null && !cmd.assignments().isEmpty()) {
            savedAssignments = replaceUserAssignments(entity, cmd.assignments(), true);
        } else {
            List<String> roles = cmd.roleCodes() != null && !cmd.roleCodes().isEmpty()
                    ? cmd.roleCodes()
                    : List.of(BuiltInRoleConstants.ROLE_GUEST);
            UUID defaultOrgId = resolveDefaultOrgIdForAssignment();
            List<UserAssignmentCommand> fallback = roles.stream()
                    .map(rc -> new UserAssignmentCommand(defaultOrgId, rc, "", true))
                    .toList();
            savedAssignments = replaceUserAssignments(entity, fallback, true);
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
        String tenantId = resolveCurrentTenantId();
        SysUserEntity existing = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, tenantId)
                        .eq(SysUserEntity::getId, userId)
        );
        if (existing == null) {
            // 用户不存在
            throw BusinessException.of(SystemErrorCode.USER_NOT_FOUND);
        }
        assertCanManageUser(existing, requireAuthenticatedUser(), false);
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
            invalidateUserAuthScope(tenantId, userId);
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
        String tenantId = resolveCurrentTenantId();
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
                .orElseGet(this::resolveDefaultOrgIdForAssignment);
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
        String tenantId = resolveCurrentTenantId();
        SysUserEntity existing = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, tenantId)
                        .eq(SysUserEntity::getId, userId)
        );
        if (existing == null) {
            // 用户不存在
            throw BusinessException.of(SystemErrorCode.USER_NOT_FOUND);
        }
        return replaceUserAssignments(existing, assignments, false);
    }

    /**
     * 替换指定用户的组织任职关系：校验数据权限边界与角色防垂直提权，并在非全量组织权限下保护操作人无权触碰的其他组织任职。
     *
     * @param existing   目标用户实体
     * @param assignments 目标任职列表
     * @param newlyCreated 是否为新建用户初始化任职
     * @return 生效的任职展示项列表
     */
    private List<UserAssignmentItem> replaceUserAssignments(
            SysUserEntity existing,
            List<UserAssignmentCommand> assignments,
            boolean newlyCreated
    ) {
        UserContext ctx = requireAuthenticatedUser();
        String tenantId = resolveCurrentTenantId();
        UUID userId = existing.getId();
        List<SysUserAssignmentEntity> existingAssignments = newlyCreated
                ? List.of()
                : assertCanManageUser(existing, ctx, false);

        List<SysUserAssignmentEntity> preservedOutOfScope = new ArrayList<>();
        Set<UUID> manageableExistingOrgIds = new HashSet<>();
        if (!newlyCreated && !ctx.canAccessAllOrgs()) {
            for (SysUserAssignmentEntity row : existingAssignments) {
                if (canWriteOrg(row.getOrgId(), ctx)) {
                    manageableExistingOrgIds.add(row.getOrgId());
                } else {
                    preservedOutOfScope.add(row);
                }
            }
        }

        if (assignments == null || assignments.isEmpty()) {
            if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername())) {
                // 内置系统管理员账号必须至少保留一条 ADMIN 角色任职
                throw BusinessException.of(SystemErrorCode.USER_BUILTIN_ADMIN_ROLE_REQUIRED);
            }
            if (ctx.canAccessAllOrgs()) {
                userAssignmentMapper.delete(
                        new LambdaQueryWrapper<SysUserAssignmentEntity>()
                                .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                                .eq(SysUserAssignmentEntity::getUserId, userId)
                );
                clearLastActiveOrgIfNeeded(existing);
                if (!newlyCreated) {
                    invalidateUserAuthScope(tenantId, userId);
                }
                return List.of();
            }
            if (!manageableExistingOrgIds.isEmpty()) {
                userAssignmentMapper.delete(
                        new LambdaQueryWrapper<SysUserAssignmentEntity>()
                                .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                                .eq(SysUserAssignmentEntity::getUserId, userId)
                                .in(SysUserAssignmentEntity::getOrgId, manageableExistingOrgIds)
                );
            }
            if (existing.getLastActiveOrgId() != null
                    && preservedOutOfScope.stream().noneMatch(r -> existing.getLastActiveOrgId().equals(r.getOrgId()))) {
                clearLastActiveOrgIfNeeded(existing);
            }
            if (!newlyCreated) {
                invalidateUserAuthScope(tenantId, userId);
            }
            return List.of();
        }

        // 规范化与去重 (orgId, roleCode)，同时强制校验可写组织边界与防越权委派
        Map<String, UserAssignmentCommand> dedup = new LinkedHashMap<>();
        UUID primaryOrgId = null;
        boolean hasAdminRole = preservedOutOfScope.stream()
                .anyMatch(r -> BuiltInRoleConstants.ROLE_ADMIN.equalsIgnoreCase(r.getRoleCode()));
        for (UserAssignmentCommand item : assignments) {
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
            dedup.putIfAbsent(key, new UserAssignmentCommand(
                    item.orgId(),
                    roleCode,
                    item.positionTitle() != null ? item.positionTitle().trim() : "",
                    item.primary()
            ));
        }
        assertCanAssignRoles(dedup.values(), ctx);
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

        OffsetDateTime now = OffsetDateTime.now();
        List<SysUserAssignmentEntity> inserted = new ArrayList<>();
        boolean preservedHasPrimary = preservedOutOfScope.stream().anyMatch(r -> Boolean.TRUE.equals(r.getPrimary()));
        for (UserAssignmentCommand cmd : dedup.values()) {
            SysUserAssignmentEntity row = new SysUserAssignmentEntity();
            row.setId(UuidV7Util.nextId());
            row.setTenantId(tenantId);
            row.setUserId(userId);
            row.setOrgId(cmd.orgId());
            row.setRoleCode(cmd.roleCode());
            row.setPositionTitle(cmd.positionTitle());
            row.setPrimary(!preservedHasPrimary && primaryOrgId.equals(cmd.orgId()));
            row.setStatus(EnableStatus.ACTIVE.name());
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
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
        String tenantId = resolveCurrentTenantId();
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
        assertCanManageUser(existing, requireAuthenticatedUser(), true);
        userAssignmentMapper.delete(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                        .eq(SysUserAssignmentEntity::getUserId, userId)
        );
        userMapper.deleteById(userId);
        userNameCacheService.evictUserName(userId);
        invalidateUserAuthScope(tenantId, userId);
    }

    private void invalidateUserAuthScope(String tenantId, UUID userId) {
        if (authScopeCacheService != null) {
            authScopeCacheService.invalidateUser(tenantId, userId);
        }
    }

    /**
     * 批量查询用户实体对应的多组织任职并组装为 {@link UserItem} 列表。
     *
     * @param userEntities 用户实体列表
     * @return 组装后的用户展示项列表
     */
    private List<UserItem> assembleUserItems(List<SysUserEntity> userEntities) {
        if (userEntities == null || userEntities.isEmpty()) {
            return List.of();
        }
        String tenantId = resolveCurrentTenantId();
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
                    .filter(row -> canWriteOrg(row.getOrgId(), ctx))
                    .toList();
        }
        Map<UUID, List<UserAssignmentItem>> assignmentMap = buildAssignmentItemMap(assignmentRows);

        List<UserItem> result = new ArrayList<>(userEntities.size());
        for (SysUserEntity u : userEntities) {
            List<UserAssignmentItem> items = assignmentMap.getOrDefault(u.getId(), List.of());
            List<String> roleCodes = items.stream()
                    .map(UserAssignmentItem::roleCode)
                    .distinct()
                    .toList();
            result.add(new UserItem(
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
     * 批量补齐组织名称与角色名称，按用户 ID 分组构造任职展示项映射。
     *
     * @param rows 任职实体列表
     * @return 按用户 ID 分组的任职展示项映射
     */
    private Map<UUID, List<UserAssignmentItem>> buildAssignmentItemMap(List<SysUserAssignmentEntity> rows) {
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
            String tenantId = resolveCurrentTenantId();
            List<SysRoleEntity> roleEntities = roleMapper.selectList(
                    new LambdaQueryWrapper<SysRoleEntity>()
                            .eq(SysRoleEntity::getTenantId, tenantId)
                            .in(SysRoleEntity::getRoleCode, roleCodes)
            );
            for (SysRoleEntity r : roleEntities) {
                roleNameMap.put(r.getRoleCode(), r.getRoleName());
            }
        }
        Map<UUID, List<UserAssignmentItem>> map = new HashMap<>();
        for (SysUserAssignmentEntity a : rows) {
            SysOrgEntity org = orgMap.get(a.getOrgId());
            map.computeIfAbsent(a.getUserId(), k -> new ArrayList<>()).add(new UserAssignmentItem(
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
     * 对已有用户 ID 集合与新筛选集合求交集。
     *
     * @param existing 已有候选集（为空表示尚未收缩）
     * @param incoming 新增筛选集
     * @return 交集结果
     */
    private Set<UUID> intersectUserIds(Set<UUID> existing, Set<UUID> incoming) {
        if (existing == null) {
            return incoming;
        }
        Set<UUID> result = new HashSet<>(existing);
        result.retainAll(incoming);
        return result;
    }

    /**
     * 解析默认挂载的组织 ID（优先当前操作人激活组织，其次首个根组织）。
     *
     * @return 默认组织 ID
     */
    private UUID resolveDefaultOrgIdForAssignment() {
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.activeOrgUuid() != null) {
            return ctx.activeOrgUuid();
        }
        String tenantId = resolveCurrentTenantId();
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
     * 校验组织机构是否存在。
     *
     * @param orgId 组织主键 ID
     */
    private void ensureOrgExists(UUID orgId) {
        String tenantId = resolveCurrentTenantId();
        SysOrgEntity org = orgMapper.selectById(orgId);
        if (org == null || (org.getTenantId() != null && !tenantId.equals(org.getTenantId()))) {
            // 组织机构不存在: {0}
            throw BusinessException.of(SystemErrorCode.USER_ORG_NOT_FOUND, orgId);
        }
    }

    /**
     * 解析当前请求上下文中的租户标识（未透传时回退默认租户）。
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
     * 校验当前操作人是否有权管理目标用户（防跨组织横向越权、防非管理员操作管理员账号、防误删跨组织共享账号）。
     *
     * @param targetUser     目标用户实体
     * @param ctx            当前操作人上下文
     * @param requireFullOwn 是否要求目标用户全部任职均处于操作人权限范围内（删除账号时为 {@code true}）
     * @return 目标用户既有任职列表
     */
    private List<SysUserAssignmentEntity> assertCanManageUser(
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
     * 校验当前操作人是否有权授予目标任职中的角色集合（基于目标组织与角色的实际生效组织集合校验子集包含关系，防横向/垂直提权）。
     *
     * @param targetAssignments 目标任职命令集合
     * @param ctx               当前操作人上下文
     */
    private void assertCanAssignRoles(Collection<UserAssignmentCommand> targetAssignments, UserContext ctx) {
        if (ctx.admin() || targetAssignments == null || targetAssignments.isEmpty()) {
            return;
        }
        Set<String> targetRoleCodes = targetAssignments.stream()
                .map(UserAssignmentCommand::roleCode)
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

        for (UserAssignmentCommand cmd : targetAssignments) {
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

    /**
     * 判断指定组织 ID 是否处于当前操作人的可写组织范围内。
     *
     * @param orgId 目标组织 ID
     * @param ctx   当前操作人上下文
     * @return 允许操作返回 {@code true}
     */
    private boolean canWriteOrg(UUID orgId, UserContext ctx) {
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
