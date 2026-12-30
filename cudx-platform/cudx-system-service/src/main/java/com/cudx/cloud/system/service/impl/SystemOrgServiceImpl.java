package com.cudx.cloud.system.service.impl;

import com.cudx.cloud.common.util.CudxBeanUtil;
import com.cudx.cloud.common.util.UuidV7Util;
import cn.hutool.core.util.ObjectUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.audit.context.DataChangeAuditContext;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.system.entity.SysOrgEntity;
import com.cudx.cloud.system.entity.SysRoleOrgScopeEntity;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import com.cudx.cloud.system.mapper.SysOrgMapper;
import com.cudx.cloud.system.mapper.SysRoleOrgScopeMapper;
import com.cudx.cloud.system.mapper.SysUserAssignmentMapper;
import com.cudx.cloud.system.service.AuthScopeCacheService;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.UserNameCacheService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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

    private static final Logger log = LoggerFactory.getLogger(SystemOrgServiceImpl.class);
    private static final String DEFAULT_TENANT = TenantConstants.DEFAULT_TENANT;

    private final SysOrgMapper orgMapper;
    private final UserNameCacheService userNameCacheService;
    private final SysRoleOrgScopeMapper roleOrgScopeMapper;
    private final SysUserAssignmentMapper userAssignmentMapper;
    private AuthScopeCacheService authScopeCacheService;

    /**
     * 构造方法，注入组织机构 Mapper、名称缓存服务及关联清理 Mapper。
     *
     * @param orgMapper            组织机构 Mapper
     * @param userNameCacheService 用户名称缓存服务
     * @param roleOrgScopeMapper   角色自定义组织范围 Mapper
     * @param userAssignmentMapper 用户多组织任职 Mapper
     */
    @Autowired
    public SystemOrgServiceImpl(
            SysOrgMapper orgMapper,
            UserNameCacheService userNameCacheService,
            SysRoleOrgScopeMapper roleOrgScopeMapper,
            SysUserAssignmentMapper userAssignmentMapper
    ) {
        this.orgMapper = orgMapper;
        this.userNameCacheService = userNameCacheService;
        this.roleOrgScopeMapper = roleOrgScopeMapper;
        this.userAssignmentMapper = userAssignmentMapper;
    }

    /**
     * 兼容构造方法（供不涉及关联清理的轻量单元测试使用）。
     *
     * @param orgMapper            组织机构 Mapper
     * @param userNameCacheService 用户名称缓存服务
     */
    public SystemOrgServiceImpl(
            SysOrgMapper orgMapper,
            UserNameCacheService userNameCacheService
    ) {
        this(orgMapper, userNameCacheService, null, null);
    }

    /**
     * 可选注入动态权限快照缓存服务，用于在组织树层级或状态变更后推进租户权限版本号。
     *
     * @param authScopeCacheService 动态权限快照缓存服务
     */
    @Autowired(required = false)
    public void setAuthScopeCacheService(AuthScopeCacheService authScopeCacheService) {
        this.authScopeCacheService = authScopeCacheService;
    }

    /**
     * 查询组织机构树，支持按关键字和状态过滤并自动保留祖先路径与负责人名称。
     *
     * @param keyword 机构名称、编码或负责人模糊关键字
     * @param status  机构状态筛选条件
     * @return 组织机构树列表
     */
    @Override
    public List<OrgTreeNode> listOrgTree(String keyword, String status) {
        String tenantId = resolveCurrentTenantId();
        List<SysOrgEntity> all = orgMapper.selectList(new LambdaQueryWrapper<SysOrgEntity>()
                .eq(SysOrgEntity::getTenantId, tenantId)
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

    /**
     * 新增组织机构节点，校验编码唯一性、计算祖先路径并记录审计日志。
     *
     * @param cmd 保存组织机构命令
     * @return 新创建的组织机构树节点
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新增组织机构")
    public OrgTreeNode createOrg(SaveOrgCommand cmd) {
        if (!StringUtils.hasText(cmd.orgCode())) {
            // 机构编码不能为空
            throw BusinessException.of(SystemErrorCode.ORG_CODE_REQUIRED);
        }
        if (!StringUtils.hasText(cmd.orgName())) {
            // 机构名称不能为空
            throw BusinessException.of(SystemErrorCode.ORG_NAME_REQUIRED);
        }
        String tenantId = resolveCurrentTenantId();
        String code = cmd.orgCode().trim();
        Long dup = orgMapper.selectCount(new LambdaQueryWrapper<SysOrgEntity>()
                .eq(SysOrgEntity::getTenantId, tenantId)
                .eq(SysOrgEntity::getOrgCode, code));
        if (dup != null && dup > 0) {
            // 机构编码已存在: {0}
            throw BusinessException.of(SystemErrorCode.ORG_CODE_EXISTS, code);
        }

        String parentIds = "";
        UUID parentId = cmd.parentId();
        if (parentId != null) {
            SysOrgEntity parent = orgMapper.selectById(parentId);
            if (parent == null || (parent.getTenantId() != null && !tenantId.equals(parent.getTenantId()))) {
                // 上级机构不存在
                throw BusinessException.of(SystemErrorCode.ORG_PARENT_NOT_FOUND);
            }
            parentIds = appendPath(parent.getParentIds(), parent.getId());
        }

        OffsetDateTime now = OffsetDateTime.now();
        SysOrgEntity entity = new SysOrgEntity();
        CudxBeanUtil.copyProperties(cmd, entity);
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setOrgCode(code);
        entity.setOrgName(cmd.orgName().trim());
        entity.setParentIds(parentIds);
        entity.setPhone(safeTrim(cmd.phone()));
        entity.setEmail(safeTrim(cmd.email()));
        entity.setSortOrder(ObjectUtil.defaultIfNull(cmd.sortOrder(), 0));
        entity.setStatus(normalizeStatus(cmd.status()));
        entity.setRemark(safeTrim(cmd.remark()));
        orgMapper.insert(entity);
        invalidateTenantAuthScope(tenantId);

        Map<UUID, String> leaderNameMap = entity.getLeaderId() != null
                ? userNameCacheService.batchGetUserNames(List.of(entity.getLeaderId()))
                : Map.of();
        return toNode(entity, Map.of(), leaderNameMap, List.of());
    }

    /**
     * 更新组织机构信息，校验上级防环并在层级变更时级联刷新子孙节点祖先路径。
     *
     * @param id  组织机构 ID
     * @param cmd 保存组织机构命令
     * @return 更新后的组织机构树节点
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("编辑组织机构")
    public OrgTreeNode updateOrg(UUID id, SaveOrgCommand cmd) {
        String tenantId = resolveCurrentTenantId();
        SysOrgEntity existing = orgMapper.selectById(id);
        if (existing == null || (existing.getTenantId() != null && !tenantId.equals(existing.getTenantId()))) {
            // 组织机构不存在
            throw BusinessException.of(SystemErrorCode.ORG_NOT_FOUND);
        }
        if (!StringUtils.hasText(cmd.orgName())) {
            // 机构名称不能为空
            throw BusinessException.of(SystemErrorCode.ORG_NAME_REQUIRED);
        }

        UUID newParentId = cmd.parentId();
        String newParentIds = "";
        if (newParentId != null) {
            if (newParentId.equals(id)) {
                // 上级机构不能选择自身
                throw BusinessException.of(SystemErrorCode.ORG_PARENT_SELF_FORBIDDEN);
            }
            SysOrgEntity newParent = orgMapper.selectById(newParentId);
            if (newParent == null || (newParent.getTenantId() != null && !tenantId.equals(newParent.getTenantId()))) {
                // 上级机构不存在
                throw BusinessException.of(SystemErrorCode.ORG_PARENT_NOT_FOUND);
            }
            if (parseParentIds(newParent.getParentIds()).contains(id)) {
                // 上级机构不能选择自身的下级机构
                throw BusinessException.of(SystemErrorCode.ORG_PARENT_DESCENDANT_FORBIDDEN);
            }
            newParentIds = appendPath(newParent.getParentIds(), newParent.getId());
        }

        String oldParentIds = existing.getParentIds() != null ? existing.getParentIds() : "";
        boolean pathChanged = !Objects.equals(existing.getParentId(), newParentId)
                || !Objects.equals(oldParentIds, newParentIds);

        String normalizedStatus = normalizeStatus(cmd.status());
        boolean statusChanged = !Objects.equals(existing.getStatus(), normalizedStatus);
        OffsetDateTime now = OffsetDateTime.now();
        orgMapper.update(new LambdaUpdateWrapper<SysOrgEntity>()
                .eq(SysOrgEntity::getId, id)
                .set(SysOrgEntity::getOrgName, cmd.orgName().trim())
                .set(SysOrgEntity::getParentId, newParentId)
                .set(SysOrgEntity::getParentIds, newParentIds)
                .set(SysOrgEntity::getLeaderId, cmd.leaderId())
                .set(SysOrgEntity::getPhone, safeTrim(cmd.phone()))
                .set(SysOrgEntity::getEmail, safeTrim(cmd.email()))
                .set(SysOrgEntity::getSortOrder, cmd.sortOrder() != null ? cmd.sortOrder() : existing.getSortOrder())
                .set(SysOrgEntity::getStatus, normalizedStatus)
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
                orgMapper.update(new LambdaUpdateWrapper<SysOrgEntity>()
                        .eq(SysOrgEntity::getId, child.getId())
                        .set(SysOrgEntity::getParentIds, updatedChildPath)
                        .set(SysOrgEntity::getUpdatedAt, now));
            }
        }
        if (pathChanged || statusChanged) {
            invalidateTenantAuthScope(tenantId);
        }

        SysOrgEntity updated = orgMapper.selectById(id);
        Map<UUID, String> leaderNameMap = updated.getLeaderId() != null
                ? userNameCacheService.batchGetUserNames(List.of(updated.getLeaderId()))
                : Map.of();
        return toNode(updated, Map.of(), leaderNameMap, List.of());
    }

    /**
     * 事务内级联删除指定组织机构及其所有下级子机构，并记录删除审计日志。
     *
     * @param id 组织机构 ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除组织机构", snapshot = true)
    public void deleteOrg(UUID id) {
        String tenantId = resolveCurrentTenantId();
        SysOrgEntity existing = orgMapper.selectById(id);
        if (existing == null || (existing.getTenantId() != null && !tenantId.equals(existing.getTenantId()))) {
            DataChangeAuditContext.skip();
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
                .eq(SysOrgEntity::getTenantId, tenantId)
                .in(SysOrgEntity::getId, idsToDelete));
        if (roleOrgScopeMapper != null) {
            roleOrgScopeMapper.delete(new LambdaQueryWrapper<SysRoleOrgScopeEntity>()
                    .eq(SysRoleOrgScopeEntity::getTenantId, tenantId)
                    .in(SysRoleOrgScopeEntity::getOrgId, idsToDelete));
        }
        if (userAssignmentMapper != null) {
            userAssignmentMapper.delete(new LambdaQueryWrapper<SysUserAssignmentEntity>()
                    .eq(SysUserAssignmentEntity::getTenantId, tenantId)
                    .in(SysUserAssignmentEntity::getOrgId, idsToDelete));
        }
        invalidateTenantAuthScope(tenantId);
        DataChangeAuditContext.putReason("删除组织机构（含 " + descendants.size() + " 个子机构）");
    }

    /**
     * 若权限快照缓存服务已装配，则推进指定租户的权限版本号触发权限快照失效。
     *
     * @param tenantId 租户标识
     */
    private void invalidateTenantAuthScope(String tenantId) {
        if (authScopeCacheService != null) {
            authScopeCacheService.invalidateTenant(tenantId);
        }
    }

    /**
     * 根据自身完整祖先路径查询所有下级子孙机构实体。
     *
     * @param selfPath 当前节点自身路径（{@code parentIds + "," + id}）
     * @return 所有子孙组织机构实体列表
     */
    private List<SysOrgEntity> findDescendants(String selfPath) {
        return orgMapper.selectList(new LambdaQueryWrapper<SysOrgEntity>()
                .eq(SysOrgEntity::getTenantId, resolveCurrentTenantId())
                .and(w -> w.eq(SysOrgEntity::getParentIds, selfPath)
                        .or()
                        .likeRight(SysOrgEntity::getParentIds, selfPath + ",")));
    }

    /**
     * 解析当前请求上下文中的租户标识（未透传时回退默认租户）。
     *
     * @return 生效的租户标识
     */
    private String resolveCurrentTenantId() {
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.tenantId() != null && !ctx.tenantId().isBlank()) {
            return ctx.tenantId().trim();
        }
        return DEFAULT_TENANT;
    }

    /**
     * 将平铺的组织机构实体列表组装为多棵顶级树结构。
     *
     * @param entities      待组装的机构实体列表
     * @param allById       全量机构按 ID 索引表（用于解析祖先名称）
     * @param leaderNameMap 负责人 ID 到名称映射表
     * @return 组织机构树根节点列表
     */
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

    /**
     * 递归构建单个组织机构节点及其子树。
     *
     * @param current       当前机构实体
     * @param childrenMap   按父级 ID 分组的直接子节点映射
     * @param allById       全量机构按 ID 索引表
     * @param leaderNameMap 负责人 ID 到名称映射表
     * @return 组装完成的组织机构树节点
     */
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

    /**
     * 将组织机构实体与子节点列表转换为树节点视图对象。
     *
     * @param e             组织机构实体
     * @param allById       全量机构按 ID 索引表
     * @param leaderNameMap 负责人 ID 到名称映射表
     * @param children      直接子节点列表
     * @return 组织机构树节点视图对象
     */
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
                e.getStatus() != null ? e.getStatus() : EnableStatus.ACTIVE.name(),
                e.getRemark() != null ? e.getRemark() : "",
                e.getCreatedAt(),
                children
        );
    }

    /**
     * 将逗号分隔的祖先 ID 路径解析为斜杠拼接的祖先机构名称链路。
     *
     * @param parentIds 逗号分隔的祖先机构 ID 字符串
     * @param allById   全量机构按 ID 索引表
     * @return 祖先机构名称链路字符串
     */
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

    /**
     * 在既有祖先路径后追加当前节点 ID 生成新路径。
     *
     * @param parentIds 既有祖先路径
     * @param id        待追加的机构 ID
     * @return 拼接后的祖先路径
     */
    private String appendPath(String parentIds, UUID id) {
        if (!StringUtils.hasText(parentIds)) {
            return id.toString();
        }
        return parentIds.trim() + "," + id;
    }

    /**
     * 解析逗号分隔的祖先机构 ID 字符串为有序 UUID 列表，忽略非法片段。
     *
     * @param parentIds 逗号分隔的祖先机构 ID 字符串
     * @return 解析后的祖先 UUID 列表
     */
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
                } catch (IllegalArgumentException ex) {
                    log.warn("忽略组织祖先路径中格式非法的 UUID 片段: segment={}, parentIds={}", trimmed, parentIds);
                }
            }
        }
        return list;
    }

    /**
     * 忽略大小写判断目标字符串是否包含指定小写关键字。
     *
     * @param value        待检查字符串
     * @param lowerKeyword 已转小写的关键字
     * @return 包含返回 {@code true}，否则返回 {@code false}
     */
    private boolean containsIgnoreCase(String value, String lowerKeyword) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerKeyword);
    }

    /**
     * 安全去除字符串首尾空白，入参为 {@code null} 时返回空串。
     *
     * @param val 原始字符串
     * @return 去空白后的非空字符串
     */
    private String safeTrim(String val) {
        return val == null ? "" : val.trim();
    }

    /**
     * 利用 {@code sys_org.parent_ids} 祖先路径查询指定组织及所有子孙组织 ID 列表。
     *
     * @param tenantId  租户 ID
     * @param rootOrgId 根组织 ID
     * @return 包含自身及全部子孙组织的 ID 列表
     */
    @Override
    public List<UUID> resolveOrgSubtreeIds(String tenantId, UUID rootOrgId) {
        if (rootOrgId == null) {
            return List.of();
        }
        String rootStr = rootOrgId.toString();
        List<SysOrgEntity> allOrgs = orgMapper.selectList(
                new LambdaQueryWrapper<SysOrgEntity>()
                        .select(SysOrgEntity::getId, SysOrgEntity::getParentIds)
                        .eq(SysOrgEntity::getTenantId, tenantId)
        );
        List<UUID> result = new ArrayList<>();
        result.add(rootOrgId);
        for (SysOrgEntity org : allOrgs) {
            if (rootOrgId.equals(org.getId())) {
                continue;
            }
            String parentIds = org.getParentIds();
            if (parentIds != null && !parentIds.isBlank()) {
                for (String pid : parentIds.split(",")) {
                    if (rootStr.equals(pid.trim())) {
                        result.add(org.getId());
                        break;
                    }
                }
            }
        }
        return result;
    }

    /**
     * 规范化机构状态值，仅识别 {@code DISABLED}，其余均归为 {@code ACTIVE}。
     *
     * @param status 原始状态字符串
     * @return 规范化后的状态字符串
     */
    private String normalizeStatus(String status) {
        return EnableStatus.DISABLED.name().equalsIgnoreCase(status)
                ? EnableStatus.DISABLED.name()
                : EnableStatus.ACTIVE.name();
    }
}
