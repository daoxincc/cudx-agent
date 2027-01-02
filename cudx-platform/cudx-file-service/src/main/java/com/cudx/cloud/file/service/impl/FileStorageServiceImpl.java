package com.cudx.cloud.file.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.audit.context.DataChangeAuditContext;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.file.config.MinioProperties;
import com.cudx.cloud.file.dto.FileDownloadStream;
import com.cudx.cloud.file.dto.FileQuery;
import com.cudx.cloud.file.dto.FileShareLinkResponse;
import com.cudx.cloud.file.dto.FileUploadCommand;
import com.cudx.cloud.file.dto.PresignDownloadResponse;
import com.cudx.cloud.file.dto.PresignUploadRequest;
import com.cudx.cloud.file.dto.PresignUploadResponse;
import com.cudx.cloud.file.entity.FileBizRelationEntity;
import com.cudx.cloud.file.entity.FileGcTaskEntity;
import com.cudx.cloud.file.entity.FileObjectEntity;
import com.cudx.cloud.file.enums.FileErrorCode;
import com.cudx.cloud.file.enums.FileGcTaskStatus;
import com.cudx.cloud.file.enums.FileUploadStatus;
import com.cudx.cloud.file.mapper.FileBizRelationMapper;
import com.cudx.cloud.file.mapper.FileGcTaskMapper;
import com.cudx.cloud.file.mapper.FileObjectMapper;
import com.cudx.cloud.file.service.FileStorageService;
import io.minio.MinioClient;
import io.minio.StatObjectResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 基于对象存储与 PostgreSQL 元数据表的统一文件存储服务实现。
 * <p>
 * 负责对外暴露文件上传、秒传复用、直传确认、下载、分页查询与安全删除事务入口；
 * 底层对象存储操作与参数规范化委托给 {@link FileObjectStorageHelper}，
 * 临时分享票据管理委托给 {@link FileShareTicketSupport}。
 */
@Service
public class FileStorageServiceImpl implements FileStorageService {

    private static final String ACCESS_PUBLIC = FileObjectStorageHelper.ACCESS_PUBLIC;
    private static final String STATUS_UPLOADING = FileUploadStatus.UPLOADING.name();
    private static final String STATUS_READY = FileObjectStorageHelper.STATUS_READY;
    private static final String DEFAULT_CONTENT_TYPE = FileObjectStorageHelper.DEFAULT_CONTENT_TYPE;

    private final MinioProperties minioProperties;
    private final FileObjectMapper fileObjectMapper;
    private final FileBizRelationMapper fileBizRelationMapper;
    private final FileObjectStorageHelper storageHelper;
    private final FileShareTicketSupport shareTicketSupport;
    private FileGcTaskMapper fileGcTaskMapper;
    private FileGcScheduler fileGcScheduler;

    /**
     * 构造文件存储服务实现类（含临时分享票据能力）。
     *
     * @param minioClient           服务端内部直连对象存储客户端
     * @param minioPresignClient    面向浏览器签发预签名 URL 的对象存储客户端
     * @param minioProperties       对象存储配置属性
     * @param fileObjectMapper      文件元数据 Mapper
     * @param fileBizRelationMapper 文件与业务关联 Mapper
     * @param redisTemplateProvider 字符串缓存模板提供者
     */
    @Autowired
    public FileStorageServiceImpl(
            @Qualifier("minioClient") MinioClient minioClient,
            @Qualifier("minioPresignClient") MinioClient minioPresignClient,
            MinioProperties minioProperties,
            FileObjectMapper fileObjectMapper,
            FileBizRelationMapper fileBizRelationMapper,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider
    ) {
        this.minioProperties = minioProperties;
        this.fileObjectMapper = fileObjectMapper;
        this.fileBizRelationMapper = fileBizRelationMapper;
        this.storageHelper = new FileObjectStorageHelper(minioClient, minioPresignClient, minioProperties);
        this.shareTicketSupport = new FileShareTicketSupport(redisTemplateProvider);
    }

    /**
     * 兼容构造器（供不涉及临时分享的单元测试使用）。
     *
     * @param minioClient           服务端内部直连对象存储客户端
     * @param minioPresignClient    面向浏览器签发预签名 URL 的对象存储客户端
     * @param minioProperties       对象存储配置属性
     * @param fileObjectMapper      文件元数据 Mapper
     * @param fileBizRelationMapper 文件与业务关联 Mapper
     */
    public FileStorageServiceImpl(
            MinioClient minioClient,
            MinioClient minioPresignClient,
            MinioProperties minioProperties,
            FileObjectMapper fileObjectMapper,
            FileBizRelationMapper fileBizRelationMapper
    ) {
        this(minioClient, minioPresignClient, minioProperties, fileObjectMapper, fileBizRelationMapper, null);
    }

    /**
     * 注入对象存储 GC 补偿任务 Mapper（可选，兼容轻量单元测试）。
     *
     * @param fileGcTaskMapper GC 补偿任务 Mapper
     */
    @Autowired(required = false)
    public void setFileGcTaskMapper(FileGcTaskMapper fileGcTaskMapper) {
        this.fileGcTaskMapper = fileGcTaskMapper;
    }

    /**
     * 注入对象存储 GC 补偿调度器（可选，兼容轻量单元测试）。
     *
     * @param fileGcScheduler GC 补偿调度器
     */
    @Autowired(required = false)
    public void setFileGcScheduler(FileGcScheduler fileGcScheduler) {
        this.fileGcScheduler = fileGcScheduler;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("上传文件至对象存储")
    public FileObjectVO upload(MultipartFile file, FileUploadCommand command) {
        if (file == null || file.isEmpty()) {
            // 上传文件不能为空
            throw BusinessException.of(FileErrorCode.FILE_EMPTY);
        }
        String originalName = FileObjectStorageHelper.sanitizeFilename(file.getOriginalFilename());
        String extension = FileObjectStorageHelper.extractExtension(originalName);
        storageHelper.validateSizeAndExtension(file.getSize(), extension);

        String tenantId = resolveTenantId();
        String bizType = FileObjectStorageHelper.normalizeBizType(command != null ? command.getBizType() : null);
        String accessLevel = FileObjectStorageHelper.normalizeAccessLevel(command != null ? command.getAccessLevel() : null);
        String contentType = StrUtil.isNotBlank(file.getContentType())
                ? file.getContentType().trim()
                : DEFAULT_CONTENT_TYPE;

        UUID id = UuidV7Util.nextId();
        String bucket = minioProperties.getDefaultBucket();
        String objectKey = FileObjectStorageHelper.buildObjectKey(tenantId, bizType, id, extension);
        storageHelper.ensureBucketExists(bucket);
        String sha256 = storageHelper.putStreamWithSha256(bucket, objectKey, file, contentType);

        UserContext user = UserContextHolder.get();
        FileObjectEntity entity = new FileObjectEntity();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        entity.setBucketName(bucket);
        entity.setObjectKey(objectKey);
        entity.setOriginalName(originalName);
        entity.setExtension(extension);
        entity.setContentType(contentType);
        entity.setSizeBytes(file.getSize());
        entity.setSha256(sha256);
        entity.setBizType(bizType);
        entity.setAccessLevel(accessLevel);
        entity.setUploadStatus(STATUS_READY);
        entity.setUploaderId(user != null ? user.userId() : null);
        entity.setUploaderName(user != null ? user.username() : "system");
        entity.setRemark(command != null ? StrUtil.trimToNull(command.getRemark()) : null);
        entity.setDeleted(false);
        fileObjectMapper.insert(entity);

        return FileObjectStorageHelper.toVO(entity);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public PresignUploadResponse createPresignedUpload(PresignUploadRequest request) {
        if (request == null || StrUtil.isBlank(request.originalName())) {
            // 原始文件名不能为空
            throw BusinessException.of(FileErrorCode.ORIGINAL_NAME_REQUIRED);
        }
        String originalName = FileObjectStorageHelper.sanitizeFilename(request.originalName());
        String extension = FileObjectStorageHelper.extractExtension(originalName);
        long declaredSize = request.sizeBytes() != null ? request.sizeBytes() : 0L;
        storageHelper.validateSizeAndExtension(declaredSize, extension);

        String tenantId = resolveTenantId();
        String bizType = FileObjectStorageHelper.normalizeBizType(request.bizType());
        String accessLevel = FileObjectStorageHelper.normalizeAccessLevel(request.accessLevel());
        String contentType = StrUtil.isNotBlank(request.contentType())
                ? request.contentType().trim()
                : DEFAULT_CONTENT_TYPE;
        String sha256 = StrUtil.trimToNull(request.sha256());

        PresignUploadResponse instant = tryInstantDedupUpload(
                new InstantDedupCommand(tenantId, originalName, extension, contentType,
                        declaredSize, sha256, bizType, accessLevel, StrUtil.trimToNull(request.remark())));
        if (instant != null) {
            return instant;
        }

        UUID id = UuidV7Util.nextId();
        String bucket = minioProperties.getDefaultBucket();
        String objectKey = FileObjectStorageHelper.buildObjectKey(tenantId, bizType, id, extension);
        storageHelper.ensureBucketExists(bucket);

        int expiry = storageHelper.normalizeExpiry(null);
        String uploadUrl = storageHelper.presignPutUrl(bucket, objectKey, expiry);

        UserContext user = UserContextHolder.get();
        FileObjectEntity entity = new FileObjectEntity();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        entity.setBucketName(bucket);
        entity.setObjectKey(objectKey);
        entity.setOriginalName(originalName);
        entity.setExtension(extension);
        entity.setContentType(contentType);
        entity.setSizeBytes(Math.max(declaredSize, 0L));
        entity.setSha256(sha256 != null ? sha256.toLowerCase(Locale.ROOT) : null);
        entity.setBizType(bizType);
        entity.setAccessLevel(accessLevel);
        entity.setUploadStatus(STATUS_UPLOADING);
        entity.setUploaderId(user != null ? user.userId() : null);
        entity.setUploaderName(user != null ? user.username() : "system");
        entity.setRemark(StrUtil.trimToNull(request.remark()));
        entity.setDeleted(false);
        fileObjectMapper.insert(entity);

        return new PresignUploadResponse(id, bucket, objectKey, uploadUrl, expiry, false, null);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("确认预签名直传文件完成")
    public FileObjectVO confirmPresignedUpload(UUID fileId) {
        FileObjectEntity entity = requireTenantFile(fileId);
        if (STATUS_READY.equals(entity.getUploadStatus())) {
            DataChangeAuditContext.skip();
            return FileObjectStorageHelper.toVO(entity);
        }
        StatObjectResponse stat = storageHelper.statObject(entity);
        // 直传声明不能代替实际对象大小，校验失败时保留待确认状态。
        storageHelper.validateSizeAndExtension(stat.size(), entity.getExtension());
        String contentType = StrUtil.isNotBlank(stat.contentType()) ? stat.contentType() : entity.getContentType();
        OffsetDateTime now = OffsetDateTime.now();
        int changed = fileObjectMapper.update(new LambdaUpdateWrapper<FileObjectEntity>()
                .eq(FileObjectEntity::getId, fileId)
                .eq(FileObjectEntity::getTenantId, entity.getTenantId())
                .eq(FileObjectEntity::getDeleted, false)
                .eq(FileObjectEntity::getUploadStatus, STATUS_UPLOADING)
                .set(FileObjectEntity::getSizeBytes, stat.size())
                .set(FileObjectEntity::getContentType, contentType)
                .set(FileObjectEntity::getUploadStatus, STATUS_READY)
                .set(FileObjectEntity::getUpdatedAt, now));
        if (changed == 0) {
            // 并发确认返回已生效的结果，并发删除沿用文件不可见错误。
            FileObjectEntity current = requireTenantFile(fileId);
            ensureReady(current);
            DataChangeAuditContext.skip();
            return FileObjectStorageHelper.toVO(current);
        }
        entity.setSizeBytes(stat.size());
        entity.setContentType(contentType);
        entity.setUploadStatus(STATUS_READY);
        entity.setUpdatedAt(now);
        return FileObjectStorageHelper.toVO(entity);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public PresignDownloadResponse getPresignedDownloadUrl(UUID fileId, Integer expirySeconds) {
        FileObjectEntity entity = requireTenantFile(fileId);
        ensureReady(entity);
        int expiry = storageHelper.normalizeExpiry(expirySeconds);
        String url = storageHelper.presignGetUrl(entity, expiry);
        return new PresignDownloadResponse(entity.getId(), entity.getOriginalName(), url, expiry);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileShareLinkResponse createShareLink(UUID fileId, Integer expirySeconds) {
        FileObjectEntity entity = requireTenantFile(fileId);
        ensureReady(entity);
        int ttlSeconds = storageHelper.normalizeExpiry(expirySeconds);
        return shareTicketSupport.createShareLink(entity, ttlSeconds);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileDownloadStream downloadSharedStream(String ticket) {
        FileShareTicketSupport.ShareTicketTarget target = shareTicketSupport.resolveTicket(ticket);
        FileObjectEntity entity = fileObjectMapper.selectOne(
                new LambdaQueryWrapper<FileObjectEntity>()
                        .eq(FileObjectEntity::getId, target.fileId())
                        .eq(FileObjectEntity::getTenantId, target.tenantId())
                        .eq(FileObjectEntity::getUploadStatus, STATUS_READY)
                        .eq(FileObjectEntity::getDeleted, false)
        );
        if (entity == null) {
            // 文件不存在或已被删除
            throw BusinessException.of(FileErrorCode.FILE_NOT_FOUND_OR_DELETED);
        }
        return storageHelper.openStream(entity);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileDownloadStream downloadStream(UUID fileId) {
        FileObjectEntity entity = requireTenantFile(fileId);
        ensureReady(entity);
        return storageHelper.openStream(entity);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileDownloadStream downloadPublicStream(UUID fileId) {
        if (fileId == null) {
            // 文件 ID 不能为空
            throw BusinessException.of(FileErrorCode.FILE_ID_REQUIRED);
        }
        FileObjectEntity entity = fileObjectMapper.selectOne(
                new LambdaQueryWrapper<FileObjectEntity>()
                        .eq(FileObjectEntity::getId, fileId)
                        .eq(FileObjectEntity::getAccessLevel, ACCESS_PUBLIC)
                        .eq(FileObjectEntity::getUploadStatus, STATUS_READY)
                        .eq(FileObjectEntity::getDeleted, false)
        );
        if (entity == null) {
            // 公开文件不存在或无访问权限
            throw BusinessException.of(FileErrorCode.PUBLIC_FILE_NOT_FOUND);
        }
        return storageHelper.openStream(entity);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public PageResult<FileObjectVO> pageFiles(FileQuery query) {
        String tenantId = resolveTenantId();
        int pageNum = query != null && query.getPage() != null && query.getPage() > 0 ? query.getPage() : 1;
        int pageSize = query != null && query.getPageSize() != null && query.getPageSize() > 0
                ? Math.min(query.getPageSize(), 100)
                : 20;

        LambdaQueryWrapper<FileObjectEntity> wrapper = new LambdaQueryWrapper<FileObjectEntity>()
                .eq(FileObjectEntity::getTenantId, tenantId)
                .eq(FileObjectEntity::getDeleted, false)
                .orderByDesc(FileObjectEntity::getCreatedAt);
        DataScopeHelper.apply(wrapper, FileObjectEntity::getOrgId, FileObjectEntity::getUploaderId);

        if (query != null) {
            if (StrUtil.isNotBlank(query.getKeyword())) {
                String kw = query.getKeyword().trim();
                wrapper.and(w -> w
                        .like(FileObjectEntity::getOriginalName, kw)
                        .or().like(FileObjectEntity::getObjectKey, kw)
                        .or().like(FileObjectEntity::getUploaderName, kw)
                );
            }
            if (StrUtil.isNotBlank(query.getBizType())) {
                wrapper.eq(FileObjectEntity::getBizType, query.getBizType().trim().toUpperCase(Locale.ROOT));
            }
            if (StrUtil.isNotBlank(query.getAccessLevel())) {
                wrapper.eq(FileObjectEntity::getAccessLevel, query.getAccessLevel().trim().toUpperCase(Locale.ROOT));
            }
        }

        Page<FileObjectEntity> page = fileObjectMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        List<FileObjectVO> items = page.getRecords().stream().map(FileObjectStorageHelper::toVO).toList();
        return PageResult.of(items, page.getTotal(), pageNum, pageSize);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileObjectVO getFile(UUID fileId) {
        return FileObjectStorageHelper.toVO(requireTenantFile(fileId));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit(value = "删除对象存储文件", snapshot = true)
    public void deleteFile(UUID fileId) {
        FileObjectEntity entity = requireTenantFile(fileId);
        String bucketName = entity.getBucketName();
        String objectKey = entity.getObjectKey();

        // 与秒传复用、物理 GC 共享同一底层对象键事务级排他锁，防止并发竞争
        fileObjectMapper.lockObjectKeyExclusive(bucketName, objectKey);

        OffsetDateTime now = OffsetDateTime.now();
        // 仅首次删除者负责解绑和回收，不覆盖并发确认更新的元数据。
        int deleted = fileObjectMapper.update(new LambdaUpdateWrapper<FileObjectEntity>()
                .eq(FileObjectEntity::getId, fileId)
                .eq(FileObjectEntity::getTenantId, entity.getTenantId())
                .eq(FileObjectEntity::getDeleted, false)
                .set(FileObjectEntity::getDeleted, true)
                .set(FileObjectEntity::getUpdatedAt, now));
        if (deleted == 0) {
            DataChangeAuditContext.skip();
            return;
        }

        // 同步清理已软删除文件在业务关联中间表中的残留引用
        fileBizRelationMapper.delete(
                new LambdaQueryWrapper<FileBizRelationEntity>()
                        .eq(FileBizRelationEntity::getTenantId, entity.getTenantId())
                        .eq(FileBizRelationEntity::getFileId, entity.getId())
        );

        Long activeRefCount = fileObjectMapper.selectCount(
                new LambdaQueryWrapper<FileObjectEntity>()
                        .eq(FileObjectEntity::getBucketName, bucketName)
                        .eq(FileObjectEntity::getObjectKey, objectKey)
                        .eq(FileObjectEntity::getDeleted, false)
        );
        if (activeRefCount != null && activeRefCount > 0L) {
            return;
        }

        schedulePhysicalCleanup(bucketName, objectKey, now);
    }

    /**
     * 秒传去重检查命令参数。
     *
     * @param tenantId     租户 ID
     * @param originalName 清洗后的原始文件名
     * @param extension    文件扩展名
     * @param contentType  MIME 类型
     * @param declaredSize 声明的文件大小（字节）
     * @param sha256       文件 SHA-256 摘要
     * @param bizType      业务分类
     * @param accessLevel  访问级别
     * @param remark       备注信息
     */
    private record InstantDedupCommand(
            String tenantId,
            String originalName,
            String extension,
            String contentType,
            long declaredSize,
            String sha256,
            String bizType,
            String accessLevel,
            String remark
    ) {
    }

    /**
     * 尝试按租户、访问级别与 SHA-256 命中秒传复用底层对象键，并在排他锁内为当前组织新建独立元数据行。
     *
     * @param cmd 秒传去重命令参数
     * @return 命中秒传时返回已就绪响应，未命中返回 {@code null}
     */
    private PresignUploadResponse tryInstantDedupUpload(InstantDedupCommand cmd) {
        if (cmd.sha256() == null) {
            return null;
        }
        List<FileObjectEntity> existedList = fileObjectMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<FileObjectEntity>()
                        .eq(FileObjectEntity::getTenantId, cmd.tenantId())
                        .eq(FileObjectEntity::getSha256, cmd.sha256().toLowerCase(Locale.ROOT))
                        .eq(FileObjectEntity::getAccessLevel, cmd.accessLevel())
                        .eq(FileObjectEntity::getUploadStatus, STATUS_READY)
                        .eq(FileObjectEntity::getDeleted, false)
        ).getRecords();
        FileObjectEntity existed = existedList.isEmpty() ? null : existedList.get(0);
        if (existed == null) {
            return null;
        }
        // 获取底层对象键事务级排他锁，并在锁内强制重查该候选对象是否仍有效，防止并发删除/物理清理后写入悬挂引用
        fileObjectMapper.lockObjectKeyExclusive(existed.getBucketName(), existed.getObjectKey());
        FileObjectEntity fresh = fileObjectMapper.selectById(existed.getId());
        if (fresh == null || Boolean.TRUE.equals(fresh.getDeleted()) || !STATUS_READY.equals(fresh.getUploadStatus())) {
            return null;
        }

        UserContext user = UserContextHolder.get();
        FileObjectEntity cloned = new FileObjectEntity();
        cloned.setId(UuidV7Util.nextId());
        cloned.setTenantId(cmd.tenantId());
        cloned.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        cloned.setBucketName(fresh.getBucketName());
        cloned.setObjectKey(fresh.getObjectKey());
        cloned.setOriginalName(cmd.originalName());
        cloned.setExtension(cmd.extension());
        cloned.setContentType(StrUtil.isNotBlank(fresh.getContentType()) ? fresh.getContentType() : cmd.contentType());
        cloned.setSizeBytes(fresh.getSizeBytes() != null ? fresh.getSizeBytes() : Math.max(cmd.declaredSize(), 0L));
        cloned.setSha256(fresh.getSha256());
        cloned.setBizType(cmd.bizType());
        cloned.setAccessLevel(cmd.accessLevel());
        cloned.setUploadStatus(STATUS_READY);
        cloned.setUploaderId(user != null ? user.userId() : null);
        cloned.setUploaderName(user != null ? user.username() : "system");
        cloned.setRemark(cmd.remark());
        cloned.setDeleted(false);
        fileObjectMapper.insert(cloned);

        FileObjectVO clonedVO = FileObjectStorageHelper.toVO(cloned);
        return new PresignUploadResponse(
                cloned.getId(),
                cloned.getBucketName(),
                cloned.getObjectKey(),
                null,
                0,
                true,
                clonedVO
        );
    }

    /**
     * 在确认对象无活跃元数据引用后登记物理回收任务并在事务提交后尝试立即清理。
     *
     * @param bucketName 存储桶名称
     * @param objectKey  对象键
     * @param now        当前时间
     */
    private void schedulePhysicalCleanup(String bucketName, String objectKey, OffsetDateTime now) {
        if (fileGcTaskMapper != null) {
            // 同事务写入可恢复 GC 清理意图，提交后异步尝试立即清理，失败由定时任务跨实例补偿重试
            FileGcTaskEntity gcTask = new FileGcTaskEntity();
            gcTask.setId(UuidV7Util.nextId());
            gcTask.setBucketName(bucketName);
            gcTask.setObjectKey(objectKey);
            gcTask.setStatus(FileGcTaskStatus.PENDING.name());
            gcTask.setRetryCount(0);
            gcTask.setNextRetryAt(now);
            fileGcTaskMapper.insert(gcTask);

            UUID gcTaskId = gcTask.getId();
            FileGcScheduler scheduler = this.fileGcScheduler;
            if (scheduler != null) {
                runAfterCommitOrNow(() -> scheduler.tryExecuteImmediately(gcTaskId));
            }
            return;
        }
        // 无 GC 队列注入时的兼容兜底路径（仅用于轻量单测）
        runAfterCommitOrNow(() -> removeObjectIfUnreferenced(bucketName, objectKey));
    }

    /**
     * 若当前存在活跃事务则注册提交后回调，否则立即执行。
     *
     * @param action 待执行动作
     */
    private void runAfterCommitOrNow(Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    /**
     * 再次确认同一对象键无活跃元数据引用后清理底层对象存储文件。
     *
     * @param bucketName 存储桶名
     * @param objectKey  对象键
     */
    private void removeObjectIfUnreferenced(String bucketName, String objectKey) {
        Long activeRefCount = fileObjectMapper.selectCount(
                new LambdaQueryWrapper<FileObjectEntity>()
                        .eq(FileObjectEntity::getBucketName, bucketName)
                        .eq(FileObjectEntity::getObjectKey, objectKey)
                        .eq(FileObjectEntity::getDeleted, false)
        );
        if (activeRefCount == null || activeRefCount == 0L) {
            storageHelper.removeObjectQuietly(bucketName, objectKey);
        }
    }

    /**
     * 按当前租户查询未删除的文件记录，不存在则抛出 404 业务异常。
     *
     * @param fileId 文件主键 ID
     * @return 文件元数据实体
     */
    private FileObjectEntity requireTenantFile(UUID fileId) {
        if (fileId == null) {
            // 文件 ID 不能为空
            throw BusinessException.of(FileErrorCode.FILE_ID_REQUIRED);
        }
        String tenantId = resolveTenantId();
        FileObjectEntity entity = fileObjectMapper.selectOne(
                new LambdaQueryWrapper<FileObjectEntity>()
                        .eq(FileObjectEntity::getId, fileId)
                        .eq(FileObjectEntity::getTenantId, tenantId)
                        .eq(FileObjectEntity::getDeleted, false)
        );
        if (entity == null) {
            // 文件不存在或无权访问
            throw BusinessException.of(FileErrorCode.FILE_NOT_FOUND_OR_NO_ACCESS);
        }
        DataScopeValidator.assertCanAccess(entity.getOrgId(), entity.getUploaderId());
        return entity;
    }

    /**
     * 校验文件是否已完成上传并处于就绪状态。
     *
     * @param entity 文件元数据实体
     */
    private void ensureReady(FileObjectEntity entity) {
        if (!STATUS_READY.equals(entity.getUploadStatus())) {
            // 文件尚未完成上传确认，暂不可访问
            throw BusinessException.of(FileErrorCode.FILE_NOT_READY);
        }
    }

    /**
     * 获取当前请求上下文的租户 ID。
     *
     * @return 租户 ID
     */
    private String resolveTenantId() {
        return UserContextHolder.tenantIdOrDefault();
    }
}
