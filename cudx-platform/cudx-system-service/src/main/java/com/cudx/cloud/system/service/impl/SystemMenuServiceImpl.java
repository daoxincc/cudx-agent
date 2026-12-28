package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.common.i18n.CudxLocaleSupport;
import com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.system.entity.SysPermissionEntity;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.enums.PermissionType;
import com.cudx.cloud.system.mapper.SysPermissionMapper;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.service.RolePermissionCacheService;
import com.cudx.cloud.system.service.SystemMenuService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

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
import java.util.Set;
import java.util.UUID;

/**
 * 系统菜单、按钮权限树与权限字典管理服务实现。
 */
@Service
public class SystemMenuServiceImpl implements SystemMenuService {

    private static final String DEFAULT_TENANT = TenantConstants.DEFAULT_TENANT;
    private static final String LINK_TYPE_INTERNAL = "INTERNAL";
    private static final String LINK_TYPE_IFRAME = "IFRAME";
    private static final String LINK_TYPE_EXTERNAL = "EXTERNAL";
    private static final String IFRAME_COMPONENT = "IframeView";
    private static final String CORE_SYSTEM_MENU_CODE = "menu:system";
    private static final String CORE_MENUS_MENU_CODE = "menu:system:menus";
    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=" + PostgresJsonbTypeHandler.class.getName();

    private final SysPermissionMapper permissionMapper;
    private final SysRolePermissionMapper rolePermissionMapper;
    private final RolePermissionCacheService rolePermissionCacheService;
    private final ObjectMapper objectMapper;

    /**
     * 兼容三参构造方法（便于单元测试直接实例化）。
     */
    public SystemMenuServiceImpl(
            SysPermissionMapper permissionMapper,
            SysRolePermissionMapper rolePermissionMapper,
            RolePermissionCacheService rolePermissionCacheService
    ) {
        this(permissionMapper, rolePermissionMapper, rolePermissionCacheService, null);
    }

    /**
     * Spring 自动装配构造方法，注入权限数据访问接口、缓存服务与 JSON 序列化器。
     */
    @Autowired
    public SystemMenuServiceImpl(
            SysPermissionMapper permissionMapper,
            SysRolePermissionMapper rolePermissionMapper,
            RolePermissionCacheService rolePermissionCacheService,
            ObjectProvider<ObjectMapper> objectMapperProvider
    ) {
        this.permissionMapper = permissionMapper;
        this.rolePermissionMapper = rolePermissionMapper;
        this.rolePermissionCacheService = rolePermissionCacheService;
        this.objectMapper = objectMapperProvider != null && objectMapperProvider.getIfAvailable() != null
                ? objectMapperProvider.getIfAvailable()
                : JsonMapper.builder().build();
    }

    /**
     * 按排序号与编码升序查询全量权限字典列表。
     *
     * @return 权限字典条目列表
     */
    @Override
    public List<PermissionItem> listPermissions() {
        return loadAllMenuRows().stream()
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

    /**
     * 查询包含目录、菜单与按钮子节点的完整权限树。
     *
     * @return 完整菜单权限树
     */
    @Override
    public List<MenuTreeNode> listFullMenuTree() {
        List<SysPermissionEntity> allRows = loadAllMenuRows();
        return buildTree(allRows, true, Map.of(), false);
    }

    /**
     * 根据已授予权限集合过滤启用且可见的菜单及其祖先目录，并挂载对应的按钮权限编码。
     *
     * @param grantedPermissions 已授予的权限编码列表
     * @param isAdmin            是否为管理员角色
     * @return 已授权动态菜单树
     */
    @Override
    public List<MenuTreeNode> resolveAuthorizedMenuTree(List<String> grantedPermissions, boolean isAdmin) {
        List<SysPermissionEntity> allRows = loadAllMenuRows();
        Set<String> grantedSet = new HashSet<>(grantedPermissions != null ? grantedPermissions : List.of());

        Map<String, SysPermissionEntity> byCode = new LinkedHashMap<>();
        for (SysPermissionEntity r : allRows) {
            byCode.put(r.getPermCode(), r);
        }

        Map<String, List<String>> buttonsByParent = new HashMap<>();
        for (SysPermissionEntity r : allRows) {
            if (!EnableStatus.isActive(r.getStatus())) {
                continue;
            }
            if (!PermissionType.isButton(r.getPermType())) {
                continue;
            }
            if (grantedSet.contains(r.getPermCode())) {
                String pCode = r.getParentCode() != null ? r.getParentCode() : "";
                buttonsByParent.computeIfAbsent(pCode, k -> new ArrayList<>()).add(r.getPermCode());
            }
        }

        Set<String> visibleMenuCodes = new LinkedHashSet<>();
        for (SysPermissionEntity r : allRows) {
            if (!EnableStatus.isActive(r.getStatus()) || Boolean.FALSE.equals(r.getVisible())) {
                continue;
            }
            if (PermissionType.isButton(r.getPermType())) {
                continue;
            }
            if (grantedSet.contains(r.getPermCode())) {
                visibleMenuCodes.add(r.getPermCode());
                String parent = r.getParentCode();
                while (parent != null && !parent.isBlank() && byCode.containsKey(parent)) {
                    SysPermissionEntity pRow = byCode.get(parent);
                    if (!EnableStatus.isActive(pRow.getStatus())) {
                        break;
                    }
                    visibleMenuCodes.add(parent);
                    parent = pRow.getParentCode();
                }
            }
        }

        List<SysPermissionEntity> filtered = allRows.stream()
                .filter(r -> visibleMenuCodes.contains(r.getPermCode()))
                .toList();
        return buildTree(filtered, false, buttonsByParent, true);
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
        if (rawPermCode == null || rawPermCode.isBlank()) {
            // 权限标识不能为空
            throw BusinessException.of(SystemErrorCode.MENU_PERM_CODE_REQUIRED);
        }
        if (permName == null || permName.isBlank()) {
            // 菜单/按钮名称不能为空
            throw BusinessException.of(SystemErrorCode.MENU_NAME_REQUIRED);
        }
        String permCode = rawPermCode.trim();
        if (!permCode.matches("^[a-zA-Z0-9:_-]{2,128}$")) {
            // 权限标识仅支持字母、数字、冒号、下划线或短横线
            throw BusinessException.of(SystemErrorCode.MENU_PERM_CODE_INVALID);
        }
        String permType = PermissionType.parseOrDefault(cmd.permType()).name();
        String status = EnableStatus.parseOrDefault(cmd.status()).name();
        String pCode = cmd.parentCode() != null ? cmd.parentCode().trim() : "";
        String iconName = cmd.icon() != null ? cmd.icon().trim() : "";
        ResolvedMenuLink resolvedLink = resolveMenuLink(permType, permCode, cmd);

        Long dup = permissionMapper.selectCount(
                new LambdaQueryWrapper<SysPermissionEntity>().eq(SysPermissionEntity::getPermCode, permCode)
        );
        if (dup != null && dup > 0) {
            // 权限标识已存在: {0}
            throw BusinessException.of(SystemErrorCode.MENU_PERM_CODE_EXISTS, permCode);
        }

        OffsetDateTime now = OffsetDateTime.now();
        Map<String, String> cleanI18n = CudxLocaleSupport.sanitizeLabels(cmd.i18nLabels());
        SysPermissionEntity entity = new SysPermissionEntity();
        CudxBeanUtil.copyProperties(cmd, entity);
        entity.setId(UuidV7Util.nextId());
        entity.setPermCode(permCode);
        entity.setPermName(permName.trim());
        entity.setI18nLabels(JsonSupport.toJson(objectMapper, cleanI18n, "{}"));
        entity.setPermType(permType);
        entity.setParentCode(pCode);
        entity.setRoutePath(resolvedLink.routePath());
        entity.setComponent(resolvedLink.component());
        entity.setLinkType(resolvedLink.linkType());
        entity.setLinkUrl(resolvedLink.linkUrl());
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

        return new MenuTreeNode(
                entity.getId(),
                permCode,
                entity.getPermName(),
                cleanI18n,
                permType,
                pCode,
                resolvedLink.routePath(),
                resolvedLink.component(),
                resolvedLink.linkType(),
                resolvedLink.linkUrl(),
                iconName,
                cmd.visible(),
                status,
                cmd.sortOrder(),
                List.of(),
                List.of()
        );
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
        SysPermissionEntity existing = permissionMapper.selectById(id);
        if (existing == null) {
            // 菜单或权限节点不存在
            throw BusinessException.of(SystemErrorCode.MENU_NOT_FOUND);
        }
        if (permName == null || permName.isBlank()) {
            // 菜单/按钮名称不能为空
            throw BusinessException.of(SystemErrorCode.MENU_NAME_REQUIRED);
        }
        String permType = PermissionType.parseOrDefault(cmd.permType()).name();
        String status = EnableStatus.parseOrDefault(cmd.status()).name();
        String pCode = cmd.parentCode() != null ? cmd.parentCode().trim() : "";
        if (existing.getPermCode().equals(pCode)) {
            // 父级节点不能是自身
            throw BusinessException.of(SystemErrorCode.MENU_PARENT_SELF_FORBIDDEN);
        }
        String iconName = cmd.icon() != null ? cmd.icon().trim() : "";
        ResolvedMenuLink resolvedLink = resolveMenuLink(permType, existing.getPermCode(), cmd);

        Map<String, String> cleanI18n = cmd.i18nLabels() != null
                ? CudxLocaleSupport.sanitizeLabels(cmd.i18nLabels())
                : parseI18nLabels(existing.getI18nLabels());

        permissionMapper.update(
                new LambdaUpdateWrapper<SysPermissionEntity>()
                        .eq(SysPermissionEntity::getId, id)
                        .set(SysPermissionEntity::getPermName, permName.trim())
                        .set(SysPermissionEntity::getI18nLabels, JsonSupport.toJson(objectMapper, cleanI18n, "{}"), JSONB_TYPE_HANDLER_MAPPING)
                        .set(SysPermissionEntity::getPermType, permType)
                        .set(SysPermissionEntity::getParentCode, pCode)
                        .set(SysPermissionEntity::getRoutePath, resolvedLink.routePath())
                        .set(SysPermissionEntity::getComponent, resolvedLink.component())
                        .set(SysPermissionEntity::getLinkType, resolvedLink.linkType())
                        .set(SysPermissionEntity::getLinkUrl, resolvedLink.linkUrl())
                        .set(SysPermissionEntity::getIcon, iconName)
                        .set(SysPermissionEntity::getVisible, cmd.visible())
                        .set(SysPermissionEntity::getStatus, status)
                        .set(SysPermissionEntity::getSortOrder, cmd.sortOrder())
        );

        return new MenuTreeNode(
                id,
                existing.getPermCode(),
                permName.trim(),
                cleanI18n,
                permType,
                pCode,
                resolvedLink.routePath(),
                resolvedLink.component(),
                resolvedLink.linkType(),
                resolvedLink.linkUrl(),
                iconName,
                cmd.visible(),
                status,
                cmd.sortOrder(),
                List.of(),
                List.of()
        );
    }

    /**
     * 广度优先收集并级联删除指定菜单节点及其全部子节点与角色授权记录（系统核心菜单不可删除）。
     *
     * @param id 权限节点 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteMenu(UUID id) {
        SysPermissionEntity root = permissionMapper.selectById(id);
        if (root == null) {
            return;
        }
        String rootCode = root.getPermCode();
        if (CORE_SYSTEM_MENU_CODE.equals(rootCode) || CORE_MENUS_MENU_CODE.equals(rootCode)) {
            // 系统核心菜单不可删除
            throw BusinessException.of(SystemErrorCode.MENU_CORE_DELETE_FORBIDDEN);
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
            Map<String, List<String>> buttonsByParent,
            boolean localizeLabel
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
            result.add(toTreeNode(root, childrenByParent, buttonsByParent, localizeLabel));
        }
        return result;
    }

    /**
     * 递归将单个权限实体转换为菜单树节点。
     */
    private MenuTreeNode toTreeNode(
            SysPermissionEntity row,
            Map<String, List<SysPermissionEntity>> childrenByParent,
            Map<String, List<String>> buttonsByParent,
            boolean localizeLabel
    ) {
        List<MenuTreeNode> children = new ArrayList<>();
        for (SysPermissionEntity child : childrenByParent.getOrDefault(row.getPermCode(), List.of())) {
            children.add(toTreeNode(child, childrenByParent, buttonsByParent, localizeLabel));
        }
        List<String> buttons = buttonsByParent.getOrDefault(row.getPermCode(), List.of());
        Map<String, String> i18nLabels = parseI18nLabels(row.getI18nLabels());
        String displayName = localizeLabel
                ? CudxLocaleSupport.resolveLabel(row.getPermName(), i18nLabels)
                : row.getPermName();
        return new MenuTreeNode(
                row.getId(),
                row.getPermCode(),
                displayName,
                i18nLabels,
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

    private Map<String, String> parseI18nLabels(String rawJson) {
        Map<String, Object> map = JsonSupport.readMap(objectMapper, rawJson);
        if (map.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                String val = String.valueOf(entry.getValue()).trim();
                if (!val.isEmpty()) {
                    result.put(entry.getKey().trim(), val);
                }
            }
        }
        return result;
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
            return new ResolvedMenuLink(LINK_TYPE_INTERNAL, "", path, comp);
        }
        String linkType = normalizeLinkType(cmd.linkType());
        String linkUrl = cmd.linkUrl() != null ? cmd.linkUrl().trim() : "";
        if (LINK_TYPE_INTERNAL.equals(linkType)) {
            if (path.isBlank()) {
                // 内部菜单必须填写路由路径（如 /analytics）
                throw BusinessException.of(SystemErrorCode.MENU_INTERNAL_ROUTE_REQUIRED);
            }
            return new ResolvedMenuLink(LINK_TYPE_INTERNAL, "", path, comp);
        }
        if (linkUrl.isBlank()) {
            // 外链菜单必须填写目标地址（以 http:// 或 https:// 开头）
            throw BusinessException.of(SystemErrorCode.MENU_EXTERNAL_URL_REQUIRED);
        }
        String lowerUrl = linkUrl.toLowerCase(Locale.ROOT);
        if (!lowerUrl.startsWith("http://") && !lowerUrl.startsWith("https://")) {
            // 外链地址仅支持 http:// 或 https:// 协议
            throw BusinessException.of(SystemErrorCode.MENU_EXTERNAL_URL_SCHEME_INVALID);
        }
        if (LINK_TYPE_IFRAME.equals(linkType)) {
            String effectivePath = path.isBlank()
                    ? "/ext/" + permCode.replaceAll("[^a-zA-Z0-9_-]", "-")
                    : (path.startsWith("/") ? path : "/" + path);
            return new ResolvedMenuLink(LINK_TYPE_IFRAME, linkUrl, effectivePath, IFRAME_COMPONENT);
        }
        return new ResolvedMenuLink(LINK_TYPE_EXTERNAL, linkUrl, "", "");
    }

    /**
     * 规范化菜单链接类型，仅允许 {@code INTERNAL}、{@code IFRAME} 或 {@code EXTERNAL}。
     *
     * @param raw 原始链接类型字符串
     * @return 规范化后的大写链接类型
     */
    private String normalizeLinkType(String raw) {
        if (raw == null || raw.isBlank()) {
            return LINK_TYPE_INTERNAL;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (LINK_TYPE_IFRAME.equals(normalized) || LINK_TYPE_EXTERNAL.equals(normalized)) {
            return normalized;
        }
        return LINK_TYPE_INTERNAL;
    }
}
