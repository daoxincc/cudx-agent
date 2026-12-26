package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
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
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import com.cudx.cloud.system.security.PasswordHashUtil;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemRoleService;
import com.cudx.cloud.system.service.SystemUserService;
import com.cudx.cloud.system.service.UserNameCacheService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
     * 查询默认租户下的全量用户列表并组装关联角色与任职信息。
     *
     * @return 用户列表
     */
    @Override
    public List<UserItem> listUsers() {
        List<SysUserEntity> userEntities = userMapper.selectList(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, DEFAULT_TENANT)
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

        // 1. 施加当前激活组织的数据权限过滤
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.isAuthenticated() && !ctx.canAccessAllOrgs()) {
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
                                        .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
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
            List<UUID> subtree = orgService.resolveOrgSubtreeIds(DEFAULT_TENANT, filterOrgId);
            Set<UUID> orgUserIds = userAssignmentMapper.selectList(
                            new LambdaQueryWrapper<SysUserAssignmentEntity>()
                                    .select(SysUserAssignmentEntity::getUserId)
                                    .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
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
                                    .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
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
                .eq(SysUserEntity::getTenantId, DEFAULT_TENANT);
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
        LambdaQueryWrapper<SysUserEntity> wrapper = new LambdaQueryWrapper<SysUserEntity>()
                .select(SysUserEntity::getId, SysUserEntity::getUsername, SysUserEntity::getNickname, SysUserEntity::getStatus)
                .eq(SysUserEntity::getTenantId, DEFAULT_TENANT);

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

        OffsetDateTime now = OffsetDateTime.now();
        SysUserEntity entity = new SysUserEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(DEFAULT_TENANT);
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
            savedAssignments = updateUserAssignments(entity.getId(), cmd.assignments());
        } else {
            List<String> roles = cmd.roleCodes() != null && !cmd.roleCodes().isEmpty()
                    ? cmd.roleCodes()
                    : List.of(BuiltInRoleConstants.ROLE_GUEST);
            UUID defaultOrgId = resolveDefaultOrgIdForAssignment();
            List<UserAssignmentCommand> fallback = roles.stream()
                    .map(rc -> new UserAssignmentCommand(defaultOrgId, rc, "", true))
                    .toList();
            savedAssignments = updateUserAssignments(entity.getId(), fallback);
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
        SysUserEntity existing = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserEntity::getId, userId)
        );
        if (existing == null) {
            // 用户不存在
            throw BusinessException.of(SystemErrorCode.USER_NOT_FOUND);
        }
        EnableStatus effectiveStatus = EnableStatus.parseOrDefault(status);
        if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername())
                && effectiveStatus != EnableStatus.ACTIVE) {
            // 内置系统管理员账号不可禁用
            throw BusinessException.of(SystemErrorCode.USER_BUILTIN_ADMIN_DISABLE_FORBIDDEN);
        }

        LambdaUpdateWrapper<SysUserEntity> wrapper = new LambdaUpdateWrapper<SysUserEntity>()
                .eq(SysUserEntity::getTenantId, DEFAULT_TENANT)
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
        List<SysUserAssignmentEntity> existing = userAssignmentMapper.selectList(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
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
        SysUserEntity existing = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserEntity::getId, userId)
        );
        if (existing == null) {
            // 用户不存在
            throw BusinessException.of(SystemErrorCode.USER_NOT_FOUND);
        }
        if (assignments == null || assignments.isEmpty()) {
            if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername())) {
                // 内置系统管理员账号必须至少保留一条 ADMIN 角色任职
                throw BusinessException.of(SystemErrorCode.USER_BUILTIN_ADMIN_ROLE_REQUIRED);
            }
            userAssignmentMapper.delete(
                    new LambdaQueryWrapper<SysUserAssignmentEntity>()
                            .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
                            .eq(SysUserAssignmentEntity::getUserId, userId)
            );
            clearLastActiveOrgIfNeeded(existing);
            return List.of();
        }

        // 规范化与去重 (orgId, roleCode)
        Map<String, UserAssignmentCommand> dedup = new LinkedHashMap<>();
        UUID primaryOrgId = null;
        boolean hasAdminRole = false;
        for (UserAssignmentCommand item : assignments) {
            if (item == null || item.orgId() == null) {
                // 任职组织不能为空
                throw BusinessException.of(SystemErrorCode.USER_ASSIGNMENT_ORG_REQUIRED);
            }
            String roleCode = roleService.normalizeRoleCode(item.roleCode());
            roleService.ensureRoleExists(roleCode);
            ensureOrgExists(item.orgId());
            DataScopeValidator.resolveWritableOrgId(item.orgId());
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
        if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername()) && !hasAdminRole) {
            // 内置系统管理员账号必须至少保留一条 ADMIN 角色任职
            throw BusinessException.of(SystemErrorCode.USER_BUILTIN_ADMIN_ROLE_REQUIRED);
        }
        if (primaryOrgId == null) {
            primaryOrgId = dedup.values().iterator().next().orgId();
        }

        userAssignmentMapper.delete(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserAssignmentEntity::getUserId, userId)
        );

        OffsetDateTime now = OffsetDateTime.now();
        List<SysUserAssignmentEntity> inserted = new ArrayList<>();
        for (UserAssignmentCommand cmd : dedup.values()) {
            SysUserAssignmentEntity row = new SysUserAssignmentEntity();
            row.setId(UuidV7Util.nextId());
            row.setTenantId(DEFAULT_TENANT);
            row.setUserId(userId);
            row.setOrgId(cmd.orgId());
            row.setRoleCode(cmd.roleCode());
            row.setPositionTitle(cmd.positionTitle());
            row.setPrimary(primaryOrgId.equals(cmd.orgId()));
            row.setStatus(EnableStatus.ACTIVE.name());
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            userAssignmentMapper.insert(row);
            inserted.add(row);
        }
        // 若管理员撤除了用户上次激活的组织，清理 last_active_org_id，下次登录自动降级为首个有效组织
        if (existing.getLastActiveOrgId() != null) {
            boolean stillAssigned = inserted.stream()
                    .anyMatch(row -> existing.getLastActiveOrgId().equals(row.getOrgId()));
            if (!stillAssigned) {
                clearLastActiveOrgIfNeeded(existing);
            }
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
        SysUserEntity existing = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserEntity::getId, userId)
        );
        if (existing == null) {
            return;
        }
        if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername())) {
            // 内置系统管理员账号不可删除
            throw BusinessException.of(SystemErrorCode.USER_BUILTIN_ADMIN_DELETE_FORBIDDEN);
        }
        userAssignmentMapper.delete(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserAssignmentEntity::getUserId, userId)
        );
        userMapper.deleteById(userId);
        userNameCacheService.evictUserName(userId);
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
        List<UUID> userIds = userEntities.stream().map(SysUserEntity::getId).toList();
        List<SysUserAssignmentEntity> assignmentRows = userAssignmentMapper.selectList(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
                        .in(SysUserAssignmentEntity::getUserId, userIds)
                        .orderByDesc(SysUserAssignmentEntity::getPrimary)
                        .orderByAsc(SysUserAssignmentEntity::getCreatedAt)
        );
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
            List<SysRoleEntity> roleEntities = roleMapper.selectList(
                    new LambdaQueryWrapper<SysRoleEntity>()
                            .eq(SysRoleEntity::getTenantId, DEFAULT_TENANT)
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
        List<SysOrgEntity> rootOrgs = orgMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<SysOrgEntity>()
                        .eq(SysOrgEntity::getTenantId, DEFAULT_TENANT)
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
        SysOrgEntity org = orgMapper.selectById(orgId);
        if (org == null) {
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
