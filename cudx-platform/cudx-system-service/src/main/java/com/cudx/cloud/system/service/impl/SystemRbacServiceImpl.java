package com.cudx.cloud.system.service.impl;

import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.JwtTokenUtil;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.system.dto.UserPageQuery;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysPermissionEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysRoleOrgScopeEntity;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.entity.SysRoleSkillGrantEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.enums.PermissionType;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysPermissionMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.mapper.SysRoleSkillGrantMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import com.cudx.cloud.system.security.PasswordHashUtil;
import com.cudx.cloud.system.service.RolePermissionCacheService;
import com.cudx.cloud.system.service.SystemRbacService;
import com.cudx.cloud.system.service.UserNameCacheService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;

/**
 * 系统管理服务核心 RBAC 业务逻辑（基于 MyBatis-Plus）：
 * 用户、角色、动态菜单/按钮权限树、用户-角色绑定、角色-技能授权与 JWT 登录认证。
 */
@Service
public class SystemRbacServiceImpl implements SystemRbacService {

    private static final String DEFAULT_TENANT = TenantConstants.DEFAULT_TENANT;

    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysOrgMapper orgMapper;
    private final SysPermissionMapper permissionMapper;
    private final SysUserAssignmentMapper userAssignmentMapper;
    private final SysRolePermissionMapper rolePermissionMapper;
    private final SysRoleSkillGrantMapper roleSkillGrantMapper;
    private final SysRoleOrgScopeMapper roleOrgScopeMapper;
    private final UserNameCacheService userNameCacheService;
    private final RolePermissionCacheService rolePermissionCacheService;
    private final String jwtSecret;
    private final long tokenTtlSeconds;

    /**
     * 构造方法，注入用户、组织、角色、任职、权限及关联数据访问组件与 JWT 配置。
     */
    public SystemRbacServiceImpl(
            SysUserMapper userMapper,
            SysRoleMapper roleMapper,
            SysOrgMapper orgMapper,
            SysPermissionMapper permissionMapper,
            SysUserAssignmentMapper userAssignmentMapper,
            SysRolePermissionMapper rolePermissionMapper,
            SysRoleSkillGrantMapper roleSkillGrantMapper,
            SysRoleOrgScopeMapper roleOrgScopeMapper,
            UserNameCacheService userNameCacheService,
            RolePermissionCacheService rolePermissionCacheService,
            @Value("${cudx.auth.jwt-secret}") String jwtSecret,
            @Value("${cudx.auth.token-ttl-seconds:86400}") long tokenTtlSeconds
    ) {
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.orgMapper = orgMapper;
        this.permissionMapper = permissionMapper;
        this.userAssignmentMapper = userAssignmentMapper;
        this.rolePermissionMapper = rolePermissionMapper;
        this.roleSkillGrantMapper = roleSkillGrantMapper;
        this.roleOrgScopeMapper = roleOrgScopeMapper;
        this.userNameCacheService = userNameCacheService;
        this.rolePermissionCacheService = rolePermissionCacheService;
        this.jwtSecret = jwtSecret;
        this.tokenTtlSeconds = tokenTtlSeconds;
    }

    // ===================== 认证与个人信息 =====================

    /**
     * 校验用户名、账号状态与密码哈希，通过后签发 JWT 并返回用户画像。
     *
     * @param username 登录用户名
     * @param password 登录明文密码
     * @return 包含令牌与用户画像的登录结果
     */
    public LoginResult login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入用户名和密码");
        }
        SysUserEntity user = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>().eq(SysUserEntity::getUsername, username.trim())
        );
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }
        if (!EnableStatus.isActive(user.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该账号已被禁用，请联系管理员");
        }
        if (!PasswordHashUtil.matches(password, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }

        UserProfile profile = buildUserProfile(user, null, false);
        String token = JwtTokenUtil.generateToken(new JwtTokenUtil.JwtIssueRequest(
                jwtSecret,
                user.getId().toString(),
                profile.username(),
                profile.nickname(),
                user.getTenantId() != null ? user.getTenantId() : DEFAULT_TENANT,
                profile.roles(),
                profile.permissions(),
                profile.isAdmin(),
                tokenTtlSeconds
        ));
        return new LoginResult(token, tokenTtlSeconds, profile);
    }

    /**
     * 按用户名查询用户认证凭据与默认主组织权限快照（供 {@code cudx-auth-service} 登录调用）。
     *
     * @param username 登录用户名
     * @return 用户认证详情
     */
    @Override
    public UserAuthDetails loadUserAuthByUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "用户名不能为空");
        }
        SysUserEntity user = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>().eq(SysUserEntity::getUsername, username.trim())
        );
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        }
        return toUserAuthDetails(user, buildUserProfile(user, null, false));
    }

    /**
     * 按用户 ID 与目标组织 ID 校验任职并加载该激活组织的权限与数据范围快照。
     * <p>
     * 当 {@code strict = true}（显式切换组织）且校验通过时，持久化更新 {@code sys_user.last_active_org_id}，
     * 使该用户下次重新登录时默认恢复退出前的激活组织。
     *
     * @param userId      用户主键 ID
     * @param targetOrgId 目标激活组织 ID（为空时优先恢复上次激活组织，其次回退首个有效组织）
     * @param strict      是否严格校验目标组织存在有效任职
     * @return 目标激活组织下的认证详情
     */
    @Override
    public UserAuthDetails loadUserAuthByUserIdAndOrg(UUID userId, UUID targetOrgId, boolean strict) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        SysUserEntity user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在或已删除");
        }
        if (!EnableStatus.isActive(user.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "账号已被禁用");
        }
        UserProfile profile = buildUserProfile(user, targetOrgId, strict && targetOrgId != null);
        if (strict && profile.activeOrgId() != null) {
            persistLastActiveOrg(user, profile.activeOrgId());
        }
        return toUserAuthDetails(user, profile);
    }

    /**
     * 持久化用户的上次激活组织 ID（仅在值发生变化时执行更新）。
     *
     * @param user        用户实体
     * @param activeOrgId 新的激活组织 ID（可为 {@code null}）
     */
    private void persistLastActiveOrg(SysUserEntity user, UUID activeOrgId) {
        if (java.util.Objects.equals(user.getLastActiveOrgId(), activeOrgId)) {
            return;
        }
        userMapper.update(
                null,
                new LambdaUpdateWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getId, user.getId())
                        .set(SysUserEntity::getLastActiveOrgId, activeOrgId)
                        .set(SysUserEntity::getUpdatedAt, OffsetDateTime.now())
        );
        user.setLastActiveOrgId(activeOrgId);
    }

    private UserAuthDetails toUserAuthDetails(SysUserEntity user, UserProfile profile) {
        return new UserAuthDetails(
                user.getId(),
                user.getTenantId() != null ? user.getTenantId() : DEFAULT_TENANT,
                user.getUsername(),
                user.getNickname(),
                user.getEmail(),
                user.getPasswordHash(),
                user.getStatus(),
                profile.isAdmin(),
                profile.activeOrgId(),
                profile.activeOrgCode(),
                profile.activeOrgName(),
                profile.dataScope(),
                profile.allowedOrgIds(),
                profile.roles(),
                profile.permissions()
        );
    }

    /**
     * 根据用户 ID 字符串查询有效用户并组装完整用户画像（默认激活主组织）。
     *
     * @param userIdStr 用户 ID 字符串
     * @return 用户完整画像
     */
    @Override
    public UserProfile getUserProfile(String userIdStr) {
        return getUserProfile(userIdStr, null);
    }

    /**
     * 根据用户 ID 字符串与指定激活组织组装当前激活组织的用户画像。
     *
     * @param userIdStr   用户 ID 字符串
     * @param activeOrgId 激活组织 ID（为空时回退主组织）
     * @return 用户完整画像
     */
    @Override
    public UserProfile getUserProfile(String userIdStr, UUID activeOrgId) {
        if (userIdStr == null || userIdStr.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        UUID userId;
        try {
            userId = UUID.fromString(userIdStr.trim());
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "无效的用户身份");
        }
        SysUserEntity user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户不存在或已删除");
        }
        if (!EnableStatus.isActive(user.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "账号已被禁用");
        }
        return buildUserProfile(user, activeOrgId, false);
    }

    /**
     * 基于数据库最新角色与权限重新签发当前用户的 JWT 令牌。
     *
     * @param userIdStr 用户 ID 字符串
     * @return 包含新令牌与最新用户画像的登录结果
     */
    @Override
    public LoginResult refreshSession(String userIdStr) {
        UserProfile profile = getUserProfile(userIdStr);
        String token = JwtTokenUtil.generateToken(new JwtTokenUtil.JwtIssueRequest(
                jwtSecret,
                profile.id().toString(),
                profile.username(),
                profile.nickname(),
                DEFAULT_TENANT,
                profile.roles(),
                profile.permissions(),
                profile.isAdmin(),
                tokenTtlSeconds
        ));
        return new LoginResult(token, tokenTtlSeconds, profile);
    }

    /**
     * 校验原密码及新密码长度后更新当前用户密码哈希。
     *
     * @param userIdStr   用户 ID 字符串
     * @param oldPassword 原密码
     * @param newPassword 新密码
     */
    public void changePassword(String userIdStr, String oldPassword, String newPassword) {
        if (oldPassword == null || oldPassword.isBlank() || newPassword == null || newPassword.length() < 6) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新密码长度不能少于 6 位");
        }
        UUID userId = UUID.fromString(userIdStr.trim());
        SysUserEntity user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        }
        if (!PasswordHashUtil.matches(oldPassword, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "原密码不正确");
        }
        userMapper.update(
                null,
                new LambdaUpdateWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getId, userId)
                        .set(SysUserEntity::getPasswordHash, PasswordHashUtil.hash(newPassword))
                        .set(SysUserEntity::getUpdatedAt, OffsetDateTime.now())
        );
    }

    /**
     * 汇总用户在当前激活组织下绑定的角色、功能权限、技能白名单、数据权限范围及可切换组织列表，构建用户画像。
     *
     * @param user           系统用户实体
     * @param requestedOrgId 期望激活的组织 ID（可为空）
     * @param strictMatch    是否严格校验目标组织必须存在任职（切换组织时为 {@code true}）
     * @return 当前激活组织下的用户完整画像
     */
    private UserProfile buildUserProfile(SysUserEntity user, UUID requestedOrgId, boolean strictMatch) {
        String tenantId = user.getTenantId() != null ? user.getTenantId() : DEFAULT_TENANT;
        List<SysUserAssignmentEntity> rawAssignments = userAssignmentMapper.selectList(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                        .eq(SysUserAssignmentEntity::getUserId, user.getId())
                        .eq(SysUserAssignmentEntity::getStatus, EnableStatus.ACTIVE.name())
                        .orderByDesc(SysUserAssignmentEntity::getPrimary)
                        .orderByAsc(SysUserAssignmentEntity::getCreatedAt)
        );
        if (rawAssignments.isEmpty()) {
            if (strictMatch) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权切换至未任职或已停用的组织");
            }
            persistLastActiveOrg(user, null);
            return buildEmptyOrgUserProfile(user);
        }

        Set<UUID> orgIds = rawAssignments.stream().map(SysUserAssignmentEntity::getOrgId).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Map<UUID, SysOrgEntity> activeOrgMap = new LinkedHashMap<>();
        for (SysOrgEntity org : orgMapper.selectBatchIds(orgIds)) {
            if (EnableStatus.isActive(org.getStatus())) {
                activeOrgMap.put(org.getId(), org);
            }
        }
        if (activeOrgMap.isEmpty()) {
            if (strictMatch) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权切换至未任职或已停用的组织");
            }
            persistLastActiveOrg(user, null);
            return buildEmptyOrgUserProfile(user);
        }

        Map<UUID, List<SysUserAssignmentEntity>> byOrg = new LinkedHashMap<>();
        for (SysUserAssignmentEntity a : rawAssignments) {
            if (activeOrgMap.containsKey(a.getOrgId())) {
                byOrg.computeIfAbsent(a.getOrgId(), k -> new ArrayList<>()).add(a);
            }
        }

        List<OrgIdentitySummary> availableOrgs = new ArrayList<>();
        UUID primaryOrgId = null;
        for (Map.Entry<UUID, List<SysUserAssignmentEntity>> entry : byOrg.entrySet()) {
            UUID oid = entry.getKey();
            SysOrgEntity org = activeOrgMap.get(oid);
            List<SysUserAssignmentEntity> list = entry.getValue();
            boolean isPrimary = list.stream().anyMatch(a -> Boolean.TRUE.equals(a.getPrimary()));
            if (isPrimary && primaryOrgId == null) {
                primaryOrgId = oid;
            }
            String title = list.stream()
                    .map(SysUserAssignmentEntity::getPositionTitle)
                    .filter(t -> t != null && !t.isBlank())
                    .findFirst()
                    .orElse("");
            List<String> orgRoles = list.stream()
                    .map(SysUserAssignmentEntity::getRoleCode)
                    .distinct()
                    .toList();
            availableOrgs.add(new OrgIdentitySummary(
                    oid,
                    org.getOrgCode(),
                    org.getOrgName(),
                    title,
                    isPrimary,
                    orgRoles
            ));
        }

        UUID effectiveOrgId;
        if (requestedOrgId != null && byOrg.containsKey(requestedOrgId)) {
            effectiveOrgId = requestedOrgId;
        } else if (requestedOrgId != null && strictMatch) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权切换至未任职或已停用的组织");
        } else if (user.getLastActiveOrgId() != null && byOrg.containsKey(user.getLastActiveOrgId())) {
            // 优先恢复用户退出登录前最后一次激活的组织
            effectiveOrgId = user.getLastActiveOrgId();
        } else {
            // 首次登录或上次激活组织已被管理员撤除/停用：默认降级为已有有效组织的第一个（已按主组织与创建时间排序）
            effectiveOrgId = availableOrgs.get(0).orgId();
            if (user.getLastActiveOrgId() != null) {
                persistLastActiveOrg(user, effectiveOrgId);
            }
        }

        SysOrgEntity activeOrg = activeOrgMap.get(effectiveOrgId);
        List<String> activeRoles = byOrg.get(effectiveOrgId).stream()
                .map(SysUserAssignmentEntity::getRoleCode)
                .distinct()
                .toList();

        AllowedSkillsResult skillScope = resolveAllowedSkills(activeRoles);
        List<String> permissions = resolvePermissionsForRoles(activeRoles);
        List<MenuTreeNode> menus = resolveAuthorizedMenuTree(permissions, skillScope.isAdmin());
        ResolvedDataScope resolvedDataScope = resolveDataScope(tenantId, effectiveOrgId, activeRoles, skillScope.isAdmin());

        return new UserProfile(
                user.getId(),
                user.getUsername(),
                user.getNickname(),
                user.getEmail() != null ? user.getEmail() : "",
                user.getStatus(),
                skillScope.isAdmin(),
                effectiveOrgId,
                activeOrg.getOrgCode(),
                activeOrg.getOrgName(),
                resolvedDataScope.dataScope().name(),
                resolvedDataScope.allowedOrgIds(),
                availableOrgs,
                activeRoles,
                permissions,
                skillScope.skillNames(),
                menus
        );
    }

    /**
     * 构造无有效组织任职时的空态用户画像，避免登录或刷新会话报错，交由前端展示“请联系管理员分配组织机构”提示。
     *
     * @param user 系统用户实体
     * @return 无组织空态用户画像
     */
    private UserProfile buildEmptyOrgUserProfile(SysUserEntity user) {
        return new UserProfile(
                user.getId(),
                user.getUsername(),
                user.getNickname(),
                user.getEmail() != null ? user.getEmail() : "",
                user.getStatus(),
                false,
                null,
                "",
                "",
                DataScopeType.SELF.name(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );
    }

    private record ResolvedDataScope(DataScopeType dataScope, List<UUID> allowedOrgIds) {}

    /**
     * 基于当前激活组织下的角色集合合并计算最终数据权限范围与允许访问的组织 ID 列表。
     */
    private ResolvedDataScope resolveDataScope(
            String tenantId,
            UUID activeOrgId,
            List<String> activeRoles,
            boolean isAdmin) {
        if (isAdmin) {
            return new ResolvedDataScope(DataScopeType.ALL, List.of());
        }
        if (activeRoles == null || activeRoles.isEmpty()) {
            return new ResolvedDataScope(DataScopeType.SELF, List.of());
        }
        List<SysRoleEntity> roleEntities = roleMapper.selectList(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, tenantId)
                        .in(SysRoleEntity::getRoleCode, activeRoles)
        );
        DataScopeType bestScope = DataScopeType.SELF;
        LinkedHashSet<UUID> allowedOrgs = new LinkedHashSet<>();
        boolean needSubtree = false;
        List<String> customRoleCodes = new ArrayList<>();

        for (SysRoleEntity role : roleEntities) {
            DataScopeType scope = DataScopeType.fromString(role.getDataScope());
            if (scope.getPriority() < bestScope.getPriority()) {
                bestScope = scope;
            }
            if (scope == DataScopeType.ALL) {
                return new ResolvedDataScope(DataScopeType.ALL, List.of());
            }
            if (scope == DataScopeType.ORG_AND_CHILD) {
                needSubtree = true;
            } else if (scope == DataScopeType.CUSTOM) {
                customRoleCodes.add(role.getRoleCode());
            } else if (scope == DataScopeType.ORG) {
                allowedOrgs.add(activeOrgId);
            }
        }
        if (needSubtree) {
            allowedOrgs.addAll(resolveOrgSubtreeIds(tenantId, activeOrgId));
        }
        if (!customRoleCodes.isEmpty()) {
            List<SysRoleOrgScopeEntity> customScopes = roleOrgScopeMapper.selectList(
                    new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                            .eq(SysRoleOrgScopeEntity::getTenantId, tenantId)
                            .in(SysRoleOrgScopeEntity::getRoleCode, customRoleCodes)
            );
            for (SysRoleOrgScopeEntity sc : customScopes) {
                if (sc.getOrgId() != null) {
                    allowedOrgs.add(sc.getOrgId());
                }
            }
        }
        if (bestScope == DataScopeType.SELF) {
            return new ResolvedDataScope(DataScopeType.SELF, List.of());
        }
        if (allowedOrgs.isEmpty()) {
            allowedOrgs.add(activeOrgId);
        }
        return new ResolvedDataScope(bestScope, new ArrayList<>(allowedOrgs));
    }

    /**
     * 利用 {@code sys_org.parent_ids} 祖先路径查询指定组织及所有子孙组织 ID 列表。
     */
    private List<UUID> resolveOrgSubtreeIds(String tenantId, UUID rootOrgId) {
        if (rootOrgId == null) {
            return List.of();
        }
        String rootStr = rootOrgId.toString();
        List<SysOrgEntity> allOrgs = orgMapper.selectList(
                new LambdaQueryWrapper<SysOrgEntity>()
                        .select(SysOrgEntity::getId, SysOrgEntity::getParentIds)
                        .eq(SysOrgEntity::getTenantId, tenantId)
        );
        List<UUID> result = new ArrayList<>();
        result.add(rootOrgId);
        for (SysOrgEntity org : allOrgs) {
            if (rootOrgId.equals(org.getId())) {
                continue;
            }
            String parentIds = org.getParentIds();
            if (parentIds != null && !parentIds.isBlank()) {
                for (String pid : parentIds.split(",")) {
                    if (rootStr.equals(pid.trim())) {
                        result.add(org.getId());
                        break;
                    }
                }
            }
        }
        return result;
    }

    // ===================== 用户管理 =====================

    /**
     * 查询默认租户下的全量用户列表并组装关联角色。
     *
     * @return 用户列表
     */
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
        int safePageSize = Math.min(100, Math.max(1, q.getPageSize()));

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
                        .collect(java.util.stream.Collectors.toSet());
                if (scopeUserIds.isEmpty()) {
                    return PageResult.empty(safePageNum, safePageSize);
                }
                allowedUserIds = scopeUserIds;
            }
        }

        // 2. 按筛选组织（含子组织）缩小范围
        if (filterOrgId != null) {
            List<UUID> subtree = resolveOrgSubtreeIds(DEFAULT_TENANT, filterOrgId);
            Set<UUID> orgUserIds = userAssignmentMapper.selectList(
                            new LambdaQueryWrapper<SysUserAssignmentEntity>()
                                    .select(SysUserAssignmentEntity::getUserId)
                                    .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
                                    .in(SysUserAssignmentEntity::getOrgId, subtree)
                    ).stream()
                    .map(SysUserAssignmentEntity::getUserId)
                    .collect(java.util.stream.Collectors.toSet());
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
                    .collect(java.util.stream.Collectors.toSet());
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

    private Set<UUID> intersectUserIds(Set<UUID> existing, Set<UUID> incoming) {
        if (existing == null) {
            return incoming;
        }
        Set<UUID> result = new HashSet<>(existing);
        result.retainAll(incoming);
        return result;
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
                .filter(java.util.Objects::nonNull)
                .map(UUID::toString)
                .distinct()
                .toList();
    }

    @Override
    public List<UserOption> listUserOptions(String keyword, List<UUID> ids, String status, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 100);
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

    private Map<UUID, List<UserAssignmentItem>> buildAssignmentItemMap(List<SysUserAssignmentEntity> rows) {
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Set<UUID> orgIds = rows.stream().map(SysUserAssignmentEntity::getOrgId).collect(java.util.stream.Collectors.toSet());
        Map<UUID, SysOrgEntity> orgMap = new HashMap<>();
        if (!orgIds.isEmpty()) {
            for (SysOrgEntity o : orgMapper.selectBatchIds(orgIds)) {
                orgMap.put(o.getId(), o);
            }
        }
        Set<String> roleCodes = rows.stream().map(SysUserAssignmentEntity::getRoleCode).collect(java.util.stream.Collectors.toSet());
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
            throw new IllegalArgumentException("用户名仅支持 3-64 位字母、数字、点、下划线或短横线");
        }
        if (password == null || password.length() < 6) {
            throw new IllegalArgumentException("初始密码长度不能少于 6 位");
        }
        if (nickname == null || nickname.isBlank()) {
            throw new IllegalArgumentException("用户昵称不能为空");
        }
        String normalizedUsername = username.trim().toLowerCase(Locale.ROOT);
        Long dup = userMapper.selectCount(
                new LambdaQueryWrapper<SysUserEntity>().eq(SysUserEntity::getUsername, normalizedUsername)
        );
        if (dup != null && dup > 0) {
            throw new IllegalArgumentException("用户名已存在: " + normalizedUsername);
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
                entity.getId(), normalizedUsername, entity.getNickname(),
                entity.getEmail(), EnableStatus.ACTIVE.name(), assignedRoles, savedAssignments, now.toString()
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
            throw new IllegalArgumentException("用户不存在");
        }
        EnableStatus effectiveStatus = EnableStatus.parseOrDefault(status);
        if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername()) && effectiveStatus != EnableStatus.ACTIVE) {
            throw new IllegalArgumentException("内置系统管理员账号不可禁用");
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
            if (newPassword.length() < 6) {
                throw new IllegalArgumentException("重置密码长度不能少于 6 位");
            }
            wrapper.set(SysUserEntity::getPasswordHash, PasswordHashUtil.hash(newPassword));
        }
        userMapper.update(null, wrapper);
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
        List<String> normalized = normalizeRoles(roleCodes);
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
            throw new IllegalArgumentException("用户不存在");
        }
        if (assignments == null || assignments.isEmpty()) {
            if (BuiltInRoleConstants.USERNAME_ADMIN.equalsIgnoreCase(existing.getUsername())) {
                throw new IllegalArgumentException("内置系统管理员账号必须至少保留一条 ADMIN 角色任职");
            }
            userAssignmentMapper.delete(
                    new LambdaQueryWrapper<SysUserAssignmentEntity>()
                            .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
                            .eq(SysUserAssignmentEntity::getUserId, userId)
            );
            persistLastActiveOrg(existing, null);
            return List.of();
        }

        // 规范化与去重 (orgId, roleCode)
        Map<String, UserAssignmentCommand> dedup = new LinkedHashMap<>();
        UUID primaryOrgId = null;
        boolean hasAdminRole = false;
        for (UserAssignmentCommand item : assignments) {
            if (item == null || item.orgId() == null) {
                throw new IllegalArgumentException("任职组织不能为空");
            }
            String roleCode = normalizeRoleCode(item.roleCode());
            ensureRoleExists(roleCode);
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
            throw new IllegalArgumentException("内置系统管理员账号必须至少保留一条 ADMIN 角色任职");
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
                persistLastActiveOrg(existing, null);
            }
        }
        return buildAssignmentItemMap(inserted).getOrDefault(userId, List.of());
    }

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
            throw new IllegalArgumentException("系统尚未初始化组织机构，请先创建组织");
        }
        return rootOrg.getId();
    }

    private void ensureOrgExists(UUID orgId) {
        SysOrgEntity org = orgMapper.selectById(orgId);
        if (org == null) {
            throw new IllegalArgumentException("组织机构不存在: " + orgId);
        }
    }

    /**
     * 删除指定用户及其任职绑定并清理名称缓存（禁止删除当前登录账号和内置管理员账号）。
     *
     * @param userId         待删除用户 ID
     * @param operatorUserId 当前操作人用户 ID
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteUser(UUID userId, String operatorUserId) {
        if (operatorUserId != null && operatorUserId.equalsIgnoreCase(userId.toString())) {
            throw new IllegalArgumentException("不能删除当前登录账号");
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
            throw new IllegalArgumentException("内置系统管理员账号不可删除");
        }
        userAssignmentMapper.delete(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserAssignmentEntity::getUserId, userId)
        );
        userMapper.deleteById(userId);
        userNameCacheService.evictUserName(userId);
    }

    // ===================== 权限字典 =====================

    /**
     * 按排序号与编码升序查询全量权限字典列表。
     *
     * @return 权限字典条目列表
     */
    public List<PermissionItem> listPermissions() {
        return permissionMapper.selectList(
                        new LambdaQueryWrapper<SysPermissionEntity>()
                                .orderByAsc(SysPermissionEntity::getSortOrder)
                                .orderByAsc(SysPermissionEntity::getPermCode)
                ).stream()
                .map(p -> new PermissionItem(
                        p.getId(),
                        p.getPermCode(),
                        p.getPermName(),
                        p.getPermType(),
                        p.getParentCode() != null ? p.getParentCode() : "",
                        p.getSortOrder() != null ? p.getSortOrder() : 0
                ))
                .toList();
    }

    // ===================== 菜单与按钮权限树管理 =====================

    /**
     * 查询包含目录、菜单与按钮子节点的完整权限树。
     *
     * @return 完整菜单权限树
     */
    public List<MenuTreeNode> listFullMenuTree() {
        List<SysPermissionEntity> allRows = loadAllMenuRows();
        return buildTree(allRows, true, Map.of());
    }

    /**
     * 根据已授予权限集合过滤启用且可见的菜单及其祖先目录，并挂载对应的按钮权限编码。
     *
     * @param grantedPermissions 已授予的权限编码列表
     * @param isAdmin            是否为管理员角色
     * @return 已授权动态菜单树
     */
    public List<MenuTreeNode> resolveAuthorizedMenuTree(List<String> grantedPermissions, boolean isAdmin) {
        List<SysPermissionEntity> allRows = loadAllMenuRows();
        Set<String> grantedSet = new HashSet<>(grantedPermissions != null ? grantedPermissions : List.of());

        Map<String, SysPermissionEntity> byCode = new LinkedHashMap<>();
        for (SysPermissionEntity r : allRows) {
            byCode.put(r.getPermCode(), r);
        }

        Map<String, List<String>> buttonsByParent = new HashMap<>();
        for (SysPermissionEntity r : allRows) {
            if (!EnableStatus.isActive(r.getStatus())) continue;
            if (!PermissionType.isButton(r.getPermType())) continue;
            if (grantedSet.contains(r.getPermCode())) {
                String pCode = r.getParentCode() != null ? r.getParentCode() : "";
                buttonsByParent.computeIfAbsent(pCode, k -> new ArrayList<>()).add(r.getPermCode());
            }
        }

        Set<String> visibleMenuCodes = new LinkedHashSet<>();
        for (SysPermissionEntity r : allRows) {
            if (!EnableStatus.isActive(r.getStatus()) || Boolean.FALSE.equals(r.getVisible())) continue;
            if (PermissionType.isButton(r.getPermType())) continue;
            if (grantedSet.contains(r.getPermCode())) {
                visibleMenuCodes.add(r.getPermCode());
                String parent = r.getParentCode();
                while (parent != null && !parent.isBlank() && byCode.containsKey(parent)) {
                    SysPermissionEntity pRow = byCode.get(parent);
                    if (!EnableStatus.isActive(pRow.getStatus())) break;
                    visibleMenuCodes.add(parent);
                    parent = pRow.getParentCode();
                }
            }
        }

        List<SysPermissionEntity> filtered = allRows.stream()
                .filter(r -> visibleMenuCodes.contains(r.getPermCode()))
                .toList();
        return buildTree(filtered, false, buttonsByParent);
    }

    /**
     * 创建新的目录、菜单或按钮权限节点，并自动赋权给内置 ADMIN 角色。
     *
     * @param cmd 保存菜单命令
     * @return 新创建的菜单树节点
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public MenuTreeNode createMenu(SaveMenuCommand cmd) {
        String rawPermCode = cmd.permCode();
        String permName = cmd.permName();
        String rawPermType = cmd.permType();
        String parentCode = cmd.parentCode();
        String routePath = cmd.routePath();
        String component = cmd.component();
        String icon = cmd.icon();
        boolean visible = cmd.visible();
        String rawStatus = cmd.status();
        int sortOrder = cmd.sortOrder();
        if (rawPermCode == null || rawPermCode.isBlank()) {
            throw new IllegalArgumentException("权限标识不能为空");
        }
        if (permName == null || permName.isBlank()) {
            throw new IllegalArgumentException("菜单/按钮名称不能为空");
        }
        String permCode = rawPermCode.trim();
        if (!permCode.matches("^[a-zA-Z0-9:_-]{2,128}$")) {
            throw new IllegalArgumentException("权限标识仅支持字母、数字、冒号、下划线或短横线");
        }
        String permType = normalizeMenuType(rawPermType);
        String status = normalizeStatus(rawStatus);
        String pCode = parentCode != null ? parentCode.trim() : "";
        String iconName = icon != null ? icon.trim() : "";
        ResolvedMenuLink resolvedLink = resolveMenuLink(permType, permCode, cmd);
        String path = resolvedLink.routePath();
        String comp = resolvedLink.component();
        String linkType = resolvedLink.linkType();
        String linkUrl = resolvedLink.linkUrl();

        Long dup = permissionMapper.selectCount(
                new LambdaQueryWrapper<SysPermissionEntity>().eq(SysPermissionEntity::getPermCode, permCode)
        );
        if (dup != null && dup > 0) {
            throw new IllegalArgumentException("权限标识已存在: " + permCode);
        }

        OffsetDateTime now = OffsetDateTime.now();
        SysPermissionEntity entity = new SysPermissionEntity();
        CudxBeanUtil.copyProperties(cmd, entity);
        entity.setId(UuidV7Util.nextId());
        entity.setPermCode(permCode);
        entity.setPermName(permName.trim());
        entity.setPermType(permType);
        entity.setParentCode(pCode);
        entity.setRoutePath(path);
        entity.setComponent(comp);
        entity.setLinkType(linkType);
        entity.setLinkUrl(linkUrl);
        entity.setIcon(iconName);
        entity.setStatus(status);
        entity.setCreatedAt(now);
        permissionMapper.insert(entity);

        // 自动赋权给内置 ADMIN 角色，方便管理员立即看到新建菜单
        Long adminBound = rolePermissionMapper.selectCount(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRolePermissionEntity::getRoleCode, BuiltInRoleConstants.ROLE_ADMIN)
                        .eq(SysRolePermissionEntity::getPermCode, permCode)
        );
        if (adminBound == null || adminBound == 0) {
            SysRolePermissionEntity rp = new SysRolePermissionEntity();
            rp.setId(UuidV7Util.nextId());
            rp.setTenantId(DEFAULT_TENANT);
            rp.setRoleCode(BuiltInRoleConstants.ROLE_ADMIN);
            rp.setPermCode(permCode);
            rp.setCreatedAt(now);
            rolePermissionMapper.insert(rp);
            rolePermissionCacheService.evictRole(DEFAULT_TENANT, BuiltInRoleConstants.ROLE_ADMIN);
        }

        return new MenuTreeNode(entity.getId(), permCode, entity.getPermName(), permType, pCode, path, comp, linkType, linkUrl, iconName, visible, status, sortOrder, List.of(), List.of());
    }

    /**
     * 更新指定菜单或按钮权限节点的属性配置。
     *
     * @param id  权限节点 ID
     * @param cmd 保存菜单命令
     * @return 更新后的菜单树节点
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public MenuTreeNode updateMenu(UUID id, SaveMenuCommand cmd) {
        String permName = cmd.permName();
        String rawPermType = cmd.permType();
        String parentCode = cmd.parentCode();
        String routePath = cmd.routePath();
        String component = cmd.component();
        String icon = cmd.icon();
        boolean visible = cmd.visible();
        String rawStatus = cmd.status();
        int sortOrder = cmd.sortOrder();
        SysPermissionEntity existing = permissionMapper.selectById(id);
        if (existing == null) {
            throw new IllegalArgumentException("菜单或权限节点不存在");
        }
        if (permName == null || permName.isBlank()) {
            throw new IllegalArgumentException("菜单/按钮名称不能为空");
        }
        String permType = normalizeMenuType(rawPermType);
        String status = normalizeStatus(rawStatus);
        String pCode = parentCode != null ? parentCode.trim() : "";
        if (existing.getPermCode().equals(pCode)) {
            throw new IllegalArgumentException("父级节点不能是自身");
        }
        String iconName = icon != null ? icon.trim() : "";
        ResolvedMenuLink resolvedLink = resolveMenuLink(permType, existing.getPermCode(), cmd);
        String path = resolvedLink.routePath();
        String comp = resolvedLink.component();
        String linkType = resolvedLink.linkType();
        String linkUrl = resolvedLink.linkUrl();

        permissionMapper.update(
                null,
                new LambdaUpdateWrapper<SysPermissionEntity>()
                        .eq(SysPermissionEntity::getId, id)
                        .set(SysPermissionEntity::getPermName, permName.trim())
                        .set(SysPermissionEntity::getPermType, permType)
                        .set(SysPermissionEntity::getParentCode, pCode)
                        .set(SysPermissionEntity::getRoutePath, path)
                        .set(SysPermissionEntity::getComponent, comp)
                        .set(SysPermissionEntity::getLinkType, linkType)
                        .set(SysPermissionEntity::getLinkUrl, linkUrl)
                        .set(SysPermissionEntity::getIcon, iconName)
                        .set(SysPermissionEntity::getVisible, visible)
                        .set(SysPermissionEntity::getStatus, status)
                        .set(SysPermissionEntity::getSortOrder, sortOrder)
        );

        return new MenuTreeNode(id, existing.getPermCode(), permName.trim(), permType, pCode, path, comp, linkType, linkUrl, iconName, visible, status, sortOrder, List.of(), List.of());
    }

    /**
     * 广度优先收集并级联删除指定菜单节点及其全部子节点与角色授权记录（系统核心菜单不可删除）。
     *
     * @param id 权限节点 ID
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteMenu(UUID id) {
        SysPermissionEntity root = permissionMapper.selectById(id);
        if (root == null) {
            return;
        }
        String rootCode = root.getPermCode();
        if ("menu:system".equals(rootCode) || "menu:system:menus".equals(rootCode)) {
            throw new IllegalArgumentException("系统核心菜单不可删除");
        }

        List<SysPermissionEntity> allRows = loadAllMenuRows();
        Set<String> toDelete = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(rootCode);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (toDelete.add(cur)) {
                for (SysPermissionEntity r : allRows) {
                    if (cur.equals(r.getParentCode())) {
                        queue.add(r.getPermCode());
                    }
                }
            }
        }
        rolePermissionMapper.delete(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, DEFAULT_TENANT)
                        .in(SysRolePermissionEntity::getPermCode, toDelete)
        );
        permissionMapper.delete(
                new LambdaQueryWrapper<SysPermissionEntity>().in(SysPermissionEntity::getPermCode, toDelete)
        );
        rolePermissionCacheService.evictAll(DEFAULT_TENANT);
    }

    /**
     * 按排序号与权限编码升序加载全量菜单与按钮权限记录。
     *
     * @return 权限实体列表
     */
    private List<SysPermissionEntity> loadAllMenuRows() {
        return permissionMapper.selectList(
                new LambdaQueryWrapper<SysPermissionEntity>()
                        .orderByAsc(SysPermissionEntity::getSortOrder)
                        .orderByAsc(SysPermissionEntity::getPermCode)
        );
    }

    /**
     * 将平铺的权限实体列表组装为树形结构。
     *
     * @param rows                     待组装的权限实体列表
     * @param includeButtonsAsChildren 是否将按钮节点作为子节点挂入树中
     * @param buttonsByParent          按父菜单编码分组的按钮权限编码映射
     * @return 菜单树根节点列表
     */
    private List<MenuTreeNode> buildTree(
            List<SysPermissionEntity> rows,
            boolean includeButtonsAsChildren,
            Map<String, List<String>> buttonsByParent
    ) {
        Map<String, List<SysPermissionEntity>> childrenByParent = new LinkedHashMap<>();
        Set<String> presentCodes = new HashSet<>();
        for (SysPermissionEntity r : rows) {
            presentCodes.add(r.getPermCode());
        }
        List<SysPermissionEntity> roots = new ArrayList<>();
        for (SysPermissionEntity r : rows) {
            if (!includeButtonsAsChildren && PermissionType.isButton(r.getPermType())) {
                continue;
            }
            String pCode = r.getParentCode() != null ? r.getParentCode() : "";
            if (pCode.isBlank() || !presentCodes.contains(pCode)) {
                roots.add(r);
            } else {
                childrenByParent.computeIfAbsent(pCode, k -> new ArrayList<>()).add(r);
            }
        }
        List<MenuTreeNode> result = new ArrayList<>();
        for (SysPermissionEntity root : roots) {
            result.add(toTreeNode(root, childrenByParent, buttonsByParent));
        }
        return result;
    }

    /**
     * 递归将单个权限实体转换为菜单树节点。
     *
     * @param row              当前权限实体
     * @param childrenByParent 按父级编码分组的子节点实体映射
     * @param buttonsByParent  按父级编码分组的按钮权限编码映射
     * @return 菜单树节点
     */
    private MenuTreeNode toTreeNode(
            SysPermissionEntity row,
            Map<String, List<SysPermissionEntity>> childrenByParent,
            Map<String, List<String>> buttonsByParent
    ) {
        List<MenuTreeNode> children = new ArrayList<>();
        for (SysPermissionEntity child : childrenByParent.getOrDefault(row.getPermCode(), List.of())) {
            children.add(toTreeNode(child, childrenByParent, buttonsByParent));
        }
        List<String> buttons = buttonsByParent.getOrDefault(row.getPermCode(), List.of());
        return new MenuTreeNode(
                row.getId(),
                row.getPermCode(),
                row.getPermName(),
                row.getPermType(),
                row.getParentCode() != null ? row.getParentCode() : "",
                row.getRoutePath() != null ? row.getRoutePath() : "",
                row.getComponent() != null ? row.getComponent() : "",
                normalizeLinkType(row.getLinkType()),
                row.getLinkUrl() != null ? row.getLinkUrl() : "",
                row.getIcon() != null ? row.getIcon() : "",
                !Boolean.FALSE.equals(row.getVisible()),
                row.getStatus() != null ? row.getStatus() : EnableStatus.ACTIVE.name(),
                row.getSortOrder() != null ? row.getSortOrder() : 0,
                buttons,
                children
        );
    }

    private record ResolvedMenuLink(String linkType, String linkUrl, String routePath, String component) {}

    /**
     * 校验并解析菜单外链配置（支持内部页面、系统内嵌 iframe 与新窗口打开）。
     *
     * @param permType 规范化后的节点类型
     * @param permCode 权限编码
     * @param cmd      保存菜单命令
     * @return 解析后的外链与路由配置
     */
    private ResolvedMenuLink resolveMenuLink(String permType, String permCode, SaveMenuCommand cmd) {
        String path = cmd.routePath() != null ? cmd.routePath().trim() : "";
        String comp = cmd.component() != null ? cmd.component().trim() : "";
        if (!PermissionType.MENU.name().equals(permType)) {
            return new ResolvedMenuLink("INTERNAL", "", path, comp);
        }
        String linkType = normalizeLinkType(cmd.linkType());
        String linkUrl = cmd.linkUrl() != null ? cmd.linkUrl().trim() : "";
        if ("INTERNAL".equals(linkType)) {
            if (path.isBlank()) {
                throw new IllegalArgumentException("内部菜单必须填写路由路径（如 /analytics）");
            }
            return new ResolvedMenuLink("INTERNAL", "", path, comp);
        }
        if (linkUrl.isBlank()) {
            throw new IllegalArgumentException("外链菜单必须填写目标地址（以 http:// 或 https:// 开头）");
        }
        String lowerUrl = linkUrl.toLowerCase(Locale.ROOT);
        if (!lowerUrl.startsWith("http://") && !lowerUrl.startsWith("https://")) {
            throw new IllegalArgumentException("外链地址仅支持 http:// 或 https:// 协议");
        }
        if ("IFRAME".equals(linkType)) {
            String effectivePath = path.isBlank()
                    ? "/ext/" + permCode.replaceAll("[^a-zA-Z0-9_-]", "-")
                    : (path.startsWith("/") ? path : "/" + path);
            return new ResolvedMenuLink("IFRAME", linkUrl, effectivePath, "IframeView");
        }
        return new ResolvedMenuLink("EXTERNAL", linkUrl, "", "");
    }

    /**
     * 规范化菜单链接类型，仅允许 {@code INTERNAL}、{@code IFRAME} 或 {@code EXTERNAL}。
     *
     * @param raw 原始链接类型字符串
     * @return 规范化后的大写链接类型
     */
    private String normalizeLinkType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "INTERNAL";
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if ("IFRAME".equals(normalized) || "EXTERNAL".equals(normalized)) {
            return normalized;
        }
        return "INTERNAL";
    }

    /**
     * 校验并规范化菜单权限节点类型，仅允许 {@code DIR}、{@code MENU} 或 {@code BUTTON}。
     *
     * @param raw 原始类型字符串
     * @return 规范化后的大写类型字符串
     */
    private String normalizeMenuType(String raw) {
        return PermissionType.parseOrDefault(raw).name();
    }

    /**
     * 校验并规范化启用状态，仅允许 {@code ACTIVE} 或 {@code DISABLED}。
     *
     * @param raw 原始状态字符串
     * @return 规范化后的大写状态字符串
     */
    private String normalizeStatus(String raw) {
        return EnableStatus.parseOrDefault(raw).name();
    }

    // ===================== 角色、功能权限与技能授权 =====================

    /**
     * 查询默认租户下的所有角色及其已绑定的权限编码和技能白名单。
     *
     * @return 角色详情列表
     */
    public List<RoleItem> listRoles() {
        List<SysRoleEntity> roleEntities = roleMapper.selectList(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, DEFAULT_TENANT)
                        .orderByDesc(SysRoleEntity::getAdmin)
                        .orderByAsc(SysRoleEntity::getCreatedAt)
        );
        List<SysRolePermissionEntity> permEntities = rolePermissionMapper.selectList(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, DEFAULT_TENANT)
                        .orderByAsc(SysRolePermissionEntity::getPermCode)
        );
        Map<String, List<String>> permMap = new HashMap<>();
        for (SysRolePermissionEntity rp : permEntities) {
            permMap.computeIfAbsent(rp.getRoleCode(), k -> new ArrayList<>()).add(rp.getPermCode());
        }

        List<SysRoleSkillGrantEntity> skillEntities = roleSkillGrantMapper.selectList(
                new LambdaQueryWrapper<SysRoleSkillGrantEntity>()
                        .eq(SysRoleSkillGrantEntity::getTenantId, DEFAULT_TENANT)
                        .orderByAsc(SysRoleSkillGrantEntity::getSkillName)
        );
        Map<String, List<String>> skillMap = new HashMap<>();
        for (SysRoleSkillGrantEntity sg : skillEntities) {
            skillMap.computeIfAbsent(sg.getRoleCode(), k -> new ArrayList<>()).add(sg.getSkillName());
        }

        List<SysRoleOrgScopeEntity> scopeEntities = roleOrgScopeMapper.selectList(
                new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                        .eq(SysRoleOrgScopeEntity::getTenantId, DEFAULT_TENANT)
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
            throw new IllegalArgumentException("角色编码不能为空");
        }
        if (roleName == null || roleName.isBlank()) {
            throw new IllegalArgumentException("角色名称不能为空");
        }
        String roleCode = rawRoleCode.trim().toUpperCase(Locale.ROOT);
        if (!roleCode.matches("^[A-Z0-9_-]{2,64}$")) {
            throw new IllegalArgumentException("角色编码仅支持 2-64 位大写字母、数字、下划线或短横线");
        }
        Long dup = roleMapper.selectCount(
                new LambdaQueryWrapper<SysRoleEntity>().eq(SysRoleEntity::getRoleCode, roleCode)
        );
        if (dup != null && dup > 0) {
            throw new IllegalArgumentException("角色编码已存在: " + roleCode);
        }

        DataScopeType scope = (cmd.dataScope() != null && !cmd.dataScope().isBlank())
                ? DataScopeType.fromString(cmd.dataScope())
                : DataScopeType.ORG_AND_CHILD;

        OffsetDateTime now = OffsetDateTime.now();
        SysRoleEntity entity = new SysRoleEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(DEFAULT_TENANT);
        entity.setRoleCode(roleCode);
        entity.setRoleName(roleName.trim());
        entity.setDescription(description != null ? description.trim() : "");
        entity.setAdmin(false);
        entity.setDataScope(scope.name());
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        roleMapper.insert(entity);

        List<UUID> savedCustomOrgs = saveRoleCustomOrgs(roleCode, scope, cmd.customOrgIds(), now);

        // 新建角色默认授予基础对话菜单权限，避免登录后空白
        SysRolePermissionEntity defaultPerm = new SysRolePermissionEntity();
        defaultPerm.setId(UuidV7Util.nextId());
        defaultPerm.setTenantId(DEFAULT_TENANT);
        defaultPerm.setRoleCode(roleCode);
        defaultPerm.setPermCode("menu:chat");
        defaultPerm.setCreatedAt(now);
        rolePermissionMapper.insert(defaultPerm);
        rolePermissionCacheService.evictRole(DEFAULT_TENANT, roleCode);

        return new RoleItem(
                entity.getId(), roleCode, entity.getRoleName(), entity.getDescription(),
                false, scope.name(), savedCustomOrgs, List.of("menu:chat"), List.of());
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
        String roleCode = normalizeRoleCode(rawRoleCode);
        SysRoleEntity role = roleMapper.selectOne(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRoleEntity::getRoleCode, roleCode)
        );
        if (role == null) {
            throw new IllegalArgumentException("角色不存在: " + roleCode);
        }
        DataScopeType scope = DataScopeType.fromString(dataScope);
        if (Boolean.TRUE.equals(role.getAdmin()) && scope != DataScopeType.ALL) {
            throw new IllegalArgumentException("内置系统管理员角色的数据权限必须保持为 ALL");
        }
        OffsetDateTime now = OffsetDateTime.now();
        roleMapper.update(
                null,
                new LambdaUpdateWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getId, role.getId())
                        .set(SysRoleEntity::getDataScope, scope.name())
                        .set(SysRoleEntity::getUpdatedAt, now)
        );
        List<UUID> savedCustomOrgs = saveRoleCustomOrgs(roleCode, scope, customOrgIds, now);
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

    private List<UUID> saveRoleCustomOrgs(String roleCode, DataScopeType scope, List<UUID> customOrgIds, OffsetDateTime now) {
        roleOrgScopeMapper.delete(
                new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                        .eq(SysRoleOrgScopeEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRoleOrgScopeEntity::getRoleCode, roleCode)
        );
        if (scope != DataScopeType.CUSTOM || customOrgIds == null || customOrgIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<UUID> dedup = new LinkedHashSet<>(customOrgIds);
        for (UUID orgId : dedup) {
            if (orgId == null) continue;
            SysRoleOrgScopeEntity sc = new SysRoleOrgScopeEntity();
            sc.setId(UuidV7Util.nextId());
            sc.setTenantId(DEFAULT_TENANT);
            sc.setRoleCode(roleCode);
            sc.setOrgId(orgId);
            sc.setCreatedAt(now);
            roleOrgScopeMapper.insert(sc);
        }
        return new ArrayList<>(dedup);
    }

    /**
     * 全量替换指定角色的功能权限绑定，内置 ADMIN 角色自动保底角色授权入口权限。
     *
     * @param rawRoleCode 原始角色编码
     * @param permCodes   目标权限编码列表
     * @return 生效的权限编码列表
     */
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

        rolePermissionMapper.delete(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRolePermissionEntity::getRoleCode, roleCode)
        );
        OffsetDateTime now = OffsetDateTime.now();
        for (String perm : normalized) {
            SysRolePermissionEntity rp = new SysRolePermissionEntity();
            rp.setId(UuidV7Util.nextId());
            rp.setTenantId(DEFAULT_TENANT);
            rp.setRoleCode(roleCode);
            rp.setPermCode(perm);
            rp.setCreatedAt(now);
            rolePermissionMapper.insert(rp);
        }
        rolePermissionCacheService.evictRole(DEFAULT_TENANT, roleCode);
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
    @Transactional(rollbackFor = Exception.class)
    public List<String> updateRoleSkills(String rawRoleCode, List<String> skillNames, String operator) {
        String roleCode = normalizeRoleCode(rawRoleCode);
        ensureRoleExists(roleCode);

        roleSkillGrantMapper.delete(
                new LambdaQueryWrapper<SysRoleSkillGrantEntity>()
                        .eq(SysRoleSkillGrantEntity::getTenantId, DEFAULT_TENANT)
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
        String grantedBy = (operator != null && !operator.isBlank()) ? operator.trim() : "admin";
        OffsetDateTime now = OffsetDateTime.now();
        for (String skill : normalized) {
            SysRoleSkillGrantEntity grant = new SysRoleSkillGrantEntity();
            grant.setId(UuidV7Util.nextId());
            grant.setTenantId(DEFAULT_TENANT);
            grant.setRoleCode(roleCode);
            grant.setSkillName(skill);
            grant.setGrantedBy(grantedBy);
            grant.setCreatedAt(now);
            roleSkillGrantMapper.insert(grant);
        }
        return new ArrayList<>(normalized);
    }

    /**
     * 级联删除指定角色及其关联的用户角色、角色权限与技能授权记录（内置 ADMIN 角色不可删除）。
     *
     * @param rawRoleCode 原始角色编码
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteRole(String rawRoleCode) {
        String roleCode = normalizeRoleCode(rawRoleCode);
        if (BuiltInRoleConstants.ROLE_ADMIN.equals(roleCode)) {
            throw new IllegalArgumentException("内置系统管理员角色不可删除");
        }
        userAssignmentMapper.delete(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserAssignmentEntity::getRoleCode, roleCode)
        );
        roleOrgScopeMapper.delete(
                new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                        .eq(SysRoleOrgScopeEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRoleOrgScopeEntity::getRoleCode, roleCode)
        );
        rolePermissionMapper.delete(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRolePermissionEntity::getRoleCode, roleCode)
        );
        roleSkillGrantMapper.delete(
                new LambdaQueryWrapper<SysRoleSkillGrantEntity>()
                        .eq(SysRoleSkillGrantEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRoleSkillGrantEntity::getRoleCode, roleCode)
        );
        roleMapper.delete(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRoleEntity::getRoleCode, roleCode)
        );
        rolePermissionCacheService.evictRole(DEFAULT_TENANT, roleCode);
    }

    // ===================== 运行期鉴权查询 =====================

    /**
     * 解析指定角色集合是否包含管理员角色以及允许使用的去重技能白名单。
     *
     * @param rawRoles 原始角色编码列表
     * @return 技能白名单解析结果
     */
    public AllowedSkillsResult resolveAllowedSkills(List<String> rawRoles) {
        List<String> roles = normalizeRoles(rawRoles);
        if (roles.isEmpty()) {
            return new AllowedSkillsResult(List.of(), false, List.of());
        }
        Long adminCount = roleMapper.selectCount(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRoleEntity::getAdmin, true)
                        .in(SysRoleEntity::getRoleCode, roles)
        );
        boolean isAdmin = adminCount != null && adminCount > 0;

        List<String> allowedSkills = roleSkillGrantMapper.selectList(
                        new LambdaQueryWrapper<SysRoleSkillGrantEntity>()
                                .eq(SysRoleSkillGrantEntity::getTenantId, DEFAULT_TENANT)
                                .in(SysRoleSkillGrantEntity::getRoleCode, roles)
                                .orderByAsc(SysRoleSkillGrantEntity::getSkillName)
                ).stream()
                .map(SysRoleSkillGrantEntity::getSkillName)
                .distinct()
                .toList();
        return new AllowedSkillsResult(roles, isAdmin, allowedSkills);
    }

    /**
     * 汇总指定角色集合拥有的全部去重权限编码。
     *
     * @param rawRoles 原始角色编码列表
     * @return 去重后的权限编码列表
     */
    public List<String> resolvePermissionsForRoles(List<String> rawRoles) {
        List<String> roles = normalizeRoles(rawRoles);
        if (roles.isEmpty()) {
            return List.of();
        }
        return rolePermissionCacheService.getPermissionsForRoles(DEFAULT_TENANT, roles);
    }

    /**
     * 实时查询数据库校验请求头角色是否具备候选权限之一，无权时抛出 403 异常。
     *
     * @param rolesHeader         逗号分隔的角色编码请求头
     * @param requiredPermissions 允许放行的候选权限编码集合
     */
    public void requireAdminOrPermission(String rolesHeader, String... requiredPermissions) {
        List<String> roles = normalizeRoles(rolesHeader != null ? List.of(rolesHeader) : List.of());
        if (roles.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权执行此操作");
        }
        // 严格按数据库实时角色权限表校验（含 ADMIN 角色），确保在角色授权中取消权限后即时生效
        if (requiredPermissions != null && requiredPermissions.length > 0) {
            List<String> perms = resolvePermissionsForRoles(roles);
            for (String req : requiredPermissions) {
                if (req != null && !req.isBlank() && perms.contains(req)) {
                    return;
                }
            }
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "权限不足：当前角色缺少所需操作权限");
    }

    /**
     * 校验指定角色编码在默认租户下是否存在，不存在时抛出非法参数异常。
     *
     * @param roleCode 规范化后的角色编码
     */
    private void ensureRoleExists(String roleCode) {
        Long exists = roleMapper.selectCount(
                new LambdaQueryWrapper<SysRoleEntity>()
                        .eq(SysRoleEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRoleEntity::getRoleCode, roleCode)
        );
        if (exists == null || exists == 0) {
            throw new IllegalArgumentException("角色不存在: " + roleCode);
        }
    }

    /**
     * 校验非空并规范化单个角色编码为去空白大写形式。
     *
     * @param rawRoleCode 原始角色编码
     * @return 规范化后的角色编码
     */
    private String normalizeRoleCode(String rawRoleCode) {
        if (rawRoleCode == null || rawRoleCode.isBlank()) {
            throw new IllegalArgumentException("角色编码不能为空");
        }
        return rawRoleCode.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 拆分逗号分隔的角色编码列表，执行去空白、转大写与保序去重处理。
     *
     * @param rawRoles 原始角色编码列表
     * @return 规范化且去重后的角色编码列表
     */
    private List<String> normalizeRoles(List<String> rawRoles) {
        if (rawRoles == null || rawRoles.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String item : rawRoles) {
            if (item == null || item.isBlank()) continue;
            for (String part : item.split(",")) {
                if (!part.isBlank()) {
                    set.add(part.trim().toUpperCase(Locale.ROOT));
                }
            }
        }
        return new ArrayList<>(set);
    }
}
