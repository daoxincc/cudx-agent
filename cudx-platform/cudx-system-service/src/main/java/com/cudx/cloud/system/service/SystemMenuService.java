package com.cudx.cloud.system.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 系统菜单、按钮权限树与权限字典管理服务接口。
 */
public interface SystemMenuService {

    /**
     * 动态菜单与按钮权限树节点。
     *
     * @param id         权限节点主键 ID
     * @param permCode   权限编码
     * @param permName   菜单或按钮名称
     * @param permType   节点类型（DIR/MENU/BUTTON）
     * @param parentCode 父级权限编码
     * @param routePath  前端路由路径
     * @param component  前端组件名称
     * @param linkType   链接类型（INTERNAL/IFRAME/EXTERNAL）
     * @param linkUrl    外链地址（http/https）
     * @param icon       菜单图标名称
     * @param visible    是否在侧边栏可见
     * @param status     状态（ACTIVE/DISABLED）
     * @param sortOrder  排序号
     * @param buttons    当前菜单下已授权的按钮权限编码列表
     * @param children   子节点列表
     */
    record MenuTreeNode(
            UUID id,
            String permCode,
            String permName,
            Map<String, String> i18nLabels,
            String permType,
            String parentCode,
            String routePath,
            String component,
            String linkType,
            String linkUrl,
            String icon,
            boolean visible,
            String status,
            int sortOrder,
            List<String> buttons,
            List<MenuTreeNode> children
    ) {
        /** 兼容旧版十五参构造器。 */
        public MenuTreeNode(
                UUID id, String permCode, String permName, String permType, String parentCode,
                String routePath, String component, String linkType, String linkUrl, String icon,
                boolean visible, String status, int sortOrder, List<String> buttons, List<MenuTreeNode> children
        ) {
            this(id, permCode, permName, Map.of(), permType, parentCode, routePath, component,
                    linkType, linkUrl, icon, visible, status, sortOrder, buttons, children);
        }
    }

    /**
     * 权限字典条目。
     *
     * @param id         权限主键 ID
     * @param permCode   权限编码
     * @param permName   权限名称
     * @param permType   权限类型（DIR/MENU/BUTTON）
     * @param parentCode 父级权限编码
     * @param sortOrder  排序号
     */
    record PermissionItem(
            UUID id,
            String permCode,
            String permName,
            String permType,
            String parentCode,
            int sortOrder
    ) {}

    /**
     * 新增或更新菜单权限节点的命令参数。
     *
     * @param permCode   权限编码
     * @param permName   菜单或按钮名称
     * @param permType   权限类型（DIR/MENU/BUTTON）
     * @param parentCode 父级权限编码
     * @param routePath  前端路由路径
     * @param component  前端组件名称
     * @param linkType   链接类型（INTERNAL/IFRAME/EXTERNAL）
     * @param linkUrl    外链地址（http/https）
     * @param icon       图标名称
     * @param visible    是否可见
     * @param status     状态（ACTIVE/DISABLED）
     * @param sortOrder  排序号
     */
    record SaveMenuCommand(
            String permCode,
            String permName,
            Map<String, String> i18nLabels,
            String permType,
            String parentCode,
            String routePath,
            String component,
            String linkType,
            String linkUrl,
            String icon,
            boolean visible,
            String status,
            int sortOrder
    ) {
        /** 兼容旧版十二参构造器。 */
        public SaveMenuCommand(
                String permCode, String permName, String permType, String parentCode,
                String routePath, String component, String linkType, String linkUrl, String icon,
                boolean visible, String status, int sortOrder
        ) {
            this(permCode, permName, Map.of(), permType, parentCode, routePath, component,
                    linkType, linkUrl, icon, visible, status, sortOrder);
        }
    }

    /**
     * 查询系统全量权限字典条目列表。
     *
     * @return 权限字典列表
     */
    List<PermissionItem> listPermissions();

    /**
     * 查询包含目录、菜单与按钮的完整权限树。
     *
     * @return 完整菜单权限树
     */
    List<MenuTreeNode> listFullMenuTree();

    /**
     * 根据已授予权限集合构建当前用户可见的动态菜单树（含各菜单下按钮编码）。
     *
     * @param grantedPermissions 已授予权限编码列表
     * @param isAdmin            是否为管理员角色
     * @return 已授权动态菜单树
     */
    List<MenuTreeNode> resolveAuthorizedMenuTree(List<String> grantedPermissions, boolean isAdmin);

    /**
     * 新增菜单或按钮权限节点，并自动授予内置 ADMIN 角色。
     *
     * @param cmd 保存菜单命令
     * @return 新创建的菜单树节点
     */
    MenuTreeNode createMenu(SaveMenuCommand cmd);

    /**
     * 更新指定菜单或按钮权限节点信息。
     *
     * @param id  权限节点 ID
     * @param cmd 保存菜单命令
     * @return 更新后的菜单树节点
     */
    MenuTreeNode updateMenu(UUID id, SaveMenuCommand cmd);

    /**
     * 级联删除指定菜单权限节点及其全部子节点和角色授权关联。
     *
     * @param id 权限节点 ID
     */
    void deleteMenu(UUID id);
}
