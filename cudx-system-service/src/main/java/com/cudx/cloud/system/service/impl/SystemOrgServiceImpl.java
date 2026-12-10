package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.audit.AuditReporter;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.UserNameCacheService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 组织机构树管理服务实现（维护 {@code parentIds} 完整祖先路径、防环校验、子树级联更新/删除，
 * 并通过 Redis 批量查询拼接负责人名称）。
 */
@Service
public class SystemOrgServiceImpl implements SystemOrgService {

    private static final String DEFAULT_TENANT = "default";

    private final SysOrgMapper orgMapper;
    private final UserNameCacheService userNameCacheService;
    private final AuditReporter auditReporter;

    public SystemOrgServiceImpl(
            SysOrgMapper orgMapper,
            UserNameCacheService userNameCacheService,
            AuditReporter auditReporter
    ) {
        this.orgMapper = orgMapper;
        this.userNameCacheService = userNameCacheService;
        this.auditReporter = auditReporter;
    }

    @Override
    public List<OrgTreeNode> listOrgTree(String keyword, String status) {
        List<SysOrgEntity> all = orgMapper.selectList(new LambdaQueryWrapper<SysOrgEntity>()
                .eq(SysOrgEntity::getTenantId, DEFAULT_TENANT)
                .orderByAsc(SysOrgEntity::getSortOrder)
                .orderByAsc(SysOrgEntity::getCreatedAt));

        Map<UUID, SysOrgEntity> byId = new LinkedHashMap<>();
        List<UUID> leaderIds = new ArrayList<>();
        for (SysOrgEntity e : all) {
            byId.put(e.getId(), e);
            if (e.getLeaderId() != null) {
                leaderIds.add(e.getLeaderId());
            }
        }

        // 从 Redis Hash 批量获取负责人 ID -> 用户名称映射（缓存未命中自动回源 DB 并回填）
        Map<UUID, String> leaderNameMap = userNameCacheService.batchGetUserNames(leaderIds);

        boolean hasKeyword = StringUtils.hasText(keyword);
        boolean hasStatus = StringUtils.hasText(status);
        String kw = hasKeyword ? keyword.trim().toLowerCase(Locale.ROOT) : "";
        String st = hasStatus ? status.trim().toUpperCase(Locale.ROOT) : "";

        Set<UUID> keepIds;
        if (!hasKeyword && !hasStatus) {
            keepIds = byId.keySet();
        } else {
            keepIds = new HashSet<>();
            for (SysOrgEntity e : all) {
                String leaderName = e.getLeaderId() != null ? leaderNameMap.getOrDefault(e.getLeaderId(), "") : "";
                boolean matchKw = !hasKeyword
                        || containsIgnoreCase(e.getOrgName(), kw)
                        || containsIgnoreCase(e.getOrgCode(), kw)
                        || containsIgnoreCase(leaderName, kw);
                boolean matchStatus = !hasStatus || st.equalsIgnoreCase(e.getStatus());
                if (matchKw && matchStatus) {
                    keepIds.add(e.getId());
                    // 保留命中节点的全部祖先，确保树结构不发生断层
                    for (UUID ancestorId : parseParentIds(e.getParentIds())) {
                        if (byId.containsKey(ancestorId)) {
                            keepIds.add(ancestorId);
                        }
                    }
                }
            }
        }

        List<SysOrgEntity> filtered = all.stream()
                .filter(e -> keepIds.contains(e.getId()))
                .toList();

        return buildTree(filtered, byId, leaderNameMap);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OrgTreeNode createOrg(SaveOrgCommand cmd) {
        if (!StringUtils.hasText(cmd.orgCode())) {
            throw BusinessException.badRequest("机构编码不能为空");
        }
        if (!StringUtils.hasText(cmd.orgName())) {
            throw BusinessException.badRequest("机构名称不能为空");
        }
        String code = cmd.orgCode().trim();
        Long dup = orgMapper.selectCount(new LambdaQueryWrapper<SysOrgEntity>()
                .eq(SysOrgEntity::getOrgCode, code));
        if (dup != null && dup > 0) {
            throw new BusinessException(409, "机构编码已存在: " + code);
        }

        String parentIds = "";
        UUID parentId = cmd.parentId();
        if (parentId != null) {
            SysOrgEntity parent = orgMapper.selectById(parentId);
            if (parent == null) {
                throw BusinessException.notFound("上级机构不存在");
            }
            parentIds = appendPath(parent.getParentIds(), parent.getId());
        }

        OffsetDateTime now = OffsetDateTime.now();
        SysOrgEntity entity = new SysOrgEntity();
        entity.setId(UUID.randomUUID());
        entity.setTenantId(DEFAULT_TENANT);
        entity.setOrgCode(code);
        entity.setOrgName(cmd.orgName().trim());
        entity.setParentId(parentId);
        entity.setParentIds(parentIds);
        entity.setLeaderId(cmd.leaderId());
        entity.setPhone(safeTrim(cmd.phone()));
        entity.setEmail(safeTrim(cmd.email()));
        entity.setSortOrder(cmd.sortOrder() != null ? cmd.sortOrder() : 0);
        entity.setStatus(normalizeStatus(cmd.status()));
        entity.setRemark(safeTrim(cmd.remark()));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        orgMapper.insert(entity);
        auditReporter.recordDataChange("system", "sys_org", entity.getId().toString(),
                "CREATE", null, toOrgSnapshot(entity), "新增组织机构", null);

        Map<UUID, String> leaderNameMap = entity.getLeaderId() != null
                ? userNameCacheService.batchGetUserNames(List.of(entity.getLeaderId()))
                : Map.of();
        return toNode(entity, Map.of(), leaderNameMap, List.of());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OrgTreeNode updateOrg(UUID id, SaveOrgCommand cmd) {
        SysOrgEntity existing = orgMapper.selectById(id);
        if (existing == null) {
            throw BusinessException.notFound("组织机构不存在");
        }
        if (!StringUtils.hasText(cmd.orgName())) {
            throw BusinessException.badRequest("机构名称不能为空");
        }

        UUID newParentId = cmd.parentId();
        String newParentIds = "";
        if (newParentId != null) {
            if (newParentId.equals(id)) {
                throw BusinessException.badRequest("上级机构不能选择自身");
            }
            SysOrgEntity newParent = orgMapper.selectById(newParentId);
            if (newParent == null) {
                throw BusinessException.notFound("上级机构不存在");
            }
            if (parseParentIds(newParent.getParentIds()).contains(id)) {
                throw BusinessException.badRequest("上级机构不能选择自身的下级机构");
            }
            newParentIds = appendPath(newParent.getParentIds(), newParent.getId());
        }

        String oldParentIds = existing.getParentIds() != null ? existing.getParentIds() : "";
        boolean pathChanged = !Objects.equals(existing.getParentId(), newParentId)
                || !Objects.equals(oldParentIds, newParentIds);

        OffsetDateTime now = OffsetDateTime.now();
        orgMapper.update(null, new LambdaUpdateWrapper<SysOrgEntity>()
                .eq(SysOrgEntity::getId, id)
                .set(SysOrgEntity::getOrgName, cmd.orgName().trim())
                .set(SysOrgEntity::getParentId, newParentId)
                .set(SysOrgEntity::getParentIds, newParentIds)
                .set(SysOrgEntity::getLeaderId, cmd.leaderId())
                .set(SysOrgEntity::getPhone, safeTrim(cmd.phone()))
                .set(SysOrgEntity::getEmail, safeTrim(cmd.email()))
                .set(SysOrgEntity::getSortOrder, cmd.sortOrder() != null ? cmd.sortOrder() : existing.getSortOrder())
                .set(SysOrgEntity::getStatus, normalizeStatus(cmd.status()))
                .set(SysOrgEntity::getRemark, safeTrim(cmd.remark()))
                .set(SysOrgEntity::getUpdatedAt, now));

        // 若上级节点变更，级联更新所有子孙节点的 parentIds 路径
        if (pathChanged) {
            String oldSelfPath = appendPath(oldParentIds, id);
            String newSelfPath = appendPath(newParentIds, id);
            List<SysOrgEntity> descendants = findDescendants(oldSelfPath);
            for (SysOrgEntity child : descendants) {
                String childParentIds = child.getParentIds() != null ? child.getParentIds() : "";
                String updatedChildPath;
                if (childParentIds.equals(oldSelfPath)) {
                    updatedChildPath = newSelfPath;
                } else if (childParentIds.startsWith(oldSelfPath + ",")) {
                    updatedChildPath = newSelfPath + childParentIds.substring(oldSelfPath.length());
                } else {
                    continue;
                }
                orgMapper.update(null, new LambdaUpdateWrapper<SysOrgEntity>()
                        .eq(SysOrgEntity::getId, child.getId())
                        .set(SysOrgEntity::getParentIds, updatedChildPath)
                        .set(SysOrgEntity::getUpdatedAt, now));
            }
        }

        SysOrgEntity updated = orgMapper.selectById(id);
        auditReporter.recordDataChange("system", "sys_org", id.toString(),
                "UPDATE", toOrgSnapshot(existing), toOrgSnapshot(updated), "编辑组织机构", null);
        Map<UUID, String> leaderNameMap = updated.getLeaderId() != null
                ? userNameCacheService.batchGetUserNames(List.of(updated.getLeaderId()))
                : Map.of();
        return toNode(updated, Map.of(), leaderNameMap, List.of());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteOrg(UUID id) {
        SysOrgEntity existing = orgMapper.selectById(id);
        if (existing == null) {
            return;
        }
        String selfPath = appendPath(existing.getParentIds(), id);
        List<SysOrgEntity> descendants = findDescendants(selfPath);
        List<UUID> idsToDelete = new ArrayList<>();
        idsToDelete.add(id);
        for (SysOrgEntity child : descendants) {
            idsToDelete.add(child.getId());
        }
        orgMapper.delete(new LambdaQueryWrapper<SysOrgEntity>()
                .in(SysOrgEntity::getId, idsToDelete));
        auditReporter.recordDataChange("system", "sys_org", id.toString(),
                "DELETE", toOrgSnapshot(existing), null,
                "删除组织机构（含 " + descendants.size() + " 个子机构）", null);
    }

    private Map<String, Object> toOrgSnapshot(SysOrgEntity e) {
        if (e == null) return null;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("orgCode", e.getOrgCode());
        map.put("orgName", e.getOrgName());
        map.put("parentId", e.getParentId() != null ? e.getParentId().toString() : null);
        map.put("parentIds", e.getParentIds());
        map.put("leaderId", e.getLeaderId() != null ? e.getLeaderId().toString() : null);
        map.put("phone", e.getPhone());
        map.put("email", e.getEmail());
        map.put("sortOrder", e.getSortOrder());
        map.put("status", e.getStatus());
        map.put("remark", e.getRemark());
        return map;
    }

    private List<SysOrgEntity> findDescendants(String selfPath) {
        return orgMapper.selectList(new LambdaQueryWrapper<SysOrgEntity>()
                .eq(SysOrgEntity::getTenantId, DEFAULT_TENANT)
                .and(w -> w.eq(SysOrgEntity::getParentIds, selfPath)
                        .or()
                        .likeRight(SysOrgEntity::getParentIds, selfPath + ",")));
    }

    private List<OrgTreeNode> buildTree(List<SysOrgEntity> entities,
                                        Map<UUID, SysOrgEntity> allById,
                                        Map<UUID, String> leaderNameMap) {
        Map<UUID, List<SysOrgEntity>> childrenMap = new HashMap<>();
        Set<UUID> presentIds = new HashSet<>();
        for (SysOrgEntity e : entities) {
            presentIds.add(e.getId());
        }

        List<SysOrgEntity> roots = new ArrayList<>();
        for (SysOrgEntity e : entities) {
            if (e.getParentId() == null || !presentIds.contains(e.getParentId())) {
                roots.add(e);
            } else {
                childrenMap.computeIfAbsent(e.getParentId(), k -> new ArrayList<>()).add(e);
            }
        }

        List<OrgTreeNode> result = new ArrayList<>();
        for (SysOrgEntity root : roots) {
            result.add(buildSubTree(root, childrenMap, allById, leaderNameMap));
        }
        return result;
    }

    private OrgTreeNode buildSubTree(SysOrgEntity current,
                                     Map<UUID, List<SysOrgEntity>> childrenMap,
                                     Map<UUID, SysOrgEntity> allById,
                                     Map<UUID, String> leaderNameMap) {
        List<SysOrgEntity> directChildren = childrenMap.getOrDefault(current.getId(), List.of());
        List<OrgTreeNode> childNodes = new ArrayList<>(directChildren.size());
        for (SysOrgEntity c : directChildren) {
            childNodes.add(buildSubTree(c, childrenMap, allById, leaderNameMap));
        }
        return toNode(current, allById, leaderNameMap, childNodes);
    }

    private OrgTreeNode toNode(SysOrgEntity e,
                               Map<UUID, SysOrgEntity> allById,
                               Map<UUID, String> leaderNameMap,
                               List<OrgTreeNode> children) {
        String ancestorNames = resolveAncestorNames(e.getParentIds(), allById);
        String leaderName = e.getLeaderId() != null ? leaderNameMap.getOrDefault(e.getLeaderId(), "") : "";
        return new OrgTreeNode(
                e.getId(),
                e.getOrgCode(),
                e.getOrgName(),
                e.getParentId(),
                e.getParentIds() != null ? e.getParentIds() : "",
                ancestorNames,
                e.getLeaderId(),
                leaderName,
                e.getPhone() != null ? e.getPhone() : "",
                e.getEmail() != null ? e.getEmail() : "",
                e.getSortOrder() != null ? e.getSortOrder() : 0,
                e.getStatus() != null ? e.getStatus() : "ACTIVE",
                e.getRemark() != null ? e.getRemark() : "",
                e.getCreatedAt(),
                children
        );
    }

    private String resolveAncestorNames(String parentIds, Map<UUID, SysOrgEntity> allById) {
        if (!StringUtils.hasText(parentIds) || allById.isEmpty()) {
            return "";
        }
        List<String> names = new ArrayList<>();
        for (UUID aid : parseParentIds(parentIds)) {
            SysOrgEntity a = allById.get(aid);
            if (a != null) {
                names.add(a.getOrgName());
            }
        }
        return String.join(" / ", names);
    }

    private String appendPath(String parentIds, UUID id) {
        if (!StringUtils.hasText(parentIds)) {
            return id.toString();
        }
        return parentIds.trim() + "," + id;
    }

    private List<UUID> parseParentIds(String parentIds) {
        if (!StringUtils.hasText(parentIds)) {
            return List.of();
        }
        List<UUID> list = new ArrayList<>();
        for (String part : parentIds.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                try {
                    list.add(UUID.fromString(trimmed));
                } catch (IllegalArgumentException ignored) {
                    // ignore malformed segment
                }
            }
        }
        return list;
    }

    private boolean containsIgnoreCase(String value, String lowerKeyword) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerKeyword);
    }

    private String safeTrim(String val) {
        return val == null ? "" : val.trim();
    }

    private String normalizeStatus(String status) {
        return "DISABLED".equalsIgnoreCase(status) ? "DISABLED" : "ACTIVE";
    }
}
