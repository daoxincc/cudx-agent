package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.admin.entity.AgentAppVersionAssetEntity;
import com.cudx.cloud.admin.entity.AgentAppVersionEntity;
import com.cudx.cloud.admin.mapper.AgentAppVersionAssetMapper;
import com.cudx.cloud.api.admin.enums.AssetType;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 读取和写入 Agent 应用版本绑定的知识库、技能、工具与 MCP 服务。
 */
@Slf4j
final class AgentAppVersionAssets {

    private final AgentAppVersionAssetMapper versionAssetMapper;

    /**
     * 初始化版本资产存取依赖。
     *
     * @param versionAssetMapper 应用版本资产绑定 Mapper
     */
    AgentAppVersionAssets(AgentAppVersionAssetMapper versionAssetMapper) {
        this.versionAssetMapper = versionAssetMapper;
    }

    /**
     * 删除指定租户内应用的全部版本资产绑定。
     *
     * @param appId 应用 ID
     * @param tenantId 租户 ID
     */
    void deleteForApp(UUID appId, String tenantId) {
        versionAssetMapper.delete(new LambdaQueryWrapper<AgentAppVersionAssetEntity>()
                .eq(AgentAppVersionAssetEntity::getAppId, appId)
                .eq(AgentAppVersionAssetEntity::getTenantId, tenantId));
    }

    /** 单版本多对多资产绑定聚合快照。 */
    record VersionAssets(
            List<UUID> kbIds,
            List<String> skillNames,
            List<String> toolCodes,
            List<String> mcpServerIds
    ) {
        static final VersionAssets EMPTY = new VersionAssets(List.of(), List.of(), List.of(), List.of());
    }

    /**
     * 加载单个版本绑定的多对多资产集合。
     *
     * @param version 应用版本
     * @return 该版本绑定的资产聚合快照
     */
    VersionAssets loadVersionAssets(AgentAppVersionEntity version) {
        if (version == null || version.getId() == null) {
            return VersionAssets.EMPTY;
        }
        return loadVersionAssetsMap(version.getTenantId(), Map.of(version.getId(), version))
                .getOrDefault(version.getId(), VersionAssets.EMPTY);
    }

    /**
     * 批量加载多个版本绑定的多对多资产集合（避免 N+1 查询）。
     *
     * @param tenantId 目标租户
     * @param versions 已验证归属的版本集合
     * @return 版本主键到资产聚合快照的映射
     */
    Map<UUID, VersionAssets> loadVersionAssetsMap(String tenantId, Map<UUID, AgentAppVersionEntity> versions) {
        if (versions.isEmpty()) {
            return Map.of();
        }
        List<AgentAppVersionAssetEntity> rows = versionAssetMapper.selectList(
                new LambdaQueryWrapper<AgentAppVersionAssetEntity>()
                        .eq(AgentAppVersionAssetEntity::getTenantId, tenantId)
                        .in(AgentAppVersionAssetEntity::getVersionId, versions.keySet())
                        .orderByAsc(AgentAppVersionAssetEntity::getSortOrder)
                        .orderByAsc(AgentAppVersionAssetEntity::getCreatedAt));
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<UUID>> kbMap = new LinkedHashMap<>();
        Map<UUID, List<String>> skillMap = new LinkedHashMap<>();
        Map<UUID, List<String>> toolMap = new LinkedHashMap<>();
        Map<UUID, List<String>> mcpMap = new LinkedHashMap<>();
        Set<UUID> touchedVersions = new LinkedHashSet<>();
        for (AgentAppVersionAssetEntity row : rows) {
            if (row.getVersionId() == null || row.getAssetType() == null || row.getAssetId() == null) {
                continue;
            }
            UUID verId = row.getVersionId();
            AgentAppVersionEntity owner = versions.get(verId);
            if (owner == null || !Objects.equals(owner.getAppId(), row.getAppId())) {
                continue;
            }
            touchedVersions.add(verId);
            String type = row.getAssetType();
            String assetId = row.getAssetId().trim();
            if (assetId.isEmpty()) {
                continue;
            }
            if (AssetType.KB.name().equals(type)) {
                try {
                    kbMap.computeIfAbsent(verId, k -> new ArrayList<>()).add(UUID.fromString(assetId));
                } catch (IllegalArgumentException ex) {
                    log.warn("忽略非法知识库 UUID 绑定记录: versionId={}, assetId={}", verId, assetId);
                }
            } else if (AssetType.SKILL.name().equals(type)) {
                skillMap.computeIfAbsent(verId, k -> new ArrayList<>()).add(assetId);
            } else if (AssetType.TOOL.name().equals(type)) {
                toolMap.computeIfAbsent(verId, k -> new ArrayList<>()).add(assetId);
            } else if (AssetType.MCP.name().equals(type)) {
                mcpMap.computeIfAbsent(verId, k -> new ArrayList<>()).add(assetId);
            }
        }
        Map<UUID, VersionAssets> result = new LinkedHashMap<>(touchedVersions.size());
        for (UUID verId : touchedVersions) {
            result.put(verId, new VersionAssets(
                    List.copyOf(kbMap.getOrDefault(verId, List.of())),
                    List.copyOf(skillMap.getOrDefault(verId, List.of())),
                    List.copyOf(toolMap.getOrDefault(verId, List.of())),
                    List.copyOf(mcpMap.getOrDefault(verId, List.of()))
            ));
        }
        return result;
    }

    /**
     * 全量替换指定版本的多对多资产绑定记录。
     *
     * @param version 目标应用版本实体
     * @param assets  新的版本资产聚合快照
     */
    void replaceVersionAssets(AgentAppVersionEntity version, VersionAssets assets) {
        versionAssetMapper.delete(new LambdaQueryWrapper<AgentAppVersionAssetEntity>()
                .eq(AgentAppVersionAssetEntity::getTenantId, version.getTenantId())
                .eq(AgentAppVersionAssetEntity::getAppId, version.getAppId())
                .eq(AgentAppVersionAssetEntity::getVersionId, version.getId()));
        if (assets == null) {
            return;
        }
        List<String> kbStrings = assets.kbIds().stream().filter(Objects::nonNull).map(UUID::toString).toList();
        insertAssetBindings(version, AssetType.KB, kbStrings);
        insertAssetBindings(version, AssetType.SKILL, assets.skillNames());
        insertAssetBindings(version, AssetType.TOOL, assets.toolCodes());
        insertAssetBindings(version, AssetType.MCP, assets.mcpServerIds());
    }

    /**
     * 按顺序批量写入指定类型的版本资产关联行（自动去重）。
     *
     * @param version   目标应用版本实体
     * @param assetType 资产类型枚举
     * @param assetIds  资产标识列表
     */
    private void insertAssetBindings(AgentAppVersionEntity version, AssetType assetType, List<String> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) {
            return;
        }
        List<String> uniqueIds = assetIds.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
        OffsetDateTime now = OffsetDateTime.now();
        for (int i = 0; i < uniqueIds.size(); i++) {
            AgentAppVersionAssetEntity entity = new AgentAppVersionAssetEntity();
            entity.setId(UuidV7Util.nextId());
            entity.setTenantId(version.getTenantId());
            entity.setAppId(version.getAppId());
            entity.setVersionId(version.getId());
            entity.setAssetType(assetType.name());
            entity.setAssetId(uniqueIds.get(i));
            entity.setSortOrder(i);
            versionAssetMapper.insert(entity);
        }
    }
}
