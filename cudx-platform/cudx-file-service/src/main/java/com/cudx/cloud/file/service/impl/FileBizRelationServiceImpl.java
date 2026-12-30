package com.cudx.cloud.file.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.file.enums.FileErrorCode;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.api.file.dto.FileBizBatchQueryRequest;
import com.cudx.cloud.api.file.dto.FileBizBindRequest;
import com.cudx.cloud.file.dto.FileBizQueryRequest;
import com.cudx.cloud.api.file.dto.FileBizRelationVO;
import com.cudx.cloud.api.file.dto.FileBizUnbindRequest;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.file.entity.FileBizRelationEntity;
import com.cudx.cloud.file.entity.FileObjectEntity;
import com.cudx.cloud.file.enums.FileAccessLevel;
import com.cudx.cloud.file.mapper.FileBizRelationMapper;
import com.cudx.cloud.file.mapper.FileObjectMapper;
import com.cudx.cloud.file.service.FileBizRelationService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 文件与业务单据关联管理服务实现类。
 */
@Service
public class FileBizRelationServiceImpl implements FileBizRelationService {

    private static final String DEFAULT_BIZ_FIELD = "DEFAULT";
    private static final String PUBLIC_URL_PREFIX = "/api/v1/files/public/";

    private final FileBizRelationMapper relationMapper;
    private final FileObjectMapper fileObjectMapper;

    /**
     * 构造方法，注入文件业务关联与文件元数据 Mapper。
     *
     * @param relationMapper   文件业务关联 Mapper
     * @param fileObjectMapper 文件元数据 Mapper
     */
    public FileBizRelationServiceImpl(
            FileBizRelationMapper relationMapper,
            FileObjectMapper fileObjectMapper
    ) {
        this.relationMapper = relationMapper;
        this.fileObjectMapper = fileObjectMapper;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<FileBizRelationVO> bindFiles(FileBizBindRequest request) {
        String tenantId = normalizeTenant(request != null ? request.tenantId() : null);
        String bizType = requireBizType(request != null ? request.bizType() : null);
        String bizId = requireBizId(request != null ? request.bizId() : null);
        String bizField = normalizeBizField(request.bizField());
        List<UUID> fileIds = deduplicateFileIds(request.fileIds());
        if (fileIds.isEmpty()) {
            return listByBiz(new FileBizQueryRequest(tenantId, bizType, bizId, bizField));
        }
        ensureFilesExist(tenantId, fileIds);

        List<FileBizRelationEntity> existingRows = relationMapper.selectList(
                new LambdaQueryWrapper<FileBizRelationEntity>()
                        .eq(FileBizRelationEntity::getTenantId, tenantId)
                        .eq(FileBizRelationEntity::getBizType, bizType)
                        .eq(FileBizRelationEntity::getBizId, bizId)
                        .eq(FileBizRelationEntity::getBizField, bizField)
                        .orderByAsc(FileBizRelationEntity::getSortOrder)
                        .orderByAsc(FileBizRelationEntity::getCreatedAt)
        );
        Set<UUID> existingFileIds = new LinkedHashSet<>();
        int nextSort = 0;
        for (FileBizRelationEntity row : existingRows) {
            existingFileIds.add(row.getFileId());
            if (row.getSortOrder() != null && row.getSortOrder() >= nextSort) {
                nextSort = row.getSortOrder() + 1;
            }
        }

        OffsetDateTime now = OffsetDateTime.now();
        String operator = StrUtil.trimToNull(request.operatorId());
        for (UUID fileId : fileIds) {
            if (existingFileIds.contains(fileId)) {
                continue;
            }
            FileBizRelationEntity entity = new FileBizRelationEntity();
            entity.setId(UuidV7Util.nextId());
            entity.setTenantId(tenantId);
            entity.setFileId(fileId);
            entity.setBizType(bizType);
            entity.setBizId(bizId);
            entity.setBizField(bizField);
            entity.setSortOrder(nextSort++);
            if (operator != null && !operator.isBlank()) {
                entity.setCreatedBy(operator);
            }
            relationMapper.insert(entity);
        }
        return listByBiz(new FileBizQueryRequest(tenantId, bizType, bizId, bizField));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<FileBizRelationVO> replaceFiles(FileBizBindRequest request) {
        String tenantId = normalizeTenant(request != null ? request.tenantId() : null);
        String bizType = requireBizType(request != null ? request.bizType() : null);
        String bizId = requireBizId(request != null ? request.bizId() : null);
        String bizField = normalizeBizField(request.bizField());
        List<UUID> fileIds = deduplicateFileIds(request.fileIds());
        if (!fileIds.isEmpty()) {
            ensureFilesExist(tenantId, fileIds);
        }

        relationMapper.delete(
                new LambdaQueryWrapper<FileBizRelationEntity>()
                        .eq(FileBizRelationEntity::getTenantId, tenantId)
                        .eq(FileBizRelationEntity::getBizType, bizType)
                        .eq(FileBizRelationEntity::getBizId, bizId)
                        .eq(FileBizRelationEntity::getBizField, bizField)
        );

        OffsetDateTime now = OffsetDateTime.now();
        String operator = StrUtil.trimToNull(request.operatorId());
        int sort = 0;
        for (UUID fileId : fileIds) {
            FileBizRelationEntity entity = new FileBizRelationEntity();
            entity.setId(UuidV7Util.nextId());
            entity.setTenantId(tenantId);
            entity.setFileId(fileId);
            entity.setBizType(bizType);
            entity.setBizId(bizId);
            entity.setBizField(bizField);
            entity.setSortOrder(sort++);
            if (operator != null && !operator.isBlank()) {
                entity.setCreatedBy(operator);
            }
            relationMapper.insert(entity);
        }
        return listByBiz(new FileBizQueryRequest(tenantId, bizType, bizId, bizField));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public long unbindFiles(FileBizUnbindRequest request) {
        String tenantId = normalizeTenant(request != null ? request.tenantId() : null);
        String bizType = requireBizType(request != null ? request.bizType() : null);
        String bizId = requireBizId(request != null ? request.bizId() : null);

        LambdaQueryWrapper<FileBizRelationEntity> wrapper = new LambdaQueryWrapper<FileBizRelationEntity>()
                .eq(FileBizRelationEntity::getTenantId, tenantId)
                .eq(FileBizRelationEntity::getBizType, bizType)
                .eq(FileBizRelationEntity::getBizId, bizId);

        if (StrUtil.isNotBlank(request.bizField())) {
            wrapper.eq(FileBizRelationEntity::getBizField, normalizeBizField(request.bizField()));
        }
        List<UUID> fileIds = deduplicateFileIds(request.fileIds());
        if (!fileIds.isEmpty()) {
            wrapper.in(FileBizRelationEntity::getFileId, fileIds);
        }
        return relationMapper.delete(wrapper);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<FileBizRelationVO> listByBiz(FileBizQueryRequest request) {
        String tenantId = normalizeTenant(request != null ? request.tenantId() : null);
        String bizType = requireBizType(request != null ? request.bizType() : null);
        String bizId = requireBizId(request != null ? request.bizId() : null);

        LambdaQueryWrapper<FileBizRelationEntity> wrapper = new LambdaQueryWrapper<FileBizRelationEntity>()
                .eq(FileBizRelationEntity::getTenantId, tenantId)
                .eq(FileBizRelationEntity::getBizType, bizType)
                .eq(FileBizRelationEntity::getBizId, bizId)
                .orderByAsc(FileBizRelationEntity::getSortOrder)
                .orderByAsc(FileBizRelationEntity::getCreatedAt);
        if (StrUtil.isNotBlank(request.bizField())) {
            wrapper.eq(FileBizRelationEntity::getBizField, normalizeBizField(request.bizField()));
        }

        List<FileBizRelationEntity> relations = relationMapper.selectList(wrapper);
        return assembleRelationVOs(tenantId, relations);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Map<String, List<FileBizRelationVO>> batchListByBizIds(FileBizBatchQueryRequest request) {
        String tenantId = normalizeTenant(request != null ? request.tenantId() : null);
        String bizType = requireBizType(request != null ? request.bizType() : null);
        List<String> normalizedIds = new ArrayList<>();
        if (request.bizIds() != null) {
            LinkedHashSet<String> set = new LinkedHashSet<>();
            for (String id : request.bizIds()) {
                if (StrUtil.isNotBlank(id)) {
                    set.add(id.trim());
                }
            }
            normalizedIds.addAll(set);
        }
        if (normalizedIds.isEmpty()) {
            return Map.of();
        }

        LambdaQueryWrapper<FileBizRelationEntity> wrapper = new LambdaQueryWrapper<FileBizRelationEntity>()
                .eq(FileBizRelationEntity::getTenantId, tenantId)
                .eq(FileBizRelationEntity::getBizType, bizType)
                .in(FileBizRelationEntity::getBizId, normalizedIds)
                .orderByAsc(FileBizRelationEntity::getSortOrder)
                .orderByAsc(FileBizRelationEntity::getCreatedAt);
        if (StrUtil.isNotBlank(request.bizField())) {
            wrapper.eq(FileBizRelationEntity::getBizField, normalizeBizField(request.bizField()));
        }

        List<FileBizRelationEntity> relations = relationMapper.selectList(wrapper);
        List<FileBizRelationVO> vos = assembleRelationVOs(tenantId, relations);

        Map<String, List<FileBizRelationVO>> grouped = new LinkedHashMap<>();
        for (String id : normalizedIds) {
            grouped.put(id, new ArrayList<>());
        }
        for (FileBizRelationVO vo : vos) {
            grouped.computeIfAbsent(vo.bizId(), k -> new ArrayList<>()).add(vo);
        }
        return grouped;
    }

    /**
     * 批量加载关联记录对应的有效文件元数据并组装为视图对象列表（自动过滤已删除文件）。
     */
    private List<FileBizRelationVO> assembleRelationVOs(String tenantId, List<FileBizRelationEntity> relations) {
        if (relations == null || relations.isEmpty()) {
            return List.of();
        }
        Set<UUID> fileIds = new LinkedHashSet<>();
        for (FileBizRelationEntity rel : relations) {
            fileIds.add(rel.getFileId());
        }
        List<FileObjectEntity> files = fileObjectMapper.selectList(
                new LambdaQueryWrapper<FileObjectEntity>()
                        .eq(FileObjectEntity::getTenantId, tenantId)
                        .eq(FileObjectEntity::getDeleted, false)
                        .in(FileObjectEntity::getId, fileIds)
        );
        Map<UUID, FileObjectVO> fileMap = new HashMap<>(files.size());
        for (FileObjectEntity f : files) {
            fileMap.put(f.getId(), toFileVO(f));
        }

        List<FileBizRelationVO> result = new ArrayList<>(relations.size());
        for (FileBizRelationEntity rel : relations) {
            FileObjectVO fileVO = fileMap.get(rel.getFileId());
            if (fileVO == null) {
                continue;
            }
            result.add(new FileBizRelationVO(
                    rel.getId(),
                    rel.getBizType(),
                    rel.getBizId(),
                    rel.getBizField(),
                    rel.getSortOrder() != null ? rel.getSortOrder() : 0,
                    rel.getCreatedBy(),
                    rel.getCreatedAt(),
                    fileVO
            ));
        }
        return result;
    }

    private void ensureFilesExist(String tenantId, List<UUID> fileIds) {
        List<FileObjectEntity> existing = fileObjectMapper.selectList(
                new LambdaQueryWrapper<FileObjectEntity>()
                        .select(FileObjectEntity::getId)
                        .eq(FileObjectEntity::getTenantId, tenantId)
                        .eq(FileObjectEntity::getDeleted, false)
                        .in(FileObjectEntity::getId, fileIds)
        );
        Set<UUID> foundIds = new LinkedHashSet<>();
        for (FileObjectEntity f : existing) {
            foundIds.add(f.getId());
        }
        for (UUID id : fileIds) {
            if (!foundIds.contains(id)) {
                // 待绑定的文件不存在或已删除: {0}
                throw BusinessException.of(FileErrorCode.BIND_FILE_NOT_FOUND, id);
            }
        }
    }

    private FileObjectVO toFileVO(FileObjectEntity e) {
        String publicUrl = FileAccessLevel.PUBLIC.name().equalsIgnoreCase(e.getAccessLevel())
                ? PUBLIC_URL_PREFIX + e.getId()
                : null;
        return new FileObjectVO(
                e.getId(),
                e.getTenantId(),
                e.getBucketName(),
                e.getObjectKey(),
                e.getOriginalName(),
                e.getExtension(),
                e.getContentType(),
                e.getSizeBytes(),
                e.getSha256(),
                e.getBizType(),
                e.getAccessLevel(),
                e.getUploadStatus(),
                e.getUploaderId(),
                e.getUploaderName(),
                e.getRemark(),
                publicUrl,
                e.getCreatedAt(),
                e.getUpdatedAt()
        );
    }

    private String normalizeTenant(String tenantId) {
        return StrUtil.isNotBlank(tenantId) ? tenantId.trim() : TenantConstants.DEFAULT_TENANT;
    }

    private String requireBizType(String bizType) {
        if (StrUtil.isBlank(bizType)) {
            // 业务类型 bizType 不能为空
            throw BusinessException.of(FileErrorCode.BIZ_TYPE_REQUIRED);
        }
        return bizType.trim().toUpperCase(Locale.ROOT);
    }

    private String requireBizId(String bizId) {
        if (StrUtil.isBlank(bizId)) {
            // 业务单据 ID bizId 不能为空
            throw BusinessException.of(FileErrorCode.BIZ_ID_REQUIRED);
        }
        return bizId.trim();
    }

    private String normalizeBizField(String bizField) {
        return StrUtil.isNotBlank(bizField) ? bizField.trim().toUpperCase(Locale.ROOT) : DEFAULT_BIZ_FIELD;
    }

    private List<UUID> deduplicateFileIds(List<UUID> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<UUID> set = new LinkedHashSet<>();
        for (UUID id : fileIds) {
            if (id != null) {
                set.add(id);
            }
        }
        return new ArrayList<>(set);
    }
}
