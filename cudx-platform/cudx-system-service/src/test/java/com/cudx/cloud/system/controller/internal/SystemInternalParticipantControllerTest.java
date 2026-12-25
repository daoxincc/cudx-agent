package com.cudx.cloud.system.controller.internal;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link SystemInternalParticipantController} 混合参与者批量展开单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SystemInternalParticipantControllerTest {

    @Mock
    private SysUserMapper userMapper;
    @Mock
    private SysOrgMapper orgMapper;
    @Mock
    private SysUserAssignmentMapper assignmentMapper;

    private SystemInternalParticipantController controller;

    @BeforeEach
    void setUp() {
        controller = new SystemInternalParticipantController(userMapper, orgMapper, assignmentMapper);
    }

    @Test
    @DisplayName("支持人员、角色、组织成员、组织负责人混合展开并去重过滤非活跃用户")
    void resolve_combinesAllDirectSourcesAndFiltersActiveUsers() {
        assertTrue(controller.resolve(null).data().isEmpty());

        UUID uDirect = UUID.randomUUID();
        UUID uRole = UUID.randomUUID();
        UUID uOrgMember = UUID.randomUUID();
        UUID uOrgLeader = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();

        SysUserAssignmentEntity roleAssign = assignment(uRole, orgId, "APPROVER", true);
        SysUserAssignmentEntity memberAssign = assignment(uOrgMember, orgId, "USER", true);
        SysOrgEntity org = org(orgId, null, "", uOrgLeader);

        when(assignmentMapper.selectList(any()))
                .thenReturn(List.of(roleAssign))
                .thenReturn(List.of(memberAssign));
        when(orgMapper.selectList(any())).thenReturn(List.of(org));
        when(userMapper.selectList(any())).thenReturn(List.of(
                user(uDirect, "direct", "直选人"),
                user(uRole, "approver", ""),
                user(uOrgLeader, "leader", "负责人")
                // uOrgMember 模拟已禁用，不出现在 activeUsers 中
        ));

        var req = new SystemInternalParticipantController.ResolveParticipantsRequest(
                "default",
                List.of(uDirect.toString(), "invalid-uuid"),
                List.of("APPROVER"),
                List.of(orgId.toString()),
                List.of(orgId.toString()),
                null,
                null,
                null
        );

        R<List<SystemInternalParticipantController.ResolvedUser>> resp = controller.resolve(req);
        assertEquals(3, resp.data().size());
        assertEquals("直选人", resp.data().get(0).displayName());
        assertEquals("approver", resp.data().get(1).displayName());
        assertEquals("负责人", resp.data().get(2).displayName());
    }

    @Test
    @DisplayName("发起人维度规则支持 SELF、DEPT_LEADER 顺延升级、UPPER_LEADER 与 DEPT_MEMBERS")
    void resolve_handlesStarterRulesAndEscalation() {
        UUID starterId = UUID.randomUUID();
        UUID upperLeaderId = UUID.randomUUID();
        UUID colleagueId = UUID.randomUUID();
        UUID rootOrgId = UUID.randomUUID();
        UUID deptOrgId = UUID.randomUUID();

        // 发起人本人就是当前部门负责人，开启 escalateIfStarter 时自动顺延至上级部门负责人
        SysOrgEntity rootOrg = org(rootOrgId, null, "", upperLeaderId);
        SysOrgEntity deptOrg = org(deptOrgId, rootOrgId, rootOrgId.toString(), starterId);

        when(orgMapper.selectOne(any())).thenReturn(deptOrg);
        when(orgMapper.selectList(any())).thenReturn(List.of(rootOrg));
        when(assignmentMapper.selectList(any())).thenReturn(List.of(assignment(colleagueId, deptOrgId, "USER", true)));
        when(userMapper.selectList(any())).thenReturn(List.of(
                user(starterId, "starter", "发起人"),
                user(upperLeaderId, "boss", "大老板"),
                user(colleagueId, "colleague", "同部门同事")
        ));

        var req = new SystemInternalParticipantController.ResolveParticipantsRequest(
                "default",
                null,
                null,
                null,
                null,
                starterId.toString(),
                deptOrgId.toString(),
                List.of(
                        new SystemInternalParticipantController.StarterRule("SELF", null, false),
                        new SystemInternalParticipantController.StarterRule("DEPT_LEADER", null, true),
                        new SystemInternalParticipantController.StarterRule("UPPER_LEADER", 1, false),
                        new SystemInternalParticipantController.StarterRule("DEPT_MEMBERS", null, false)
                )
        );

        R<List<SystemInternalParticipantController.ResolvedUser>> resp = controller.resolve(req);
        assertEquals(3, resp.data().size());
        assertEquals(List.of("starter", "boss", "colleague"),
                resp.data().stream().map(SystemInternalParticipantController.ResolvedUser::username).toList());
    }

    @Test
    @DisplayName("发起人未指定 preferredOrgId 时按主任职 / lastActiveOrgId 依次回退定位组织")
    void resolve_fallsBackStarterOrgFromAssignmentAndLastActiveOrg() {
        UUID starterId = UUID.randomUUID();
        UUID leaderId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();

        SysOrgEntity org = org(orgId, null, "", leaderId);
        SysUserEntity starterEntity = user(starterId, "starter", "发起人");
        starterEntity.setLastActiveOrgId(orgId);

        // 无主任职 -> 回退到 lastActiveOrgId
        when(assignmentMapper.selectList(any())).thenReturn(List.of());
        when(userMapper.selectOne(any())).thenReturn(starterEntity);
        when(orgMapper.selectOne(any())).thenReturn(org);
        when(userMapper.selectList(any())).thenReturn(List.of(user(leaderId, "mgr", "部门主管")));

        var req = new SystemInternalParticipantController.ResolveParticipantsRequest(
                "", null, null, null, null,
                starterId.toString(), null,
                List.of(new SystemInternalParticipantController.StarterRule("DEPT_LEADER", null, false))
        );
        R<List<SystemInternalParticipantController.ResolvedUser>> resp = controller.resolve(req);
        assertEquals(1, resp.data().size());
        assertEquals("部门主管", resp.data().getFirst().displayName());
    }

    private SysUserEntity user(UUID id, String username, String nickname) {
        SysUserEntity u = new SysUserEntity();
        u.setId(id);
        u.setUsername(username);
        u.setNickname(nickname);
        u.setStatus(EnableStatus.ACTIVE.name());
        return u;
    }

    private SysOrgEntity org(UUID id, UUID parentId, String parentIds, UUID leaderId) {
        SysOrgEntity o = new SysOrgEntity();
        o.setId(id);
        o.setParentId(parentId);
        o.setParentIds(parentIds);
        o.setLeaderId(leaderId);
        o.setStatus(EnableStatus.ACTIVE.name());
        return o;
    }

    private SysUserAssignmentEntity assignment(UUID uid, UUID oid, String roleCode, boolean primary) {
        SysUserAssignmentEntity a = new SysUserAssignmentEntity();
        a.setUserId(uid);
        a.setOrgId(oid);
        a.setRoleCode(roleCode);
        a.setPrimary(primary);
        a.setStatus(EnableStatus.ACTIVE.name());
        return a;
    }
}
