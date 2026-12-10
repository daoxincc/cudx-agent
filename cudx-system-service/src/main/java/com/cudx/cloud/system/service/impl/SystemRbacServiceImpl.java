package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AuditReporter;
import com.cudx.cloud.common.security.JwtTokenUtil;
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
        String token = JwtTokenUtil.generateToken(
                jwtSecret,
                user.getId().toString(),
                profile.username(),
                profile.nickname(),
                user.getTenantId() != null ? user.getTenantId() : DEFAULT_TENANT,
                profile.roles(),
                profile.permissions(),
                profile.isAdmin(),
                tokenTtlSeconds
        );
        return new LoginResult(token, tokenTtlSeconds, profile);
    }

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

    @Override
    public LoginResult refreshSession(String userIdStr) {
        UserProfile profile = getUserProfile(userIdStr);
        String token = JwtTokenUtil.generateToken(
                jwtSecret,
                profile.id().toString(),
                profile.username(),
                profile.nickname(),
                DEFAULT_TENANT,
                profile.roles(),
                profile.permissions(),
                profile.isAdmin(),
                tokenTtlSeconds
        );
        return new LoginResult(token, tokenTtlSeconds, profile);
    }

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

    public List<UserItem> listUsers() {
        List<SysUserEntity> userEntities = userMapper.selectList(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, DEFAULT_TENANT)
                        .orderByAsc(SysUserEntity::getCreatedAt)
        );
        return assembleUserItems(userEntities);
    }

    public PageResult<UserItem> pageUsers(String keyword, String status, String roleCode, int pageNum, int pageSize) {
        int safePageNum = Math.max(1, pageNum);
        int safePageSize = Math.min(100, Math.max(1, pageSize));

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

    @Transactional(rollbackFor = Exception.class)
    public UserItem createUser(String username, String password, String nickname, String email, List<String> roleCodes) {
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
        entity.setId(UUID.randomUUID());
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
        auditReporter.recordDataChange("system", "sys_user", entity.getId().toString(),
                "CREATE", null, afterUser, "新增用户", null);
        return new UserItem(
                entity.getId(), normalizedUsername, entity.getNickname(),
                entity.getEmail(), "ACTIVE", assignedRoles, now.toString()
        );
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateUser(UUID userId, String nickname, String email, String status, String newPassword) {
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
        auditReporter.recordDataChange("system", "sys_user", userId.toString(),
                "UPDATE", beforeSnap, afterSnap, "编辑用户信息", null);
    }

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
            ur.setId(UUID.randomUUID());
            ur.setTenantId(DEFAULT_TENANT);
            ur.setUserId(userId);
            ur.setRoleCode(rc);
            ur.setCreatedAt(now);
            userRoleMapper.insert(ur);
        }
        return normalized;
    }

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

    public List<MenuTreeNode> listFullMenuTree() {
        List<SysPermissionEntity> allRows = loadAllMenuRows();
        return buildTree(allRows, true, Map.of());
    }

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

    @Transactional(rollbackFor = Exception.class)
    public MenuTreeNode createMenu(
            String rawPermCode,
            String permName,
            String rawPermType,
            String parentCode,
            String routePath,
            String component,
            String icon,
            boolean visible,
            String rawStatus,
            int sortOrder
    ) {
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
        entity.setId(UUID.randomUUID());
        entity.setPermCode(permCode);
        entity.setPermName(permName.trim());
        entity.setPermType(permType);
        entity.setParentCode(pCode);
        entity.setRoutePath(path);
        entity.setComponent(comp);
        entity.setIcon(iconName);
        entity.setVisible(visible);
        entity.setStatus(status);
        entity.setSortOrder(sortOrder);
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
            rp.setId(UUID.randomUUID());
            rp.setTenantId(DEFAULT_TENANT);
            rp.setRoleCode("ADMIN");
            rp.setPermCode(permCode);
            rp.setCreatedAt(now);
            rolePermissionMapper.insert(rp);
        }

        return new MenuTreeNode(entity.getId(), permCode, entity.getPermName(), permType, pCode, path, comp, iconName, visible, status, sortOrder, List.of(), List.of());
    }

    @Transactional(rollbackFor = Exception.class)
    public MenuTreeNode updateMenu(
            UUID id,
            String permName,
            String rawPermType,
            String parentCode,
            String routePath,
            String component,
            String icon,
            boolean visible,
            String rawStatus,
            int sortOrder
    ) {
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

    private List<SysPermissionEntity> loadAllMenuRows() {
        return permissionMapper.selectList(
                new LambdaQueryWrapper<SysPermissionEntity>()
                        .orderByAsc(SysPermissionEntity::getSortOrder)
                        .orderByAsc(SysPermissionEntity::getPermCode)
        );
    }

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

    private String normalizeMenuType(String raw) {
        String t = (raw != null && !raw.isBlank()) ? raw.trim().toUpperCase(Locale.ROOT) : "MENU";
        if (!"DIR".equals(t) && !"MENU".equals(t) && !"BUTTON".equals(t)) {
            throw new IllegalArgumentException("仅支持 DIR（目录）、MENU（菜单）、BUTTON（按钮）类型");
        }
        return t;
    }

    private String normalizeStatus(String raw) {
        String s = (raw != null && !raw.isBlank()) ? raw.trim().toUpperCase(Locale.ROOT) : "ACTIVE";
        if (!"ACTIVE".equals(s) && !"DISABLED".equals(s)) {
            throw new IllegalArgumentException("非法状态: " + raw);
        }
        return s;
    }

    // ===================== 角色、功能权限与技能授权 =====================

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
        entity.setId(UUID.randomUUID());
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
        defaultPerm.setId(UUID.randomUUID());
        defaultPerm.setTenantId(DEFAULT_TENANT);
        defaultPerm.setRoleCode(roleCode);
        defaultPerm.setPermCode("menu:chat");
        defaultPerm.setCreatedAt(now);
        rolePermissionMapper.insert(defaultPerm);

        return new RoleItem(entity.getId(), roleCode, entity.getRoleName(), entity.getDescription(), false, List.of("menu:chat"), List.of());
    }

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
            rp.setId(UUID.randomUUID());
            rp.setTenantId(DEFAULT_TENANT);
            rp.setRoleCode(roleCode);
            rp.setPermCode(perm);
            rp.setCreatedAt(now);
            rolePermissionMapper.insert(rp);
        }
        return new ArrayList<>(normalized);
    }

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
            grant.setId(UUID.randomUUID());
            grant.setTenantId(DEFAULT_TENANT);
            grant.setRoleCode(roleCode);
            grant.setSkillName(skill);
            grant.setGrantedBy(grantedBy);
            grant.setCreatedAt(now);
            roleSkillGrantMapper.insert(grant);
        }
        return new ArrayList<>(normalized);
    }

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

    private String normalizeRoleCode(String rawRoleCode) {
        if (rawRoleCode == null || rawRoleCode.isBlank()) {
            throw new IllegalArgumentException("角色编码不能为空");
        }
        return rawRoleCode.trim().toUpperCase(Locale.ROOT);
    }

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
