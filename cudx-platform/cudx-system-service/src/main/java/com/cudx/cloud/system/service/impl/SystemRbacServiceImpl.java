package com.cudx.cloud.system.service.impl;

import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AuditReporter;
import com.cudx.cloud.common.security.JwtTokenUtil;
import com.cudx.cloud.system.dto.UserPageQuery;
import com.cudx.cloud.system.entity.SysPermissionEntity;
import com.cudx.cloud.system.entity.SysRoleEntity;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.entity.SysRoleSkillGrantEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.entity.SysUserRoleEntity;
import com.cudx.cloud.system.mapper.SysPermissionMapper;
import com.cudx.cloud.system.mapper.SysRoleMapper;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.mapper.SysRoleSkillGrantMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import com.cudx.cloud.system.mapper.SysUserRoleMapper;
import com.cudx.cloud.system.security.PasswordHashUtil;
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

    private static final String DEFAULT_TENANT = "default";

    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysPermissionMapper permissionMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysRolePermissionMapper rolePermissionMapper;
    private final SysRoleSkillGrantMapper roleSkillGrantMapper;
    private final UserNameCacheService userNameCacheService;
    private final AuditReporter auditReporter;
    private final String jwtSecret;
    private final long tokenTtlSeconds;

    /**
     * 构造方法，注入用户、角色、权限及关联数据访问组件与 JWT 配置。
     *
     * @param userMapper           系统用户 Mapper
     * @param roleMapper           系统角色 Mapper
     * @param permissionMapper     菜单权限 Mapper
     * @param userRoleMapper       用户角色关联 Mapper
     * @param rolePermissionMapper 角色权限关联 Mapper
     * @param roleSkillGrantMapper 角色技能授权 Mapper
     * @param userNameCacheService 用户名称缓存服务
     * @param auditReporter        数据变更审计上报器
     * @param jwtSecret            JWT 签名密钥
     * @param tokenTtlSeconds      JWT 令牌有效期（秒）
     */
    public SystemRbacServiceImpl(
            SysUserMapper userMapper,
            SysRoleMapper roleMapper,
            SysPermissionMapper permissionMapper,
            SysUserRoleMapper userRoleMapper,
            SysRolePermissionMapper rolePermissionMapper,
            SysRoleSkillGrantMapper roleSkillGrantMapper,
            UserNameCacheService userNameCacheService,
            AuditReporter auditReporter,
            @Value("${cudx.auth.jwt-secret}") String jwtSecret,
            @Value("${cudx.auth.token-ttl-seconds:86400}") long tokenTtlSeconds
    ) {
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.permissionMapper = permissionMapper;
        this.userRoleMapper = userRoleMapper;
        this.rolePermissionMapper = rolePermissionMapper;
        this.roleSkillGrantMapper = roleSkillGrantMapper;
        this.userNameCacheService = userNameCacheService;
        this.auditReporter = auditReporter;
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
        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该账号已被禁用，请联系管理员");
        }
        if (!PasswordHashUtil.matches(password, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }

        UserProfile profile = buildUserProfile(user);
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
     * 按用户名查询用户认证凭据与角色权限快照（供 {@code cudx-auth-service} 内部调用）。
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
        UserProfile profile = buildUserProfile(user);
        return new UserAuthDetails(
                user.getId(),
                user.getTenantId() != null ? user.getTenantId() : DEFAULT_TENANT,
                user.getUsername(),
                user.getNickname(),
                user.getEmail(),
                user.getPasswordHash(),
                user.getStatus(),
                profile.isAdmin(),
                profile.roles(),
                profile.permissions()
        );
    }

    /**
     * 根据用户 ID 字符串查询有效用户并组装完整用户画像。
     *
     * @param userIdStr 用户 ID 字符串
     * @return 用户完整画像
     */
    public UserProfile getUserProfile(String userIdStr) {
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
        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "账号已被禁用");
        }
        return buildUserProfile(user);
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
     * 汇总用户绑定的角色、权限、允许使用的技能白名单及动态菜单树，构建用户画像。
     *
     * @param user 系统用户实体
     * @return 用户完整画像
     */
    private UserProfile buildUserProfile(SysUserEntity user) {
        List<String> roles = userRoleMapper.selectList(
                        new LambdaQueryWrapper<SysUserRoleEntity>()
                                .eq(SysUserRoleEntity::getTenantId, DEFAULT_TENANT)
                                .eq(SysUserRoleEntity::getUserId, user.getId())
                                .orderByAsc(SysUserRoleEntity::getRoleCode)
                ).stream()
                .map(SysUserRoleEntity::getRoleCode)
                .toList();

        AllowedSkillsResult skillScope = resolveAllowedSkills(roles);
        List<String> permissions = resolvePermissionsForRoles(roles);
        List<MenuTreeNode> menus = resolveAuthorizedMenuTree(permissions, skillScope.isAdmin());

        return new UserProfile(
                user.getId(),
                user.getUsername(),
                user.getNickname(),
                user.getEmail() != null ? user.getEmail() : "",
                user.getStatus(),
                skillScope.isAdmin(),
                roles,
                permissions,
                skillScope.skillNames(),
                menus
        );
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
     * 按关键字、状态与角色筛选条件分页查询用户列表。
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
        int safePageNum = Math.max(1, q.getPageNum());
        int safePageSize = Math.min(100, Math.max(1, q.getPageSize()));

        Set<UUID> roleFilteredUserIds = null;
        if (roleCode != null && !roleCode.isBlank()) {
            String normalizedRole = roleCode.trim().toUpperCase(Locale.ROOT);
            List<SysUserRoleEntity> matches = userRoleMapper.selectList(
                    new LambdaQueryWrapper<SysUserRoleEntity>()
                            .eq(SysUserRoleEntity::getTenantId, DEFAULT_TENANT)
                            .eq(SysUserRoleEntity::getRoleCode, normalizedRole)
            );
            roleFilteredUserIds = matches.stream()
                    .map(SysUserRoleEntity::getUserId)
                    .collect(java.util.stream.Collectors.toSet());
            if (roleFilteredUserIds.isEmpty()) {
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
        if (roleFilteredUserIds != null) {
            wrapper.in(SysUserEntity::getId, roleFilteredUserIds);
        }
        wrapper.orderByDesc(SysUserEntity::getCreatedAt);

        Page<SysUserEntity> page = userMapper.selectPage(new Page<>(safePageNum, safePageSize), wrapper);
        List<UserItem> items = assembleUserItems(page.getRecords());
        return PageResult.of(items, page.getTotal(), page.getCurrent(), page.getSize());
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
     * 批量查询用户实体对应的角色绑定并组装为 {@link UserItem} 列表。
     *
     * @param userEntities 用户实体列表
     * @return 组装后的用户展示项列表
     */
    private List<UserItem> assembleUserItems(List<SysUserEntity> userEntities) {
        if (userEntities == null || userEntities.isEmpty()) {
            return List.of();
        }
        List<UUID> userIds = userEntities.stream().map(SysUserEntity::getId).toList();
        List<SysUserRoleEntity> userRoles = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRoleEntity>()
                        .eq(SysUserRoleEntity::getTenantId, DEFAULT_TENANT)
                        .in(SysUserRoleEntity::getUserId, userIds)
                        .orderByAsc(SysUserRoleEntity::getRoleCode)
        );
        Map<UUID, List<String>> roleMap = new HashMap<>();
        for (SysUserRoleEntity ur : userRoles) {
            roleMap.computeIfAbsent(ur.getUserId(), k -> new ArrayList<>()).add(ur.getRoleCode());
        }

        List<UserItem> result = new ArrayList<>(userEntities.size());
        for (SysUserEntity u : userEntities) {
            result.add(new UserItem(
                    u.getId(),
                    u.getUsername(),
                    u.getNickname(),
                    u.getEmail() != null ? u.getEmail() : "",
                    u.getStatus(),
                    roleMap.getOrDefault(u.getId(), List.of()),
                    u.getCreatedAt() != null ? u.getCreatedAt().toString() : ""
            ));
        }
        return result;
    }

    /**
     * 校验参数并创建系统用户，同时绑定初始角色、刷新名称缓存并上报审计日志。
     *
     * @param cmd 新增用户命令
     * @return 新创建的用户展示项
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserItem createUser(CreateUserCommand cmd) {
        String username = cmd.username();
        String password = cmd.password();
        String nickname = cmd.nickname();
        String email = cmd.email();
        List<String> roleCodes = cmd.roleCodes();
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
        entity.setStatus("ACTIVE");
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        userMapper.insert(entity);
        userNameCacheService.putUserName(entity.getId(), entity.getNickname());

        List<String> assignedRoles = updateUserRoles(entity.getId(), roleCodes);
        Map<String, Object> afterUser = toUserSnapshot(entity, assignedRoles);
        auditReporter.recordDataChange(new AuditReporter.DataChangeCommand(
                "system", "sys_user", entity.getId().toString(),
                "CREATE", null, afterUser, "新增用户", null));
        return new UserItem(
                entity.getId(), normalizedUsername, entity.getNickname(),
                entity.getEmail(), "ACTIVE", assignedRoles, now.toString()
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
        String effectiveStatus = (status != null && !status.isBlank()) ? status.trim().toUpperCase(Locale.ROOT) : "ACTIVE";
        if (!"ACTIVE".equals(effectiveStatus) && !"DISABLED".equals(effectiveStatus)) {
            throw new IllegalArgumentException("非法账号状态: " + status);
        }
        if ("admin".equalsIgnoreCase(existing.getUsername()) && !"ACTIVE".equals(effectiveStatus)) {
            throw new IllegalArgumentException("内置系统管理员账号不可禁用");
        }

        LambdaUpdateWrapper<SysUserEntity> wrapper = new LambdaUpdateWrapper<SysUserEntity>()
                .eq(SysUserEntity::getTenantId, DEFAULT_TENANT)
                .eq(SysUserEntity::getId, userId)
                .set(SysUserEntity::getEmail, email != null ? email.trim() : "")
                .set(SysUserEntity::getStatus, effectiveStatus)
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
        SysUserEntity updated = userMapper.selectById(userId);
        Map<String, Object> beforeSnap = toUserSnapshot(existing, null);
        Map<String, Object> afterSnap = toUserSnapshot(updated, null);
        if (newPassword != null && !newPassword.isBlank()) {
            afterSnap.put("password", newPassword);
        }
        auditReporter.recordDataChange(new AuditReporter.DataChangeCommand(
                "system", "sys_user", userId.toString(),
                "UPDATE", beforeSnap, afterSnap, "编辑用户信息", null));
    }

    /**
     * 将用户实体及可选角色列表转换为用于审计日志记录的字段快照。
     *
     * @param u     系统用户实体
     * @param roles 关联角色列表（为空时不写入快照）
     * @return 关键业务字段快照 Map，实体为空时返回 {@code null}
     */
    private Map<String, Object> toUserSnapshot(SysUserEntity u, List<String> roles) {
        if (u == null) return null;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("username", u.getUsername());
        map.put("nickname", u.getNickname());
        map.put("email", u.getEmail());
        map.put("status", u.getStatus());
        if (roles != null) {
            map.put("roles", roles);
        }
        return map;
    }

    /**
     * 全量替换指定用户绑定的角色集合，内置管理员账号强制保留 ADMIN 角色。
     *
     * @param userId    用户 ID
     * @param roleCodes 目标角色编码列表
     * @return 规范化后生效的角色编码列表
     */
    @Transactional(rollbackFor = Exception.class)
    public List<String> updateUserRoles(UUID userId, List<String> roleCodes) {
        SysUserEntity existing = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserEntity::getId, userId)
        );
        if (existing == null) {
            throw new IllegalArgumentException("用户不存在");
        }
        List<String> normalized = normalizeRoles(roleCodes);
        if ("admin".equalsIgnoreCase(existing.getUsername()) && !normalized.contains("ADMIN")) {
            throw new IllegalArgumentException("内置系统管理员账号必须保留 ADMIN 角色");
        }

        userRoleMapper.delete(
                new LambdaQueryWrapper<SysUserRoleEntity>()
                        .eq(SysUserRoleEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserRoleEntity::getUserId, userId)
        );
        OffsetDateTime now = OffsetDateTime.now();
        for (String rc : normalized) {
            ensureRoleExists(rc);
            SysUserRoleEntity ur = new SysUserRoleEntity();
            ur.setId(UuidV7Util.nextId());
            ur.setTenantId(DEFAULT_TENANT);
            ur.setUserId(userId);
            ur.setRoleCode(rc);
            ur.setCreatedAt(now);
            userRoleMapper.insert(ur);
        }
        return normalized;
    }

    /**
     * 删除指定用户及其角色绑定并清理名称缓存（禁止删除当前登录账号和内置管理员账号）。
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
        if ("admin".equalsIgnoreCase(existing.getUsername())) {
            throw new IllegalArgumentException("内置系统管理员账号不可删除");
        }
        userRoleMapper.delete(
                new LambdaQueryWrapper<SysUserRoleEntity>()
                        .eq(SysUserRoleEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserRoleEntity::getUserId, userId)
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
            if (!"ACTIVE".equalsIgnoreCase(r.getStatus())) continue;
            if (!"BUTTON".equalsIgnoreCase(r.getPermType())) continue;
            if (grantedSet.contains(r.getPermCode())) {
                String pCode = r.getParentCode() != null ? r.getParentCode() : "";
                buttonsByParent.computeIfAbsent(pCode, k -> new ArrayList<>()).add(r.getPermCode());
            }
        }

        Set<String> visibleMenuCodes = new LinkedHashSet<>();
        for (SysPermissionEntity r : allRows) {
            if (!"ACTIVE".equalsIgnoreCase(r.getStatus()) || Boolean.FALSE.equals(r.getVisible())) continue;
            if ("BUTTON".equalsIgnoreCase(r.getPermType())) continue;
            if (grantedSet.contains(r.getPermCode())) {
                visibleMenuCodes.add(r.getPermCode());
                String parent = r.getParentCode();
                while (parent != null && !parent.isBlank() && byCode.containsKey(parent)) {
                    SysPermissionEntity pRow = byCode.get(parent);
                    if (!"ACTIVE".equalsIgnoreCase(pRow.getStatus())) break;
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
        String path = routePath != null ? routePath.trim() : "";
        String comp = component != null ? component.trim() : "";
        String iconName = icon != null ? icon.trim() : "";

        if ("MENU".equals(permType) && path.isBlank()) {
            throw new IllegalArgumentException("菜单类型必须填写路由路径（如 /analytics）");
        }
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
        entity.setIcon(iconName);
        entity.setStatus(status);
        entity.setCreatedAt(now);
        permissionMapper.insert(entity);

        // 自动赋权给内置 ADMIN 角色，方便管理员立即看到新建菜单
        Long adminBound = rolePermissionMapper.selectCount(
                new LambdaQueryWrapper<SysRolePermissionEntity>()
                        .eq(SysRolePermissionEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysRolePermissionEntity::getRoleCode, "ADMIN")
                        .eq(SysRolePermissionEntity::getPermCode, permCode)
        );
        if (adminBound == null || adminBound == 0) {
            SysRolePermissionEntity rp = new SysRolePermissionEntity();
            rp.setId(UuidV7Util.nextId());
            rp.setTenantId(DEFAULT_TENANT);
            rp.setRoleCode("ADMIN");
            rp.setPermCode(permCode);
            rp.setCreatedAt(now);
            rolePermissionMapper.insert(rp);
        }

        return new MenuTreeNode(entity.getId(), permCode, entity.getPermName(), permType, pCode, path, comp, iconName, visible, status, sortOrder, List.of(), List.of());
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
        String path = routePath != null ? routePath.trim() : "";
        String comp = component != null ? component.trim() : "";
        String iconName = icon != null ? icon.trim() : "";

        permissionMapper.update(
                null,
                new LambdaUpdateWrapper<SysPermissionEntity>()
                        .eq(SysPermissionEntity::getId, id)
                        .set(SysPermissionEntity::getPermName, permName.trim())
                        .set(SysPermissionEntity::getPermType, permType)
                        .set(SysPermissionEntity::getParentCode, pCode)
                        .set(SysPermissionEntity::getRoutePath, path)
                        .set(SysPermissionEntity::getComponent, comp)
                        .set(SysPermissionEntity::getIcon, iconName)
                        .set(SysPermissionEntity::getVisible, visible)
                        .set(SysPermissionEntity::getStatus, status)
                        .set(SysPermissionEntity::getSortOrder, sortOrder)
        );

        return new MenuTreeNode(id, existing.getPermCode(), permName.trim(), permType, pCode, path, comp, iconName, visible, status, sortOrder, List.of(), List.of());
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
            if (!includeButtonsAsChildren && "BUTTON".equalsIgnoreCase(r.getPermType())) {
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
                row.getIcon() != null ? row.getIcon() : "",
                !Boolean.FALSE.equals(row.getVisible()),
                row.getStatus() != null ? row.getStatus() : "ACTIVE",
                row.getSortOrder() != null ? row.getSortOrder() : 0,
                buttons,
                children
        );
    }

    /**
     * 校验并规范化菜单权限节点类型，仅允许 {@code DIR}、{@code MENU} 或 {@code BUTTON}。
     *
     * @param raw 原始类型字符串
     * @return 规范化后的大写类型字符串
     */
    private String normalizeMenuType(String raw) {
        String t = (raw != null && !raw.isBlank()) ? raw.trim().toUpperCase(Locale.ROOT) : "MENU";
        if (!"DIR".equals(t) && !"MENU".equals(t) && !"BUTTON".equals(t)) {
            throw new IllegalArgumentException("仅支持 DIR（目录）、MENU（菜单）、BUTTON（按钮）类型");
        }
        return t;
    }

    /**
     * 校验并规范化启用状态，仅允许 {@code ACTIVE} 或 {@code DISABLED}。
     *
     * @param raw 原始状态字符串
     * @return 规范化后的大写状态字符串
     */
    private String normalizeStatus(String raw) {
        String s = (raw != null && !raw.isBlank()) ? raw.trim().toUpperCase(Locale.ROOT) : "ACTIVE";
        if (!"ACTIVE".equals(s) && !"DISABLED".equals(s)) {
            throw new IllegalArgumentException("非法状态: " + raw);
        }
        return s;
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

        List<RoleItem> result = new ArrayList<>();
        for (SysRoleEntity r : roleEntities) {
            result.add(new RoleItem(
                    r.getId(),
                    r.getRoleCode(),
                    r.getRoleName(),
                    r.getDescription() != null ? r.getDescription() : "",
                    Boolean.TRUE.equals(r.getAdmin()),
                    permMap.getOrDefault(r.getRoleCode(), List.of()),
                    skillMap.getOrDefault(r.getRoleCode(), List.of())
            ));
        }
        return result;
    }

    /**
     * 创建新角色并默认授予基础对话菜单权限。
     *
     * @param rawRoleCode 原始角色编码
     * @param roleName    角色名称
     * @param description 角色描述
     * @return 新创建的角色信息
     */
    @Transactional(rollbackFor = Exception.class)
    public RoleItem createRole(String rawRoleCode, String roleName, String description) {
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

        OffsetDateTime now = OffsetDateTime.now();
        SysRoleEntity entity = new SysRoleEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(DEFAULT_TENANT);
        entity.setRoleCode(roleCode);
        entity.setRoleName(roleName.trim());
        entity.setDescription(description != null ? description.trim() : "");
        entity.setAdmin(false);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        roleMapper.insert(entity);

        // 新建角色默认授予基础对话菜单权限，避免登录后空白
        SysRolePermissionEntity defaultPerm = new SysRolePermissionEntity();
        defaultPerm.setId(UuidV7Util.nextId());
        defaultPerm.setTenantId(DEFAULT_TENANT);
        defaultPerm.setRoleCode(roleCode);
        defaultPerm.setPermCode("menu:chat");
        defaultPerm.setCreatedAt(now);
        rolePermissionMapper.insert(defaultPerm);

        return new RoleItem(entity.getId(), roleCode, entity.getRoleName(), entity.getDescription(), false, List.of("menu:chat"), List.of());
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
        if ("ADMIN".equals(roleCode)) {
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
        if ("ADMIN".equals(roleCode)) {
            throw new IllegalArgumentException("内置系统管理员角色不可删除");
        }
        userRoleMapper.delete(
                new LambdaQueryWrapper<SysUserRoleEntity>()
                        .eq(SysUserRoleEntity::getTenantId, DEFAULT_TENANT)
                        .eq(SysUserRoleEntity::getRoleCode, roleCode)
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
        return rolePermissionMapper.selectList(
                        new LambdaQueryWrapper<SysRolePermissionEntity>()
                                .eq(SysRolePermissionEntity::getTenantId, DEFAULT_TENANT)
                                .in(SysRolePermissionEntity::getRoleCode, roles)
                                .orderByAsc(SysRolePermissionEntity::getPermCode)
                ).stream()
                .map(SysRolePermissionEntity::getPermCode)
                .distinct()
                .toList();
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
