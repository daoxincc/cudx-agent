package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.enums.EnableStatus;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleOrgScopeEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.UserNameCacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SystemOrgServiceImpl} 组织树构建、祖先路径维护、防环与级联更新/删除单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SystemOrgServiceImplTest {

    @Mock
    private SysOrgMapper orgMapper;
    @Mock
    private UserNameCacheService userNameCacheService;
    @Mock
    private SysRoleOrgScopeMapper roleOrgScopeMapper;
    @Mock
    private SysUserAssignmentMapper userAssignmentMapper;

    private SystemOrgServiceImpl service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, SysOrgEntity.class);
        TableInfoHelper.initTableInfo(assistant, SysRoleOrgScopeEntity.class);
        TableInfoHelper.initTableInfo(assistant, SysUserAssignmentEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new SystemOrgServiceImpl(orgMapper, userNameCacheService, roleOrgScopeMapper, userAssignmentMapper);
    }

    @Test
    @DisplayName("listOrgTree 构建完整树结构，按关键字/状态筛选时自动保留命中节点的祖先路径")
    void listOrgTree_buildsAndFiltersPreservingAncestors() {
        UUID rootId = UUID.randomUUID();
        UUID childId = UUID.randomUUID();
        UUID leafId = UUID.randomUUID();
        UUID leaderId = UUID.randomUUID();

        SysOrgEntity root = org(rootId, "HQ", "集团总部", null, "", leaderId, EnableStatus.ACTIVE.name());
        SysOrgEntity child = org(childId, "RD", "研发中心", rootId, rootId.toString(), null, EnableStatus.ACTIVE.name());
        SysOrgEntity leaf = org(leafId, "AI", "AI 实验室", childId, rootId + "," + childId + ",bad-uuid", null, EnableStatus.DISABLED.name());

        when(orgMapper.selectList(any())).thenReturn(List.of(root, child, leaf));
        when(userNameCacheService.batchGetUserNames(any())).thenReturn(Map.of(leaderId, "张总"));

        // 全量查询
        List<SystemOrgService.OrgTreeNode> full = service.listOrgTree(null, null);
        assertEquals(1, full.size());
        assertEquals("张总", full.getFirst().leaderName());
        assertEquals(1, full.getFirst().children().size());
        assertEquals("集团总部 / 研发中心", full.getFirst().children().getFirst().children().getFirst().ancestorNames());

        // 按关键字 + 状态精准过滤叶子节点，仍完整保留 总部 -> 研发中心 -> AI 实验室 链路
        List<SystemOrgService.OrgTreeNode> filtered = service.listOrgTree("ai", "DISABLED");
        assertEquals(1, filtered.size());
        assertEquals("HQ", filtered.getFirst().orgCode());
        assertEquals("AI", filtered.getFirst().children().getFirst().children().getFirst().orgCode());
    }

    @Test
    @DisplayName("createOrg 校验空编码/空名称/重名/上级不存在，并正确计算 parentIds")
    void createOrg_validatesAndPersists() {
        assertThrows(BusinessException.class, () -> service.createOrg(
                new SystemOrgService.SaveOrgCommand("", "名称", null, null, "", "", 1, "ACTIVE", "")));
        assertThrows(BusinessException.class, () -> service.createOrg(
                new SystemOrgService.SaveOrgCommand("CODE", " ", null, null, "", "", 1, "ACTIVE", "")));

        when(orgMapper.selectCount(any())).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.createOrg(
                new SystemOrgService.SaveOrgCommand("DUP", "重复", null, null, "", "", 1, "ACTIVE", "")));

        UUID parentId = UUID.randomUUID();
        when(orgMapper.selectCount(any())).thenReturn(0L);
        when(orgMapper.selectById(parentId)).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.createOrg(
                new SystemOrgService.SaveOrgCommand("SUB", "子部", parentId, null, "", "", 1, "ACTIVE", "")));

        // 正常创建子节点
        UUID leaderId = UUID.randomUUID();
        SysOrgEntity parent = org(parentId, "HQ", "总部", null, "", null, EnableStatus.ACTIVE.name());
        when(orgMapper.selectById(parentId)).thenReturn(parent);
        when(userNameCacheService.batchGetUserNames(List.of(leaderId))).thenReturn(Map.of(leaderId, "李经理"));

        SystemOrgService.OrgTreeNode created = service.createOrg(
                new SystemOrgService.SaveOrgCommand("SUB", "子部", parentId, leaderId, "13800", "a@b.c", 2, "ACTIVE", "备注"));
        assertEquals(parentId.toString(), created.parentIds());
        assertEquals("李经理", created.leaderName());
        verify(orgMapper).insert(any(SysOrgEntity.class));
    }

    @Test
    @DisplayName("updateOrg 拦截不存在/选自身/成环，并在父节点变更时级联更新全部子孙 parentIds")
    void updateOrg_preventsCycleAndCascadesPathUpdate() {
        UUID rootA = UUID.randomUUID();
        UUID rootB = UUID.randomUUID();
        UUID childId = UUID.randomUUID();
        UUID grandChildId = UUID.randomUUID();

        SysOrgEntity entityA = org(rootA, "A", "部门A", null, "", null, EnableStatus.ACTIVE.name());
        SysOrgEntity entityB = org(rootB, "B", "部门B", null, "", null, EnableStatus.ACTIVE.name());
        SysOrgEntity child = org(childId, "C", "部门C", rootA, rootA.toString(), null, EnableStatus.ACTIVE.name());
        SysOrgEntity grandChild = org(grandChildId, "D", "部门D", childId, rootA + "," + childId, null, EnableStatus.ACTIVE.name());

        when(orgMapper.selectById(rootA)).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.updateOrg(
                rootA, new SystemOrgService.SaveOrgCommand("A", "A", null, null, "", "", 0, "ACTIVE", "")));

        when(orgMapper.selectById(rootA)).thenReturn(entityA);
        // 不可选自身为父级
        assertThrows(BusinessException.class, () -> service.updateOrg(
                rootA, new SystemOrgService.SaveOrgCommand("A", "A", rootA, null, "", "", 0, "ACTIVE", "")));
        // 不可选自身下级为父级（防环）
        when(orgMapper.selectById(childId)).thenReturn(child);
        assertThrows(BusinessException.class, () -> service.updateOrg(
                rootA, new SystemOrgService.SaveOrgCommand("A", "A", childId, null, "", "", 0, "ACTIVE", "")));

        // 将 A 移动到 B 下，级联刷新 C 和 D 的 parentIds
        when(orgMapper.selectById(rootB)).thenReturn(entityB);
        when(orgMapper.selectList(any())).thenReturn(List.of(child, grandChild));

        SystemOrgService.OrgTreeNode updated = service.updateOrg(
                rootA, new SystemOrgService.SaveOrgCommand("A", "新部门A", rootB, null, "", "", null, "ACTIVE", ""));
        assertEquals("A", updated.orgCode());
        // 自身 1 次 + 子节点 2 次 = 3 次局部更新
        verify(orgMapper, times(3)).update(any());
    }

    @Test
    @DisplayName("deleteOrg 与 resolveOrgSubtreeIds 正确级联处理子树")
    void deleteOrg_andResolveSubtreeIds() {
        UUID rootId = UUID.randomUUID();
        UUID childId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();

        // 不存在直接跳过
        when(orgMapper.selectById(rootId)).thenReturn(null);
        service.deleteOrg(rootId);
        verify(orgMapper, never()).delete(any());

        // 存在时级联删除自身与子孙
        SysOrgEntity root = org(rootId, "HQ", "总部", null, "", null, EnableStatus.ACTIVE.name());
        SysOrgEntity child = org(childId, "SUB", "子部", rootId, rootId.toString(), null, EnableStatus.ACTIVE.name());
        SysOrgEntity other = org(otherId, "OTH", "其他", null, "", null, EnableStatus.ACTIVE.name());
        when(orgMapper.selectById(rootId)).thenReturn(root);
        when(orgMapper.selectList(any())).thenReturn(List.of(child));
        service.deleteOrg(rootId);
        verify(orgMapper).delete(any());
        verify(roleOrgScopeMapper).delete(any());
        verify(userAssignmentMapper).delete(any());

        // resolveOrgSubtreeIds
        assertTrue(service.resolveOrgSubtreeIds("default", null).isEmpty());
        when(orgMapper.selectList(any())).thenReturn(List.of(root, child, other));
        List<UUID> subtree = service.resolveOrgSubtreeIds("default", rootId);
        assertEquals(List.of(rootId, childId), subtree);
    }

    private SysOrgEntity org(UUID id, String code, String name, UUID parentId, String parentIds, UUID leaderId, String status) {
        SysOrgEntity e = new SysOrgEntity();
        e.setId(id);
        e.setTenantId("default");
        e.setOrgCode(code);
        e.setOrgName(name);
        e.setParentId(parentId);
        e.setParentIds(parentIds);
        e.setLeaderId(leaderId);
        e.setStatus(status);
        e.setSortOrder(0);
        e.setCreatedAt(OffsetDateTime.now());
        return e;
    }
}
