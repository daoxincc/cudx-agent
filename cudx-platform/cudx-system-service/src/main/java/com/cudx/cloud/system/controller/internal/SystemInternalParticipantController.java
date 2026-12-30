package com.cudx.cloud.system.controller.internal;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.system.enums.StarterRuleType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 内部参与者批量展开控制器（仅限微服务内网调用，网关已禁止外部访问 {@code /api/v1/system/internal/**}）。
 * <p>
 * 供工作流引擎、通知中心等服务将混合配置的「人员 + 角色 + 组织全部成员 + 组织负责人」实时展开为去重后的活跃用户列表。
 */
@Slf4j
@Hidden
@RestController
@RequestMapping("/system/internal/participants")
public class SystemInternalParticipantController {

    private final SysUserMapper userMapper;
    private final SysOrgMapper orgMapper;
    private final SysUserAssignmentMapper assignmentMapper;

    public SystemInternalParticipantController(
            SysUserMapper userMapper,
            SysOrgMapper orgMapper,
            SysUserAssignmentMapper assignmentMapper
    ) {
        this.userMapper = userMapper;
        this.orgMapper = orgMapper;
        this.assignmentMapper = assignmentMapper;
    }

    /**
     * 发起人维度展开规则。
     *
     * @param ruleType          规则类型：{@code SELF} / {@code DEPT_LEADER} / {@code UPPER_LEADER} / {@code DEPT_MEMBERS}
     * @param level             向上级数（仅 {@code UPPER_LEADER} 生效，1 表示直接上级部门）
     * @param escalateIfStarter 当解析出的部门负责人为发起人本人时，是否向上顺延寻找上级负责人（默认 false）
     */
    public record StarterRule(
            String ruleType,
            Integer level,
            Boolean escalateIfStarter
    ) {}

    /**
     * 参与者批量解析请求。
     *
     * @param tenantId     租户 ID（为空默认 default）
     * @param userIds      直接指定的用户 ID 列表
     * @param roleCodes    按角色展开的角色编码列表
     * @param orgMemberIds 按组织展开全部成员的组织 ID 列表
     * @param orgLeaderIds 按组织展开负责人的组织 ID 列表
     * @param starterId    流程发起人用户 ID（用于解析发起人维度规则）
     * @param starterOrgId 流程发起时的组织 ID（可选，优先用于定位发起人所属部门）
     * @param starterRules 发起人维度展开规则列表
     */
    public record ResolveParticipantsRequest(
            String tenantId,
            List<String> userIds,
            List<String> roleCodes,
            List<String> orgMemberIds,
            List<String> orgLeaderIds,
            String starterId,
            String starterOrgId,
            List<StarterRule> starterRules
    ) {}

    /**
     * 解析后的活跃用户信息。
     *
     * @param id          用户 ID 字符串
     * @param username    登录账号
     * @param displayName 展示名称（优先昵称，其次账号）
     */
    public record ResolvedUser(
            String id,
            String username,
            String displayName
    ) {}

    /**
     * 将混合参与者配置实时展开为去重且启用状态的活跃用户列表。
     *
     * @param req 参与者展开请求
     * @return 去重后的活跃用户列表
     */
    @PostMapping("/resolve")
    public R<List<ResolvedUser>> resolve(@RequestBody ResolveParticipantsRequest req) {
        if (req == null) {
            return R.ok(List.of());
        }
        String tenantId = (req.tenantId() == null || req.tenantId().isBlank())
                ? TenantConstants.DEFAULT_TENANT : req.tenantId().trim();
        Set<UUID> candidateUserIds = new LinkedHashSet<>();

        // 1. 直接指定的人员
        for (UUID uid : parseUuids(req.userIds())) {
            candidateUserIds.add(uid);
        }

        // 2. 按角色展开在职成员
        List<String> roleCodes = normalizeStrings(req.roleCodes());
        if (!roleCodes.isEmpty()) {
            List<SysUserAssignmentEntity> roleAssignments = assignmentMapper.selectList(
                    new LambdaQueryWrapper<SysUserAssignmentEntity>()
                            .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                            .eq(SysUserAssignmentEntity::getStatus, EnableStatus.ACTIVE.name())
                            .in(SysUserAssignmentEntity::getRoleCode, roleCodes)
            );
            for (SysUserAssignmentEntity assignment : roleAssignments) {
                if (assignment.getUserId() != null) {
                    candidateUserIds.add(assignment.getUserId());
                }
            }
        }

        // 3. 按组织展开全部在职成员
        List<UUID> memberOrgIds = parseUuids(req.orgMemberIds());
        if (!memberOrgIds.isEmpty()) {
            List<SysUserAssignmentEntity> orgAssignments = assignmentMapper.selectList(
                    new LambdaQueryWrapper<SysUserAssignmentEntity>()
                            .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                            .eq(SysUserAssignmentEntity::getStatus, EnableStatus.ACTIVE.name())
                            .in(SysUserAssignmentEntity::getOrgId, memberOrgIds)
            );
            for (SysUserAssignmentEntity assignment : orgAssignments) {
                if (assignment.getUserId() != null) {
                    candidateUserIds.add(assignment.getUserId());
                }
            }
        }

        // 4. 按组织展开负责人
        List<UUID> leaderOrgIds = parseUuids(req.orgLeaderIds());
        if (!leaderOrgIds.isEmpty()) {
            List<SysOrgEntity> orgs = orgMapper.selectList(
                    new LambdaQueryWrapper<SysOrgEntity>()
                            .eq(SysOrgEntity::getTenantId, tenantId)
                            .eq(SysOrgEntity::getStatus, EnableStatus.ACTIVE.name())
                            .in(SysOrgEntity::getId, leaderOrgIds)
            );
            for (SysOrgEntity org : orgs) {
                if (org.getLeaderId() != null) {
                    candidateUserIds.add(org.getLeaderId());
                }
            }
        }

        // 5. 按发起人维度规则展开（本人 / 部门负责人 / 第 N 级上级负责人 / 同部门成员）
        if (req.starterRules() != null && !req.starterRules().isEmpty()) {
            resolveStarterRules(tenantId, req, candidateUserIds);
        }

        if (candidateUserIds.isEmpty()) {
            return R.ok(List.of());
        }

        // 5. 批量查询并仅保留 ACTIVE 状态用户，保持原有添加顺序
        List<SysUserEntity> activeUsers = userMapper.selectList(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, tenantId)
                        .eq(SysUserEntity::getStatus, EnableStatus.ACTIVE.name())
                        .in(SysUserEntity::getId, candidateUserIds)
        );
        Map<UUID, SysUserEntity> activeMap = new LinkedHashMap<>();
        for (SysUserEntity user : activeUsers) {
            activeMap.put(user.getId(), user);
        }

        List<ResolvedUser> result = new ArrayList<>();
        for (UUID uid : candidateUserIds) {
            SysUserEntity user = activeMap.get(uid);
            if (user == null) {
                continue;
            }
            String displayName = (user.getNickname() != null && !user.getNickname().isBlank())
                    ? user.getNickname().trim()
                    : user.getUsername();
            result.add(new ResolvedUser(user.getId().toString(), user.getUsername(), displayName));
        }
        return R.ok(result);
    }

    /**
     * 按发起人维度规则（本人、本部门负责人、上级部门负责人、同部门成员）展开候选参与者 ID。
     *
     * @param tenantId         租户标识
     * @param req              参与者展开请求
     * @param candidateUserIds 候选用户 ID 收集集合
     */
    private void resolveStarterRules(
            String tenantId,
            ResolveParticipantsRequest req,
            Set<UUID> candidateUserIds
    ) {
        UUID starterUuid = tryParseUuid(req.starterId());
        if (starterUuid == null) {
            log.warn("发起人标识为空或格式非法，跳过发起人维度参与者规则展开: starterId={}", req.starterId());
            return;
        }
        SysOrgEntity starterOrg = null;
        boolean orgResolved = false;

        for (StarterRule rule : req.starterRules()) {
            if (rule == null || rule.ruleType() == null || rule.ruleType().isBlank()) {
                continue;
            }
            String type = rule.ruleType().trim().toUpperCase(Locale.ROOT);
            if (StarterRuleType.SELF.name().equals(type)) {
                candidateUserIds.add(starterUuid);
                continue;
            }
            if (!orgResolved) {
                starterOrg = resolveStarterOrg(tenantId, starterUuid, req.starterOrgId());
                orgResolved = true;
            }
            if (starterOrg == null) {
                log.warn("发起人无有效所属组织，跳过参与者规则展开: starterId={}, ruleType={}", starterUuid, type);
                continue;
            }
            boolean escalate = Boolean.TRUE.equals(rule.escalateIfStarter());
            if (StarterRuleType.DEPT_LEADER.name().equals(type)) {
                UUID leader = resolveOrgLeaderWithEscalation(tenantId, starterOrg, starterUuid, escalate);
                if (leader != null) {
                    candidateUserIds.add(leader);
                }
            } else if (StarterRuleType.UPPER_LEADER.name().equals(type)) {
                int level = (rule.level() == null || rule.level() < 1) ? 1 : Math.min(rule.level(), 10);
                UUID leader = resolveUpperOrgLeader(tenantId, starterOrg, level, escalate ? starterUuid : null);
                if (leader != null) {
                    candidateUserIds.add(leader);
                }
            } else if (StarterRuleType.DEPT_MEMBERS.name().equals(type)) {
                List<SysUserAssignmentEntity> members = assignmentMapper.selectList(
                        new LambdaQueryWrapper<SysUserAssignmentEntity>()
                                .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                                .eq(SysUserAssignmentEntity::getStatus, EnableStatus.ACTIVE.name())
                                .eq(SysUserAssignmentEntity::getOrgId, starterOrg.getId())
                );
                for (SysUserAssignmentEntity m : members) {
                    if (m.getUserId() != null) {
                        candidateUserIds.add(m.getUserId());
                    }
                }
            }
        }
    }

    /**
     * 按优先级定位发起人所属有效组织：显式指定组织 &gt; 主任职组织 &gt; 上次激活组织 &gt; 首个在职组织。
     *
     * @param tenantId       租户标识
     * @param starterUuid    发起人用户 ID
     * @param preferredOrgId 优先使用的发起组织 ID
     * @return 发起人所属启用组织实体，找不到时返回 {@code null}
     */
    private SysOrgEntity resolveStarterOrg(String tenantId, UUID starterUuid, String preferredOrgId) {
        UUID preferredUuid = tryParseUuid(preferredOrgId);
        if (preferredUuid != null) {
            SysOrgEntity preferred = findActiveOrg(tenantId, preferredUuid);
            if (preferred != null) {
                return preferred;
            }
        }
        List<SysUserAssignmentEntity> assignments = assignmentMapper.selectList(
                new LambdaQueryWrapper<SysUserAssignmentEntity>()
                        .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                        .eq(SysUserAssignmentEntity::getStatus, EnableStatus.ACTIVE.name())
                        .eq(SysUserAssignmentEntity::getUserId, starterUuid)
        );
        for (SysUserAssignmentEntity a : assignments) {
            if (Boolean.TRUE.equals(a.getPrimary()) && a.getOrgId() != null) {
                SysOrgEntity org = findActiveOrg(tenantId, a.getOrgId());
                if (org != null) {
                    return org;
                }
            }
        }
        SysUserEntity user = userMapper.selectOne(
                new LambdaQueryWrapper<SysUserEntity>()
                        .eq(SysUserEntity::getTenantId, tenantId)
                        .eq(SysUserEntity::getId, starterUuid)
        );
        if (user != null && user.getLastActiveOrgId() != null) {
            SysOrgEntity org = findActiveOrg(tenantId, user.getLastActiveOrgId());
            if (org != null) {
                return org;
            }
        }
        for (SysUserAssignmentEntity a : assignments) {
            if (a.getOrgId() != null) {
                SysOrgEntity org = findActiveOrg(tenantId, a.getOrgId());
                if (org != null) {
                    return org;
                }
            }
        }
        return null;
    }

    /**
     * 在指定租户下查询启用状态的组织实体。
     *
     * @param tenantId 租户标识
     * @param orgId    组织 ID
     * @return 启用状态的组织实体，不存在或已停用时返回 {@code null}
     */
    private SysOrgEntity findActiveOrg(String tenantId, UUID orgId) {
        return orgMapper.selectOne(
                new LambdaQueryWrapper<SysOrgEntity>()
                        .eq(SysOrgEntity::getTenantId, tenantId)
                        .eq(SysOrgEntity::getStatus, EnableStatus.ACTIVE.name())
                        .eq(SysOrgEntity::getId, orgId)
        );
    }

    /**
     * 解析部门负责人；当允许顺延且本级负责人为空或恰为发起人本人时，自动沿组织链向上寻找上级负责人。
     *
     * @param tenantId    租户标识
     * @param org         当前部门实体
     * @param starterUuid 发起人用户 ID
     * @param escalate    是否允许向上顺延
     * @return 负责人用户 ID 或 {@code null}
     */
    private UUID resolveOrgLeaderWithEscalation(
            String tenantId,
            SysOrgEntity org,
            UUID starterUuid,
            boolean escalate
    ) {
        UUID leader = org.getLeaderId();
        if (leader != null && (!escalate || !leader.equals(starterUuid))) {
            return leader;
        }
        if (!escalate) {
            return null;
        }
        // 本级负责人为空或为发起人本人时，沿 parentIds 向上顺延查找
        return resolveUpperOrgLeader(tenantId, org, 1, starterUuid);
    }

    /**
     * 沿组织祖先链向上查找第 N 级上级组织负责人，必要时跳过需回避的用户（如发起人本人）。
     *
     * @param tenantId    租户标识
     * @param starterOrg  发起人当前组织实体
     * @param level       向上级数（从 1 开始）
     * @param avoidUserId 需要回避的用户 ID（可为空）
     * @return 上级组织负责人用户 ID 或 {@code null}
     */
    private UUID resolveUpperOrgLeader(
            String tenantId,
            SysOrgEntity starterOrg,
            int level,
            UUID avoidUserId
    ) {
        List<UUID> ancestorChain = parseAncestorIds(starterOrg);
        if (ancestorChain.isEmpty()) {
            return null;
        }
        // ancestorChain 顺序为 [根组织, ..., 直接父组织]，向上第 level 级对应下标 size - level
        int startIdx = Math.max(0, ancestorChain.size() - level);
        List<SysOrgEntity> ancestorOrgs = orgMapper.selectList(
                new LambdaQueryWrapper<SysOrgEntity>()
                        .eq(SysOrgEntity::getTenantId, tenantId)
                        .eq(SysOrgEntity::getStatus, EnableStatus.ACTIVE.name())
                        .in(SysOrgEntity::getId, ancestorChain)
        );
        Map<UUID, SysOrgEntity> orgMap = new LinkedHashMap<>();
        for (SysOrgEntity o : ancestorOrgs) {
            orgMap.put(o.getId(), o);
        }
        for (int idx = startIdx; idx >= 0; idx--) {
            SysOrgEntity target = orgMap.get(ancestorChain.get(idx));
            if (target == null || target.getLeaderId() == null) {
                if (avoidUserId == null) {
                    return null;
                }
                continue;
            }
            if (avoidUserId == null || !target.getLeaderId().equals(avoidUserId)) {
                return target.getLeaderId();
            }
        }
        return null;
    }

    /**
     * 解析组织的祖先路径 ID 列表（从根组织到直接父组织），路径为空时回退直接父级 ID。
     *
     * @param org 组织实体
     * @return 祖先组织 ID 有序列表
     */
    private List<UUID> parseAncestorIds(SysOrgEntity org) {
        List<UUID> result = new ArrayList<>();
        if (org.getParentIds() != null && !org.getParentIds().isBlank()) {
            for (String part : org.getParentIds().split(",")) {
                UUID uid = tryParseUuid(part);
                if (uid != null) {
                    result.add(uid);
                }
            }
        }
        if (result.isEmpty() && org.getParentId() != null) {
            result.add(org.getParentId());
        }
        return result;
    }

    /**
     * 尝试解析单个 UUID 字符串，为空或格式非法时记录告警并返回 {@code null}。
     *
     * @param raw 原始 UUID 字符串
     * @return UUID 实例或 {@code null}
     */
    private UUID tryParseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            log.warn("忽略格式非法的 UUID 字符串: raw={}", raw);
            return null;
        }
    }

    /**
     * 批量解析字符串列表中的合法 UUID，非法条目记录告警并跳过。
     *
     * @param rawList 原始 UUID 字符串列表
     * @return 合法 UUID 列表
     */
    private List<UUID> parseUuids(List<String> rawList) {
        if (rawList == null || rawList.isEmpty()) {
            return List.of();
        }
        List<UUID> result = new ArrayList<>();
        for (String raw : rawList) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                result.add(UUID.fromString(raw.trim()));
            } catch (IllegalArgumentException ex) {
                log.warn("参与者展开请求中包含格式非法的 UUID，已忽略: raw={}", raw);
            }
        }
        return result;
    }

    /**
     * 过滤空白项并对非空字符串执行去首尾空白归一化。
     *
     * @param rawList 原始字符串列表
     * @return 归一化后的非空字符串列表
     */
    private List<String> normalizeStrings(List<String> rawList) {
        if (rawList == null || rawList.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String raw : rawList) {
            if (raw != null && !raw.isBlank()) {
                result.add(raw.trim());
            }
        }
        return result;
    }
}
