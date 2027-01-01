package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.AuthScopeSnapshot;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.JwtTokenUtil;
import com.cudx.cloud.common.security.SecurityBaselineValidator;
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
import com.cudx.cloud.system.service.SystemAuthService;
import com.cudx.cloud.system.service.SystemMenuService;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemRoleService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.system.enums.SystemErrorCode;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 系统认证、用户会话、激活组织切换与完整用户画像服务实现。
 */
@Service
public class SystemAuthServiceImpl implements SystemAuthService {

    private static final String DEFAULT_TENANT = TenantConstants.DEFAULT_TENANT;
    private static final int MIN_PASSWORD_LENGTH = 6;

    private final SysUserMapper userMapper;
    private final SysUserAssignmentMapper userAssignmentMapper;
    private final SysOrgMapper orgMapper;
    private final SysRoleMapper roleMapper;
    private final SysRoleOrgScopeMapper roleOrgScopeMapper;
    private final SystemRoleService roleService;
    private final SystemMenuService menuService;
    private final SystemOrgService orgService;
    private final String jwtSecret;
    private final long tokenTtlSeconds;
    private Environment environment;
    private AuthScopeCacheService authScopeCacheService;

    /**
     * 构造方法，注入用户、组织、角色数据访问组件、关联领域服务与 JWT 配置。
     *
     * @param userMapper           用户数据访问接口
     * @param userAssignmentMapper 用户任职访问接口
     * @param orgMapper            组织机构访问接口
     * @param roleMapper           角色数据访问接口
     * @param roleOrgScopeMapper   角色自定义数据权限访问接口
     * @param roleService          角色与授权服务
     * @param menuService          菜单与权限树服务
     * @param orgService           组织机构管理服务
     * @param jwtSecret            JWT 签名密钥
     * @param tokenTtlSeconds      JWT 令牌有效期（秒）
     */
    public SystemAuthServiceImpl(
            SysUserMapper userMapper,
            SysUserAssignmentMapper userAssignmentMapper,
            SysOrgMapper orgMapper,
            SysRoleMapper roleMapper,
            SysRoleOrgScopeMapper roleOrgScopeMapper,
            SystemRoleService roleService,
            SystemMenuService menuService,
            SystemOrgService orgService,
            @Value("${cudx.auth.jwt-secret}") String jwtSecret,
            @Value("${cudx.auth.token-ttl-seconds:86400}") long tokenTtlSeconds
    ) {
        this.userMapper = userMapper;
        this.userAssignmentMapper = userAssignmentMapper;
        this.orgMapper = orgMapper;
        this.roleMapper = roleMapper;
        this.roleOrgScopeMapper = roleOrgScopeMapper;
        this.roleService = roleService;
        this.menuService = menuService;
        this.orgService = orgService;
        this.jwtSecret = jwtSecret;
        this.tokenTtlSeconds = tokenTtlSeconds;
    }

    /**
     * 可选注入 Spring 运行环境，用于生产环境禁止演示账号与默认弱密码登录。
     *
     * @param environment Spring 运行环境
     */
    @Autowired(required = false)
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    /**
     * 可选注入动态权限快照缓存服务，用于登录/切换组织预热与网关回源实时计算。
     *
     * @param authScopeCacheService 动态权限快照缓存服务
     */
    @Autowired(required = false)
    public void setAuthScopeCacheService(AuthScopeCacheService authScopeCacheService) {
        this.authScopeCacheService = authScopeCacheService;
    }

    /**
     * 校验用户名、账号状态与密码哈希，通过后签发 JWT 并返回用户画像。
     *
     * @param username 登录用户名
     * @param password 登录明文密码
     * @return 包含令牌与用户画像的登录结果
     */
    @Override
    public LoginResult login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            // 请输入用户名和密码
            throw BusinessException.of(SystemErrorCode.AUTH_CREDENTIALS_REQUIRED);
        }
        String trimmedUsername = username.trim();
        rejectProdDemoUsername(trimmedUsername);
        SysUserEntity user = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>().eq(SysUserEntity::getUsername, trimmedUsername)
        );
        if (user == null) {
            // 用户名或密码错误
            throw BusinessException.of(SystemErrorCode.AUTH_INVALID_CREDENTIALS);
        }
        if (!EnableStatus.isActive(user.getStatus())) {
            // 该账号已被禁用，请联系管理员
            throw BusinessException.of(SystemErrorCode.AUTH_ACCOUNT_DISABLED);
        }
        rejectProdDefaultDemoPassword(user);
        if (!PasswordHashUtil.matches(password, user.getPasswordHash())) {
            // 用户名或密码错误
            throw BusinessException.of(SystemErrorCode.AUTH_INVALID_CREDENTIALS);
        }

        UserProfile profile = buildUserProfile(user, null, false);
        String tenantId = user.getTenantId() != null ? user.getTenantId() : DEFAULT_TENANT;
        String token = JwtTokenUtil.generateToken(new JwtTokenUtil.JwtIssueRequest(
                jwtSecret,
                user.getId().toString(),
                profile.username(),
                profile.nickname(),
                tenantId,
                profile.roles(),
                profile.permissions(),
                profile.isAdmin(),
                tokenTtlSeconds,
                profile.activeOrgId() != null ? profile.activeOrgId().toString() : "",
                profile.activeOrgCode() != null ? profile.activeOrgCode() : "",
                profile.dataScope(),
                profile.allowedOrgIds() != null
                        ? profile.allowedOrgIds().stream().map(UUID::toString).toList()
                        : List.of()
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
            // 用户名不能为空
            throw BusinessException.of(SystemErrorCode.AUTH_USERNAME_REQUIRED);
        }
        String trimmedUsername = username.trim();
        rejectProdDemoUsername(trimmedUsername);
        SysUserEntity user = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>().eq(SysUserEntity::getUsername, trimmedUsername)
        );
        if (user == null) {
            // 用户不存在
            throw BusinessException.of(SystemErrorCode.USER_NOT_FOUND);
        }
        rejectProdDefaultDemoPassword(user);
        return toUserAuthDetails(user, buildUserProfile(user, null, false));
    }

    /**
     * 生产环境禁止使用内置演示账号（{@code dev} / {@code guest}）认证。
     *
     * @param username 登录用户名
     */
    private void rejectProdDemoUsername(String username) {
        if (!SecurityBaselineValidator.isProdEnvironment(environment)) {
            return;
        }
        if (SecurityBaselineValidator.DEMO_USERNAMES.contains(username.toLowerCase(java.util.Locale.ROOT))) {
            // 生产环境已禁止使用内置演示账号登录，请使用正式分配账号
            throw BusinessException.of(SystemErrorCode.AUTH_DEMO_ACCOUNT_FORBIDDEN_IN_PROD);
        }
    }

    /**
     * 生产环境禁止仍处于默认演示初始密码（如 {@code admin123}）的账号直接登录。
     *
     * @param user 数据库用户实体
     */
    private void rejectProdDefaultDemoPassword(SysUserEntity user) {
        if (!SecurityBaselineValidator.isProdEnvironment(environment) || user == null || user.getPasswordHash() == null) {
            return;
        }
        for (String defaultPassword : SecurityBaselineValidator.DEMO_DEFAULT_PASSWORDS) {
            if (PasswordHashUtil.matches(defaultPassword, user.getPasswordHash())) {
                // 生产环境禁止使用默认演示密码登录，请先重置为高强度密码
                throw BusinessException.of(SystemErrorCode.AUTH_DEMO_PASSWORD_FORBIDDEN_IN_PROD);
            }
        }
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
            // 未登录
            throw BusinessException.of(SystemErrorCode.AUTH_NOT_LOGGED_IN);
        }
        SysUserEntity user = userMapper.selectById(userId);
        if (user == null) {
            // 用户不存在
            throw BusinessException.of(SystemErrorCode.USER_NOT_FOUND);
        }
        if (!EnableStatus.isActive(user.getStatus())) {
            // 该账号已被禁用，请联系管理员
            throw BusinessException.of(SystemErrorCode.AUTH_ACCOUNT_DISABLED);
        }
        UserProfile profile = buildUserProfile(user, targetOrgId, strict && targetOrgId != null);
        if (strict && profile.activeOrgId() != null) {
            persistLastActiveOrg(user, profile.activeOrgId());
        }
        return toUserAuthDetails(user, profile);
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
        return buildUserProfile(requireActiveUser(userIdStr), activeOrgId, false);
    }

    /**
     * 加载并校验当前身份对应的有效用户。
     *
     * @param userIdStr 用户标识
     * @return 已校验状态的用户记录
     */
    private SysUserEntity requireActiveUser(String userIdStr) {
        if (userIdStr == null || userIdStr.isBlank()) {
            // 未登录
            throw BusinessException.of(SystemErrorCode.AUTH_NOT_LOGGED_IN);
        }
        UUID userId;
        try {
            userId = UUID.fromString(userIdStr.trim());
        } catch (IllegalArgumentException ex) {
            // 无效的用户身份
            throw BusinessException.of(SystemErrorCode.AUTH_INVALID_USER_IDENTITY);
        }
        SysUserEntity user = userMapper.selectById(userId);
        if (user == null) {
            // 用户不存在或已删除
            throw BusinessException.of(SystemErrorCode.AUTH_USER_NOT_FOUND_OR_DELETED);
        }
        if (!EnableStatus.isActive(user.getStatus())) {
            // 该账号已被禁用，请联系管理员
            throw BusinessException.of(SystemErrorCode.AUTH_ACCOUNT_DISABLED);
        }
        return user;
    }

    /**
     * 基于数据库最新角色与权限重新签发当前用户的 JWT 令牌。
     *
     * @param userIdStr 用户 ID 字符串
     * @return 包含新令牌与最新用户画像的登录结果
     */
    @Override
    public LoginResult refreshSession(String userIdStr) {
        // 续签使用同一条已校验记录，避免二次查询缺失时将原租户身份误归到默认租户。
        SysUserEntity user = requireActiveUser(userIdStr);
        UserProfile profile = buildUserProfile(user, null, false);
        String tenantId = (user.getTenantId() != null && !user.getTenantId().isBlank())
                ? user.getTenantId().trim()
                : DEFAULT_TENANT;
        String token = JwtTokenUtil.generateToken(new JwtTokenUtil.JwtIssueRequest(
                jwtSecret,
                profile.id().toString(),
                profile.username(),
                profile.nickname(),
                tenantId,
                profile.roles(),
                profile.permissions(),
                profile.isAdmin(),
                tokenTtlSeconds,
                profile.activeOrgId() != null ? profile.activeOrgId().toString() : "",
                profile.activeOrgCode() != null ? profile.activeOrgCode() : "",
                profile.dataScope(),
                profile.allowedOrgIds() != null
                        ? profile.allowedOrgIds().stream().map(UUID::toString).toList()
                        : List.of()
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
    @Override
    public void changePassword(String userIdStr, String oldPassword, String newPassword) {
        if (oldPassword == null || oldPassword.isBlank() || newPassword == null || newPassword.length() < MIN_PASSWORD_LENGTH) {
            // 新密码长度不能少于 6 位
            throw BusinessException.of(SystemErrorCode.AUTH_NEW_PASSWORD_TOO_SHORT);
        }
        UUID userId = UUID.fromString(userIdStr.trim());
        SysUserEntity user = userMapper.selectById(userId);
        if (user == null) {
            // 用户不存在
            throw BusinessException.of(SystemErrorCode.USER_NOT_FOUND);
        }
        if (!PasswordHashUtil.matches(oldPassword, user.getPasswordHash())) {
            // 原密码不正确
            throw BusinessException.of(SystemErrorCode.AUTH_OLD_PASSWORD_INCORRECT);
        }
        userMapper.update(
                new LambdaUpdateWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getId, userId)
                        .set(SysUserEntity::getPasswordHash, PasswordHashUtil.hash(newPassword))
                        .set(SysUserEntity::getUpdatedAt, OffsetDateTime.now())
        );
    }

    /**
     * 持久化用户的上次激活组织 ID（仅在值发生变化时执行局部更新）。
     *
     * @param user        用户实体
     * @param activeOrgId 新的激活组织 ID（可为 {@code null}）
     */
    private void persistLastActiveOrg(SysUserEntity user, UUID activeOrgId) {
        if (Objects.equals(user.getLastActiveOrgId(), activeOrgId)) {
            return;
        }
        userMapper.update(
                new LambdaUpdateWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getId, user.getId())
                        .set(SysUserEntity::getLastActiveOrgId, activeOrgId)
                        .set(SysUserEntity::getUpdatedAt, OffsetDateTime.now())
        );
        user.setLastActiveOrgId(activeOrgId);
    }

    /**
     * 按租户、用户 ID 与会话激活组织实时解析最新权威权限快照，并将结果写入 Redis 供网关复用。
     *
     * @param tenantId    租户标识
     * @param userId      用户主键 ID
     * @param activeOrgId 会话绑定的激活组织 ID（非空时严格校验用户仍在该启用组织任职）
     * @return 最新权威权限快照（账号禁用/删除或组织任职撤除时返回 {@code active=false} 失效快照）
     */
    @Override
    public AuthScopeSnapshot resolveAuthScopeSnapshot(String tenantId, UUID userId, UUID activeOrgId) {
        String normalizedTenant = AuthScopeCacheConstants.normalizeTenant(tenantId);
        String version = authScopeCacheService != null
                ? authScopeCacheService.currentVersion(normalizedTenant, userId)
                : AuthScopeCacheConstants.composeVersion(null, null);
        if (userId == null) {
            return AuthScopeSnapshot.revoked(version);
        }
        SysUserEntity user = userMapper.selectById(userId);
        if (user == null || !EnableStatus.isActive(user.getStatus())) {
            AuthScopeSnapshot revoked = AuthScopeSnapshot.revoked(version);
            cacheSnapshotIfAvailable(normalizedTenant, userId, activeOrgId, revoked);
            return revoked;
        }
        String userTenant = AuthScopeCacheConstants.normalizeTenant(user.getTenantId());
        if (!userTenant.equals(normalizedTenant)) {
            AuthScopeSnapshot revoked = AuthScopeSnapshot.revoked(version);
            cacheSnapshotIfAvailable(normalizedTenant, userId, activeOrgId, revoked);
            return revoked;
        }
        UserProfile profile;
        try {
            profile = buildUserProfile(user, activeOrgId, activeOrgId != null);
        } catch (BusinessException ex) {
            AuthScopeSnapshot revoked = AuthScopeSnapshot.revoked(version);
            cacheSnapshotIfAvailable(normalizedTenant, userId, activeOrgId, revoked);
            return revoked;
        }
        AuthScopeSnapshot snapshot = toAuthScopeSnapshot(normalizedTenant, version, profile);
        cacheSnapshotIfAvailable(normalizedTenant, userId, activeOrgId, snapshot);
        return snapshot;
    }

    /**
     * 将用户实体与画像组装为内部认证详情快照，并顺手预热动态权限快照缓存与大组织引用缓存。
     *
     * @param user    用户实体
     * @param profile 用户完整画像
     * @return 内部认证详情
     */
    private UserAuthDetails toUserAuthDetails(SysUserEntity user, UserProfile profile) {
        String tenantId = user.getTenantId() != null ? user.getTenantId() : DEFAULT_TENANT;
        if (authScopeCacheService != null) {
            String version = authScopeCacheService.currentVersion(tenantId, user.getId());
            AuthScopeSnapshot snapshot = toAuthScopeSnapshot(tenantId, version, profile);
            authScopeCacheService.cacheSnapshot(tenantId, user.getId(), profile.activeOrgId(), snapshot);
        }
        return new UserAuthDetails(
                user.getId(),
                tenantId,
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
     * 将用户画像转换为可写入 Redis 的权威权限快照；若允许访问组织数超内联阈值则同步生成内容寻址引用。
     *
     * @param tenantId 租户标识
     * @param version  复合权限版本号
     * @param profile  用户完整画像
     * @return 权威权限快照
     */
    private AuthScopeSnapshot toAuthScopeSnapshot(String tenantId, String version, UserProfile profile) {
        List<String> allowedOrgs = profile.allowedOrgIds() != null
                ? profile.allowedOrgIds().stream().map(UUID::toString).toList()
                : List.of();
        String allowedOrgRef = "";
        if (allowedOrgs.size() > AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS) {
            allowedOrgRef = authScopeCacheService != null
                    ? authScopeCacheService.storeOrgSetIfLarge(tenantId, allowedOrgs)
                    : AuthScopeCacheConstants.computeOrgSetRef(allowedOrgs);
        }
        return new AuthScopeSnapshot(
                version,
                true,
                profile.isAdmin(),
                profile.activeOrgId() != null ? profile.activeOrgId().toString() : "",
                profile.activeOrgCode() != null ? profile.activeOrgCode() : "",
                profile.dataScope() != null ? profile.dataScope() : DataScopeType.SELF.name(),
                allowedOrgs,
                allowedOrgRef,
                profile.roles() != null ? profile.roles() : List.of(),
                profile.permissions() != null ? profile.permissions() : List.of()
        );
    }

    /**
     * 若权限快照缓存服务已装配，则将权限快照写入 Redis 供网关实时复用。
     *
     * @param tenantId    租户标识
     * @param userId      用户主键 ID
     * @param activeOrgId 激活组织 ID
     * @param snapshot    权限快照对象
     */
    private void cacheSnapshotIfAvailable(
            String tenantId,
            UUID userId,
            UUID activeOrgId,
            AuthScopeSnapshot snapshot
    ) {
        if (authScopeCacheService != null) {
            authScopeCacheService.cacheSnapshot(tenantId, userId, activeOrgId, snapshot);
        }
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
                // 无权切换至未任职或已停用的组织
                throw BusinessException.of(SystemErrorCode.AUTH_ORG_SWITCH_FORBIDDEN);
            }
            persistLastActiveOrg(user, null);
            return buildEmptyOrgUserProfile(user);
        }

        Set<UUID> orgIds = rawAssignments.stream()
                .map(SysUserAssignmentEntity::getOrgId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<UUID, SysOrgEntity> activeOrgMap = new LinkedHashMap<>();
        for (SysOrgEntity org : orgMapper.selectBatchIds(orgIds)) {
            if (EnableStatus.isActive(org.getStatus())) {
                activeOrgMap.put(org.getId(), org);
            }
        }
        if (activeOrgMap.isEmpty()) {
            if (strictMatch) {
                // 无权切换至未任职或已停用的组织
                throw BusinessException.of(SystemErrorCode.AUTH_ORG_SWITCH_FORBIDDEN);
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
        for (Map.Entry<UUID, List<SysUserAssignmentEntity>> entry : byOrg.entrySet()) {
            UUID oid = entry.getKey();
            SysOrgEntity org = activeOrgMap.get(oid);
            List<SysUserAssignmentEntity> list = entry.getValue();
            boolean isPrimary = list.stream().anyMatch(a -> Boolean.TRUE.equals(a.getPrimary()));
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
            // 无权切换至未任职或已停用的组织
            throw BusinessException.of(SystemErrorCode.AUTH_ORG_SWITCH_FORBIDDEN);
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

        SystemRoleService.AllowedSkillsResult skillScope = roleService.resolveAllowedSkills(activeRoles);
        List<String> permissions = roleService.resolvePermissionsForRoles(activeRoles);
        List<SystemMenuService.MenuTreeNode> menus = menuService.resolveAuthorizedMenuTree(permissions, skillScope.isAdmin());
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
     *
     * @param tenantId    租户 ID
     * @param activeOrgId 当前激活组织 ID
     * @param activeRoles 当前激活组织下的角色编码列表
     * @param isAdmin     是否包含管理员角色
     * @return 合并后的数据权限范围与允许组织列表
     */
    private ResolvedDataScope resolveDataScope(
            String tenantId,
            UUID activeOrgId,
            List<String> activeRoles,
            boolean isAdmin
    ) {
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

        // 多角色数据权限取最宽范围（优先级数值越小越宽：ALL < CUSTOM/ORG_AND_CHILD/ORG < SELF）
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
            allowedOrgs.addAll(orgService.resolveOrgSubtreeIds(tenantId, activeOrgId));
        }
        if (!customRoleCodes.isEmpty()) {
            List<SysRoleOrgScopeEntity> customScopes = roleOrgScopeMapper.selectList(
                    new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                            .eq(SysRoleOrgScopeEntity::getTenantId, tenantId)
                            .in(SysRoleOrgScopeEntity::getRoleCode, customRoleCodes)
            );
            Set<UUID> rawCustomOrgIds = new LinkedHashSet<>();
            for (SysRoleOrgScopeEntity sc : customScopes) {
                if (sc.getOrgId() != null) {
                    rawCustomOrgIds.add(sc.getOrgId());
                }
            }
            if (!rawCustomOrgIds.isEmpty()) {
                for (SysOrgEntity org : orgMapper.selectBatchIds(rawCustomOrgIds)) {
                    if (org != null
                            && Objects.equals(tenantId, org.getTenantId())
                            && EnableStatus.isActive(org.getStatus())) {
                        allowedOrgs.add(org.getId());
                    }
                }
            }
        }
        if (bestScope == DataScopeType.SELF) {
            return new ResolvedDataScope(DataScopeType.SELF, List.of());
        }
        if (allowedOrgs.isEmpty()) {
            // 纯 CUSTOM 角色的所有自定义组织均停用时保留 CUSTOM + 空集合（不降级为 SELF），
            // 确保列表/单条访问仍允许既有规则下的本人记录，同时拒绝依赖该空集合的组织管理
            if (bestScope == DataScopeType.CUSTOM) {
                return new ResolvedDataScope(DataScopeType.CUSTOM, List.of());
            }
            return new ResolvedDataScope(DataScopeType.SELF, List.of());
        }
        return new ResolvedDataScope(bestScope, new ArrayList<>(allowedOrgs));
    }
}
