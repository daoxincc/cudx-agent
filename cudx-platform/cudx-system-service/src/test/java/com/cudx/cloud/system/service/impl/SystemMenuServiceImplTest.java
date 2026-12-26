package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.system.entity.SysPermissionEntity;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.mapper.SysPermissionMapper;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.service.RolePermissionCacheService;
import com.cudx.cloud.system.service.SystemMenuService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SystemMenuServiceImpl} 菜单树构建、动态授权裁剪与 CRUD 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SystemMenuServiceImplTest {

    @Mock
    private SysPermissionMapper permissionMapper;
    @Mock
    private SysRolePermissionMapper rolePermissionMapper;
    @Mock
    private RolePermissionCacheService cacheService;

    private SystemMenuServiceImpl service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysPermissionEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRolePermissionEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new SystemMenuServiceImpl(permissionMapper, rolePermissionMapper, cacheService);
    }

    @Test
    @DisplayName("权限字典、完整菜单树与按已授权集合裁剪动态菜单树应正确挂载祖先目录与按钮")
    void menuTreesAndAuthorizedFiltering() {
        SysPermissionEntity dir = buildPerm("menu:ops", "运维中心", "DIR", "", "/ops", true, "ACTIVE");
        SysPermissionEntity menu = buildPerm("menu:ops:jobs", "任务调度", "MENU", "menu:ops", "/ops/jobs", true, "ACTIVE");
        SysPermissionEntity btn = buildPerm("ops:job:run", "触发任务", "BUTTON", "menu:ops:jobs", "", true, "ACTIVE");
        SysPermissionEntity hidden = buildPerm("menu:ops:hidden", "隐藏页", "MENU", "menu:ops", "/ops/h", false, "ACTIVE");

        when(permissionMapper.selectList(any())).thenReturn(List.of(dir, menu, btn, hidden));

        assertEquals(4, service.listPermissions().size());

        List<SystemMenuService.MenuTreeNode> fullTree = service.listFullMenuTree();
        assertEquals(1, fullTree.size());
        assertEquals(2, fullTree.getFirst().children().size());

        List<SystemMenuService.MenuTreeNode> authTree = service.resolveAuthorizedMenuTree(
                List.of("menu:ops:jobs", "ops:job:run", "menu:ops:hidden"), false);
        assertEquals(1, authTree.size());
        assertEquals("menu:ops", authTree.getFirst().permCode());
        assertEquals(1, authTree.getFirst().children().size(), "隐藏菜单不应出现在侧边栏动态树中");
        assertEquals(List.of("ops:job:run"), authTree.getFirst().children().getFirst().buttons());
    }

    @Test
    @DisplayName("创建/更新菜单应校验内部路径与 IFRAME/EXTERNAL 外链、自动赋权 ADMIN 并支持 BFS 级联删除")
    void menuCrudAndCascadeDelete() {
        // 内部菜单缺少路径、外链缺少 https 均应拒绝
        assertThrows(BusinessException.class, () -> service.createMenu(
                new SystemMenuService.SaveMenuCommand("menu:a", "A", "MENU", "", "", "", "INTERNAL", "", "", true, "ACTIVE", 1)));
        assertThrows(BusinessException.class, () -> service.createMenu(
                new SystemMenuService.SaveMenuCommand("menu:b", "B", "MENU", "", "", "", "IFRAME", "ftp://bad", "", true, "ACTIVE", 1)));

        when(permissionMapper.selectCount(any())).thenReturn(0L);
        when(rolePermissionMapper.selectCount(any())).thenReturn(0L);

        SystemMenuService.MenuTreeNode iframeNode = service.createMenu(
                new SystemMenuService.SaveMenuCommand("menu:grafana", "监控大盘", "MENU", "", "", "",
                        "IFRAME", "https://grafana.example.com", "Monitor", true, "ACTIVE", 10));
        assertEquals("IframeView", iframeNode.component());
        assertTrue(iframeNode.routePath().startsWith("/ext/"));
        verify(rolePermissionMapper).insert(any(SysRolePermissionEntity.class));
        verify(cacheService).evictRole("default", "ADMIN");

        // 更新菜单（外链 EXTERNAL）及防自循环校验
        SysPermissionEntity stored = buildPerm("menu:grafana", "监控大盘", "MENU", "", "/ext/menu-grafana", true, "ACTIVE");
        stored.setId(iframeNode.id());
        when(permissionMapper.selectById(iframeNode.id())).thenReturn(stored);
        assertThrows(BusinessException.class, () -> service.updateMenu(iframeNode.id(),
                new SystemMenuService.SaveMenuCommand("menu:grafana", "监控", "MENU", "menu:grafana", "", "",
                        "EXTERNAL", "https://docs.example.com", "", true, "ACTIVE", 10)));

        SystemMenuService.MenuTreeNode updated = service.updateMenu(iframeNode.id(),
                new SystemMenuService.SaveMenuCommand("menu:grafana", "外部文档", "MENU", "", "", "",
                        "EXTERNAL", "https://docs.example.com", "Link", true, "ACTIVE", 10));
        assertEquals("EXTERNAL", updated.linkType());
        verify(permissionMapper).update(any());

        // 核心菜单禁止删除
        SysPermissionEntity core = buildPerm("menu:system", "系统管理", "DIR", "", "/system", true, "ACTIVE");
        when(permissionMapper.selectById(core.getId())).thenReturn(core);
        assertThrows(BusinessException.class, () -> service.deleteMenu(core.getId()));

        // BFS 级联删除父子节点
        SysPermissionEntity childBtn = buildPerm("grafana:view", "查看", "BUTTON", "menu:grafana", "", true, "ACTIVE");
        when(permissionMapper.selectList(any())).thenReturn(List.of(stored, childBtn));
        service.deleteMenu(iframeNode.id());
        verify(rolePermissionMapper).delete(any());
        verify(permissionMapper).delete(any());
        verify(cacheService).evictAll("default");
    }

    private SysPermissionEntity buildPerm(
            String code, String name, String type, String parentCode, String routePath, boolean visible, String status) {
        SysPermissionEntity e = new SysPermissionEntity();
        e.setId(UUID.randomUUID());
        e.setPermCode(code);
        e.setPermName(name);
        e.setPermType(type);
        e.setParentCode(parentCode);
        e.setRoutePath(routePath);
        e.setVisible(visible);
        e.setStatus(status);
        e.setSortOrder(1);
        return e;
    }
}
