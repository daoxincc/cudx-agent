package com.cudx.cloud.file.service.impl;

import cn.hutool.core.util.HexUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.audit.context.DataChangeAuditContext;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.file.enums.FileErrorCode;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.file.config.MinioProperties;
import com.cudx.cloud.file.dto.FileDownloadStream;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.file.dto.FileQuery;
import com.cudx.cloud.file.dto.FileShareLinkResponse;
import com.cudx.cloud.file.dto.FileUploadCommand;
import com.cudx.cloud.file.dto.PresignDownloadResponse;
import com.cudx.cloud.file.dto.PresignUploadRequest;
import com.cudx.cloud.file.dto.PresignUploadResponse;
import com.cudx.cloud.file.entity.FileBizRelationEntity;
import com.cudx.cloud.file.entity.FileGcTaskEntity;
import com.cudx.cloud.file.entity.FileObjectEntity;
import com.cudx.cloud.file.enums.FileAccessLevel;
import com.cudx.cloud.file.enums.FileGcTaskStatus;
import com.cudx.cloud.file.enums.FileUploadStatus;
import com.cudx.cloud.file.mapper.FileBizRelationMapper;
import com.cudx.cloud.file.mapper.FileGcTaskMapper;
import com.cudx.cloud.file.mapper.FileObjectMapper;
import com.cudx.cloud.file.service.FileStorageService;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.http.Method;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 基于 MinIO 与 PostgreSQL 元数据表的统一文件存储服务实现。
 */
@Slf4j
@Service
public class FileStorageServiceImpl implements FileStorageService {

    private static final String DEFAULT_TENANT = TenantConstants.DEFAULT_TENANT;
    private static final String DEFAULT_BIZ_TYPE = "GENERAL";
    private static final String ACCESS_PUBLIC = FileAccessLevel.PUBLIC.name();
    private static final String ACCESS_PRIVATE = FileAccessLevel.PRIVATE.name();
    private static final String STATUS_UPLOADING = FileUploadStatus.UPLOADING.name();
    private static final String STATUS_READY = FileUploadStatus.READY.name();
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    private static final String PUBLIC_URL_PREFIX = "/api/v1/files/public/";
    private static final String SHARE_URL_PREFIX = "/api/v1/files/share/";
    private static final String SHARE_REDIS_KEY_PREFIX = "cudx:file:share:";
    private static final int SHARE_TICKET_BYTES = 32;
    private static final Pattern SAFE_TICKET_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{20,128}$");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int MIN_PRESIGN_SECONDS = 60;
    private static final int MAX_PRESIGN_SECONDS = 86400;
    private static final DateTimeFormatter DATE_PATH_FORMATTER = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private final MinioClient minioClient;
    private final MinioClient minioPresignClient;
    private final MinioProperties minioProperties;
    private final FileObjectMapper fileObjectMapper;
    private final FileBizRelationMapper fileBizRelationMapper;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private FileGcTaskMapper fileGcTaskMapper;
    private FileGcScheduler fileGcScheduler;
    private final Set<String> ensuredBuckets = ConcurrentHashMap.newKeySet();

    /**
     * 构造文件存储服务实现类（含 Redis 临时分享票据能力）。
     *
     * @param minioClient           服务端内部直连 MinIO 客户端
     * @param minioPresignClient    面向浏览器签发预签名 URL 的 MinIO 客户端
     * @param minioProperties       MinIO 配置属性
     * @param fileObjectMapper      文件元数据 Mapper
     * @param fileBizRelationMapper 文件与业务关联 Mapper
     * @param redisTemplateProvider Redis 字符串模板提供者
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
        this.minioClient = minioClient;
        this.minioPresignClient = minioPresignClient;
        this.minioProperties = minioProperties;
        this.fileObjectMapper = fileObjectMapper;
        this.fileBizRelationMapper = fileBizRelationMapper;
        this.redisTemplateProvider = redisTemplateProvider;
    }

    /**
     * 兼容构造器（供不涉及 Redis 临时分享的单元测试使用）。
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

    /** 注入对象存储 GC 补偿任务 Mapper（可选，兼容轻量单元测试）。 */
    @Autowired(required = false)
    public void setFileGcTaskMapper(FileGcTaskMapper fileGcTaskMapper) {
        this.fileGcTaskMapper = fileGcTaskMapper;
    }

    /** 注入对象存储 GC 补偿调度器（可选，兼容轻量单元测试）。 */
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
        String originalName = sanitizeFilename(file.getOriginalFilename());
        String extension = extractExtension(originalName);
        validateSizeAndExtension(file.getSize(), extension);

        String tenantId = resolveTenantId();
        String bizType = normalizeBizType(command != null ? command.getBizType() : null);
        String accessLevel = normalizeAccessLevel(command != null ? command.getAccessLevel() : null);
        String contentType = StrUtil.isNotBlank(file.getContentType())
                ? file.getContentType().trim()
                : DEFAULT_CONTENT_TYPE;

        UUID id = UuidV7Util.nextId();
        String bucket = minioProperties.getDefaultBucket();
        String objectKey = buildObjectKey(tenantId, bizType, id, extension);
        ensureBucketExists(bucket);

        String sha256;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream rawStream = file.getInputStream();
                 DigestInputStream digestStream = new DigestInputStream(rawStream, digest)) {
                minioClient.putObject(
                        PutObjectArgs.builder()
                                .bucket(bucket)
                                .object(objectKey)
                                .stream(digestStream, file.getSize(), -1)
                                .contentType(contentType)
                                .build()
                );
            }
            sha256 = HexUtil.encodeHexStr(digest.digest());
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("对象存储上传失败：bucket={}，objectKey={}，originalName={}", bucket, objectKey, originalName, ex);
            // 文件上传失败: {0}
            throw BusinessException.of(FileErrorCode.UPLOAD_FAILED, ex.getMessage());
        }

        UserContext user = UserContextHolder.get();
        OffsetDateTime now = OffsetDateTime.now();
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

        return toVO(entity);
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
        String originalName = sanitizeFilename(request.originalName());
        String extension = extractExtension(originalName);
        long declaredSize = request.sizeBytes() != null ? request.sizeBytes() : 0L;
        validateSizeAndExtension(declaredSize, extension);

        String tenantId = resolveTenantId();
        String bizType = normalizeBizType(request.bizType());
        String accessLevel = normalizeAccessLevel(request.accessLevel());
        String contentType = StrUtil.isNotBlank(request.contentType())
                ? request.contentType().trim()
                : DEFAULT_CONTENT_TYPE;
        String sha256 = StrUtil.trimToNull(request.sha256());

        // 同租户 + 同访问级别命中 SHA-256 秒传复用底层对象键，但为当前组织与上传人独立新建元数据行以防跨组织越权泄露
        if (sha256 != null) {
            List<FileObjectEntity> existedList = fileObjectMapper.selectPage(
                    new Page<>(1, 1, false),
                    new LambdaQueryWrapper<FileObjectEntity>()
                            .eq(FileObjectEntity::getTenantId, tenantId)
                            .eq(FileObjectEntity::getSha256, sha256.toLowerCase(Locale.ROOT))
                            .eq(FileObjectEntity::getAccessLevel, accessLevel)
                            .eq(FileObjectEntity::getUploadStatus, STATUS_READY)
                            .eq(FileObjectEntity::getDeleted, false)
            ).getRecords();
            FileObjectEntity existed = existedList.isEmpty() ? null : existedList.get(0);
            if (existed != null) {
                // 获取底层对象键事务级排他锁，并在锁内强制重查该候选对象是否仍有效，防止并发删除/物理清理后写入悬挂引用
                fileObjectMapper.lockObjectKeyExclusive(existed.getBucketName(), existed.getObjectKey());
                FileObjectEntity fresh = fileObjectMapper.selectById(existed.getId());
                if (fresh != null && !Boolean.TRUE.equals(fresh.getDeleted())
                        && STATUS_READY.equals(fresh.getUploadStatus())) {
                    UserContext user = UserContextHolder.get();
                    OffsetDateTime now = OffsetDateTime.now();
                    UUID clonedId = UuidV7Util.nextId();
                    FileObjectEntity cloned = new FileObjectEntity();
                    cloned.setId(clonedId);
                    cloned.setTenantId(tenantId);
                    cloned.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
                    cloned.setBucketName(fresh.getBucketName());
                    cloned.setObjectKey(fresh.getObjectKey());
                    cloned.setOriginalName(originalName);
                    cloned.setExtension(extension);
                    cloned.setContentType(StrUtil.isNotBlank(fresh.getContentType()) ? fresh.getContentType() : contentType);
                    cloned.setSizeBytes(fresh.getSizeBytes() != null ? fresh.getSizeBytes() : Math.max(declaredSize, 0L));
                    cloned.setSha256(fresh.getSha256());
                    cloned.setBizType(bizType);
                    cloned.setAccessLevel(accessLevel);
                    cloned.setUploadStatus(STATUS_READY);
                    cloned.setUploaderId(user != null ? user.userId() : null);
                    cloned.setUploaderName(user != null ? user.username() : "system");
                    cloned.setRemark(StrUtil.trimToNull(request.remark()));
                    cloned.setDeleted(false);
                    fileObjectMapper.insert(cloned);

                    FileObjectVO clonedVO = toVO(cloned);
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
            }
        }

        UUID id = UuidV7Util.nextId();
        String bucket = minioProperties.getDefaultBucket();
        String objectKey = buildObjectKey(tenantId, bizType, id, extension);
        ensureBucketExists(bucket);

        int expiry = normalizeExpiry(null);
        String uploadUrl;
        try {
            uploadUrl = minioPresignClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.PUT)
                            .bucket(bucket)
                            .object(objectKey)
                            .expiry(expiry, TimeUnit.SECONDS)
                            .build()
            );
        } catch (Exception ex) {
            log.error("生成对象存储预签名上传地址失败：bucket={}，objectKey={}", bucket, objectKey, ex);
            // 生成预签名上传地址失败: {0}
            throw BusinessException.of(FileErrorCode.PRESIGN_UPLOAD_FAILED, ex.getMessage());
        }

        UserContext user = UserContextHolder.get();
        OffsetDateTime now = OffsetDateTime.now();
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
            return toVO(entity);
        }
        StatObjectResponse stat;
        try {
            stat = minioClient.statObject(
                    StatObjectArgs.builder()
                            .bucket(entity.getBucketName())
                            .object(entity.getObjectKey())
                            .build()
            );
        } catch (Exception ex) {
            log.warn("确认上传时查询对象存储元数据失败：fileId={}，bucket={}，objectKey={}",
                    fileId, entity.getBucketName(), entity.getObjectKey(), ex);
            // 未检测到已上传的文件，请先完成上传后再确认
            throw BusinessException.of(FileErrorCode.UPLOAD_NOT_FOUND_IN_STORAGE);
        }

        // 直传声明不能代替实际对象大小，校验失败时保留待确认状态。
        validateSizeAndExtension(stat.size(), entity.getExtension());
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
            return toVO(current);
        }
        entity.setSizeBytes(stat.size());
        entity.setContentType(contentType);
        entity.setUploadStatus(STATUS_READY);
        entity.setUpdatedAt(now);
        return toVO(entity);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public PresignDownloadResponse getPresignedDownloadUrl(UUID fileId, Integer expirySeconds) {
        FileObjectEntity entity = requireTenantFile(fileId);
        ensureReady(entity);
        int expiry = normalizeExpiry(expirySeconds);
        try {
            String url = minioPresignClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.GET)
                            .bucket(entity.getBucketName())
                            .object(entity.getObjectKey())
                            .expiry(expiry, TimeUnit.SECONDS)
                            .build()
            );
            return new PresignDownloadResponse(entity.getId(), entity.getOriginalName(), url, expiry);
        } catch (Exception ex) {
            log.error("生成对象存储预签名下载链接失败：fileId={}，objectKey={}", fileId, entity.getObjectKey(), ex);
            // 生成预签名下载链接失败: {0}
            throw BusinessException.of(FileErrorCode.PRESIGN_DOWNLOAD_FAILED, ex.getMessage());
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileShareLinkResponse createShareLink(UUID fileId, Integer expirySeconds) {
        FileObjectEntity entity = requireTenantFile(fileId);
        ensureReady(entity);
        StringRedisTemplate redis = redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
        if (redis == null) {
            // 临时分享服务暂不可用，请稍后重试
            throw BusinessException.of(FileErrorCode.SHARE_SERVICE_UNAVAILABLE);
        }
        int ttlSeconds = normalizeExpiry(expirySeconds);
        byte[] randomBytes = new byte[SHARE_TICKET_BYTES];
        SECURE_RANDOM.nextBytes(randomBytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        String payload = entity.getTenantId() + ":" + entity.getId();
        try {
            redis.opsForValue().set(SHARE_REDIS_KEY_PREFIX + ticket, payload, Duration.ofSeconds(ttlSeconds));
        } catch (Exception ex) {
            log.warn("持久化临时分享凭据失败，fileId={}：{}", fileId, ex.getMessage());
            // 临时分享服务暂不可用，请稍后重试
            throw BusinessException.of(FileErrorCode.SHARE_SERVICE_UNAVAILABLE);
        }
        OffsetDateTime expiresAt = OffsetDateTime.now().plusSeconds(ttlSeconds);
        return new FileShareLinkResponse(
                entity.getId(),
                entity.getOriginalName(),
                SHARE_URL_PREFIX + ticket,
                ttlSeconds,
                expiresAt
        );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileDownloadStream downloadSharedStream(String ticket) {
        if (StrUtil.isBlank(ticket) || !SAFE_TICKET_PATTERN.matcher(ticket.trim()).matches()) {
            // 分享链接无效或已过期
            throw BusinessException.of(FileErrorCode.SHARE_LINK_INVALID);
        }
        StringRedisTemplate redis = redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
        if (redis == null) {
            // 临时分享服务暂不可用，请稍后重试
            throw BusinessException.of(FileErrorCode.SHARE_SERVICE_UNAVAILABLE);
        }
        String payload;
        try {
            payload = redis.opsForValue().get(SHARE_REDIS_KEY_PREFIX + ticket.trim());
        } catch (Exception ex) {
            log.warn("查询临时分享凭据失败：{}", ex.getMessage());
            // 临时分享服务暂不可用，请稍后重试
            throw BusinessException.of(FileErrorCode.SHARE_SERVICE_UNAVAILABLE);
        }
        if (StrUtil.isBlank(payload)) {
            // 分享链接不存在或已过期
            throw BusinessException.of(FileErrorCode.SHARE_LINK_NOT_FOUND);
        }
        int sep = payload.lastIndexOf(':');
        if (sep <= 0 || sep >= payload.length() - 1) {
            // 分享链接无效或已过期
            throw BusinessException.of(FileErrorCode.SHARE_LINK_INVALID);
        }
        String tenantId = payload.substring(0, sep);
        UUID fileId;
        try {
            fileId = UUID.fromString(payload.substring(sep + 1));
        } catch (IllegalArgumentException ex) {
            // 分享链接无效或已过期
            throw BusinessException.of(FileErrorCode.SHARE_LINK_INVALID);
        }
        FileObjectEntity entity = fileObjectMapper.selectOne(
                new LambdaQueryWrapper<FileObjectEntity>()
                        .eq(FileObjectEntity::getId, fileId)
                        .eq(FileObjectEntity::getTenantId, tenantId)
                        .eq(FileObjectEntity::getUploadStatus, STATUS_READY)
                        .eq(FileObjectEntity::getDeleted, false)
        );
        if (entity == null) {
            // 文件不存在或已被删除
            throw BusinessException.of(FileErrorCode.FILE_NOT_FOUND_OR_DELETED);
        }
        return openMinioStream(entity);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileDownloadStream downloadStream(UUID fileId) {
        FileObjectEntity entity = requireTenantFile(fileId);
        ensureReady(entity);
        return openMinioStream(entity);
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
        return openMinioStream(entity);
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
        List<FileObjectVO> items = page.getRecords().stream().map(this::toVO).toList();
        return PageResult.of(items, page.getTotal(), pageNum, pageSize);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public FileObjectVO getFile(UUID fileId) {
        return toVO(requireTenantFile(fileId));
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
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            scheduler.tryExecuteImmediately(gcTaskId);
                        }
                    });
                } else {
                    scheduler.tryExecuteImmediately(gcTaskId);
                }
            }
            return;
        }

        // 无 GC 队列注入时的兼容兜底路径（仅用于轻量单测）
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    removeObjectIfUnreferenced(bucketName, objectKey);
                }
            });
        } else {
            removeObjectIfUnreferenced(bucketName, objectKey);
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
            try {
                minioClient.removeObject(
                        RemoveObjectArgs.builder()
                                .bucket(bucketName)
                                .object(objectKey)
                                .build()
                );
            } catch (Exception ex) {
                log.warn("元数据软删除后清理底层存储对象失败：bucket={}，objectKey={}",
                        bucketName, objectKey, ex);
            }
        }
    }

    /**
     * 校验指定存储桶是否存在，配置允许时自动创建。
     *
     * @param bucket 存储桶名称
     */
    private void ensureBucketExists(String bucket) {
        if (ensuredBuckets.contains(bucket)) {
            return;
        }
        try {
            boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!exists) {
                if (!minioProperties.isAutoCreateBucket()) {
                    // 存储桶不存在: {0}
                    throw BusinessException.of(FileErrorCode.STORAGE_BUCKET_NOT_FOUND, bucket);
                }
                minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                log.info("已自动创建对象存储桶：{}", bucket);
            }
            ensuredBuckets.add(bucket);
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("检查或创建对象存储桶失败：bucket={}", bucket, ex);
            // 连接文件存储服务失败: {0}
            throw BusinessException.of(FileErrorCode.STORAGE_CONNECT_FAILED, ex.getMessage());
        }
    }

    /**
     * 打开 MinIO 对象的输入流并封装为下载流对象。
     *
     * @param entity 文件元数据实体
     * @return 下载流封装对象
     */
    private FileDownloadStream openMinioStream(FileObjectEntity entity) {
        try {
            InputStream stream = minioClient.getObject(
                    GetObjectArgs.builder()
                            .bucket(entity.getBucketName())
                            .object(entity.getObjectKey())
                            .build()
            );
            String contentType = StrUtil.isNotBlank(entity.getContentType())
                    ? entity.getContentType()
                    : DEFAULT_CONTENT_TYPE;
            long size = entity.getSizeBytes() != null ? entity.getSizeBytes() : -1L;
            return new FileDownloadStream(stream, entity.getOriginalName(), contentType, size);
        } catch (Exception ex) {
            log.error("读取对象存储文件流失败：fileId={}，bucket={}，objectKey={}",
                    entity.getId(), entity.getBucketName(), entity.getObjectKey(), ex);
            // 读取文件失败: {0}
            throw BusinessException.of(FileErrorCode.READ_STORAGE_FAILED, ex.getMessage());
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
     * 校验文件体积上限与扩展名白名单。
     *
     * @param sizeBytes 文件大小（字节）
     * @param extension 文件扩展名（小写）
     */
    private void validateSizeAndExtension(long sizeBytes, String extension) {
        long maxBytes = minioProperties.getMaxFileSizeMb() * 1024L * 1024L;
        if (maxBytes > 0 && sizeBytes > maxBytes) {
            // 文件大小超过系统限制（最大 {0} MB）
            throw BusinessException.of(FileErrorCode.FILE_SIZE_EXCEEDED, minioProperties.getMaxFileSizeMb());
        }
        List<String> allowed = minioProperties.getAllowedExtensions();
        if (allowed != null && !allowed.isEmpty()) {
            boolean matched = allowed.stream()
                    .filter(StrUtil::isNotBlank)
                    .map(ext -> ext.trim().toLowerCase(Locale.ROOT))
                    .anyMatch(ext -> ext.equals(extension));
            if (!matched) {
                // 不支持的文件类型: .{0}
                throw BusinessException.of(FileErrorCode.FILE_TYPE_NOT_SUPPORTED, extension);
            }
        }
    }

    /**
     * 生成按租户、业务分类与日期分层的对象键路径。
     *
     * @param tenantId  租户 ID
     * @param bizType   业务分类
     * @param id        文件 UUIDv7
     * @param extension 扩展名
     * @return MinIO objectKey
     */
    private String buildObjectKey(String tenantId, String bizType, UUID id, String extension) {
        String safeTenant = tenantId.replaceAll("[^a-zA-Z0-9_-]", "_");
        String safeBiz = bizType.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
        String datePart = LocalDate.now().format(DATE_PATH_FORMATTER);
        String suffix = StrUtil.isNotBlank(extension) ? "." + extension : "";
        return safeTenant + "/" + safeBiz + "/" + datePart + "/" + id + suffix;
    }

    /**
     * 清洗原始文件名，移除路径分隔符与非法控制字符。
     *
     * @param rawFilename 原始文件名
     * @return 安全的纯文件名
     */
    private String sanitizeFilename(String rawFilename) {
        String name = StrUtil.isBlank(rawFilename) ? "unnamed" : rawFilename.trim();
        int slashIdx = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slashIdx >= 0) {
            name = name.substring(slashIdx + 1);
        }
        name = name.replace("..", "").trim();
        if (name.isEmpty()) {
            return "unnamed";
        }
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }

    /**
     * 提取小写扩展名（不含点号）。
     *
     * @param filename 清洗后的文件名
     * @return 扩展名字符串，无扩展名返回空串
     */
    private String extractExtension(String filename) {
        int dotIdx = filename.lastIndexOf('.');
        if (dotIdx <= 0 || dotIdx == filename.length() - 1) {
            return "";
        }
        String ext = filename.substring(dotIdx + 1).trim().toLowerCase(Locale.ROOT);
        return ext.length() > 32 ? ext.substring(0, 32) : ext;
    }

    /**
     * 规范化业务分类标识。
     *
     * @param bizType 原始业务分类
     * @return 大写业务分类
     */
    private String normalizeBizType(String bizType) {
        return StrUtil.isBlank(bizType) ? DEFAULT_BIZ_TYPE : bizType.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 规范化访问级别，仅允许 {@code PUBLIC} 或 {@code PRIVATE}。
     *
     * @param accessLevel 原始访问级别
     * @return 规范化后的访问级别
     */
    private String normalizeAccessLevel(String accessLevel) {
        if (StrUtil.isBlank(accessLevel)) {
            return ACCESS_PRIVATE;
        }
        String upper = accessLevel.trim().toUpperCase(Locale.ROOT);
        if (!ACCESS_PUBLIC.equals(upper) && !ACCESS_PRIVATE.equals(upper)) {
            // 不支持的访问级别，仅支持 PUBLIC 或 PRIVATE
            throw BusinessException.of(FileErrorCode.ACCESS_LEVEL_NOT_SUPPORTED);
        }
        return upper;
    }

    /**
     * 规范化预签名 URL 过期秒数（约束在 60 ~ 86400 秒之间）。
     *
     * @param requestedExpiry 请求指定的过期秒数
     * @return 有效过期秒数
     */
    private int normalizeExpiry(Integer requestedExpiry) {
        int seconds = requestedExpiry != null && requestedExpiry > 0
                ? requestedExpiry
                : minioProperties.getPresignExpirySeconds();
        return Math.max(MIN_PRESIGN_SECONDS, Math.min(seconds, MAX_PRESIGN_SECONDS));
    }

    /**
     * 获取当前请求上下文的租户 ID。
     *
     * @return 租户 ID
     */
    private String resolveTenantId() {
        return UserContextHolder.tenantIdOrDefault();
    }

    /**
     * 将实体转换为前端展示视图对象。
     *
     * @param entity 文件元数据实体
     * @return 文件视图对象
     */
    private FileObjectVO toVO(FileObjectEntity entity) {
        String publicUrl = ACCESS_PUBLIC.equals(entity.getAccessLevel()) && STATUS_READY.equals(entity.getUploadStatus())
                ? PUBLIC_URL_PREFIX + entity.getId()
                : null;
        return new FileObjectVO(
                entity.getId(),
                entity.getTenantId(),
                entity.getBucketName(),
                entity.getObjectKey(),
                entity.getOriginalName(),
                entity.getExtension(),
                entity.getContentType(),
                entity.getSizeBytes(),
                entity.getSha256(),
                entity.getBizType(),
                entity.getAccessLevel(),
                entity.getUploadStatus(),
                entity.getUploaderId(),
                entity.getUploaderName(),
                entity.getRemark(),
                publicUrl,
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
