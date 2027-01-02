package com.cudx.cloud.file.service.impl;

import cn.hutool.core.util.HexUtil;
import cn.hutool.core.util.StrUtil;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.file.config.MinioProperties;
import com.cudx.cloud.file.dto.FileDownloadStream;
import com.cudx.cloud.file.entity.FileObjectEntity;
import com.cudx.cloud.file.enums.FileAccessLevel;
import com.cudx.cloud.file.enums.FileErrorCode;
import com.cudx.cloud.file.enums.FileUploadStatus;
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
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 对象存储底层操作、参数规范化与视图转换协作者。
 * <p>
 * 封装 MinIO 存储桶探测、流式上传与 SHA-256 摘要计算、预签名 URL 签发、对象流读取、
 * 物理删除以及文件名/扩展名/大小/访问级别校验与 {@link FileObjectVO} 转换逻辑。
 */
@Slf4j
final class FileObjectStorageHelper {

    static final String DEFAULT_BIZ_TYPE = "GENERAL";
    static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    static final String ACCESS_PUBLIC = FileAccessLevel.PUBLIC.name();
    static final String ACCESS_PRIVATE = FileAccessLevel.PRIVATE.name();
    static final String STATUS_READY = FileUploadStatus.READY.name();
    private static final String PUBLIC_URL_PREFIX = "/api/v1/files/public/";
    private static final int MIN_PRESIGN_SECONDS = 60;
    private static final int MAX_PRESIGN_SECONDS = 86400;
    private static final DateTimeFormatter DATE_PATH_FORMATTER = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private final MinioClient minioClient;
    private final MinioClient minioPresignClient;
    private final MinioProperties minioProperties;
    private final Set<String> ensuredBuckets = ConcurrentHashMap.newKeySet();

    /**
     * 构造方法，注入对象存储客户端与配置属性。
     *
     * @param minioClient        服务端内部直连对象存储客户端
     * @param minioPresignClient 面向浏览器签发预签名 URL 的对象存储客户端
     * @param minioProperties    对象存储配置属性
     */
    FileObjectStorageHelper(
            MinioClient minioClient,
            MinioClient minioPresignClient,
            MinioProperties minioProperties
    ) {
        this.minioClient = minioClient;
        this.minioPresignClient = minioPresignClient;
        this.minioProperties = minioProperties;
    }

    /**
     * 校验指定存储桶是否存在，配置允许时自动创建。
     *
     * @param bucket 存储桶名称
     */
    void ensureBucketExists(String bucket) {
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
     * 将上传文件流式写入对象存储并同步计算 SHA-256 摘要。
     *
     * @param bucket      目标存储桶名称
     * @param objectKey   目标对象键
     * @param file        上传文件
     * @param contentType 规范化后的 MIME 类型
     * @return 文件内容的十六进制 SHA-256 摘要
     */
    String putStreamWithSha256(String bucket, String objectKey, MultipartFile file, String contentType) {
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
            return HexUtil.encodeHexStr(digest.digest());
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("对象存储上传失败：bucket={}，objectKey={}，originalName={}",
                    bucket, objectKey, file.getOriginalFilename(), ex);
            // 文件上传失败: {0}
            throw BusinessException.of(FileErrorCode.UPLOAD_FAILED, ex.getMessage());
        }
    }

    /**
     * 查询对象存储中的文件元数据（用于预签名直传确认）。
     *
     * @param entity 文件元数据实体
     * @return 对象存储元数据响应
     */
    StatObjectResponse statObject(FileObjectEntity entity) {
        try {
            return minioClient.statObject(
                    StatObjectArgs.builder()
                            .bucket(entity.getBucketName())
                            .object(entity.getObjectKey())
                            .build()
            );
        } catch (Exception ex) {
            log.warn("确认上传时查询对象存储元数据失败：fileId={}，bucket={}，objectKey={}",
                    entity.getId(), entity.getBucketName(), entity.getObjectKey(), ex);
            // 未检测到已上传的文件，请先完成上传后再确认
            throw BusinessException.of(FileErrorCode.UPLOAD_NOT_FOUND_IN_STORAGE);
        }
    }

    /**
     * 签发对象存储预签名 PUT 上传链接。
     *
     * @param bucket        存储桶名称
     * @param objectKey     对象键
     * @param expirySeconds 链接有效秒数
     * @return 预签名 PUT 上传 URL
     */
    String presignPutUrl(String bucket, String objectKey, int expirySeconds) {
        try {
            return minioPresignClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.PUT)
                            .bucket(bucket)
                            .object(objectKey)
                            .expiry(expirySeconds, TimeUnit.SECONDS)
                            .build()
            );
        } catch (Exception ex) {
            log.error("生成对象存储预签名上传地址失败：bucket={}，objectKey={}", bucket, objectKey, ex);
            // 生成预签名上传地址失败: {0}
            throw BusinessException.of(FileErrorCode.PRESIGN_UPLOAD_FAILED, ex.getMessage());
        }
    }

    /**
     * 签发对象存储预签名 GET 下载链接。
     *
     * @param entity        文件元数据实体
     * @param expirySeconds 链接有效秒数
     * @return 预签名 GET 下载 URL
     */
    String presignGetUrl(FileObjectEntity entity, int expirySeconds) {
        try {
            return minioPresignClient.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.GET)
                            .bucket(entity.getBucketName())
                            .object(entity.getObjectKey())
                            .expiry(expirySeconds, TimeUnit.SECONDS)
                            .build()
            );
        } catch (Exception ex) {
            log.error("生成对象存储预签名下载链接失败：fileId={}，objectKey={}",
                    entity.getId(), entity.getObjectKey(), ex);
            // 生成预签名下载链接失败: {0}
            throw BusinessException.of(FileErrorCode.PRESIGN_DOWNLOAD_FAILED, ex.getMessage());
        }
    }

    /**
     * 打开对象存储输入流并封装为下载流对象。
     *
     * @param entity 文件元数据实体
     * @return 下载流封装对象
     */
    FileDownloadStream openStream(FileObjectEntity entity) {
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
     * 尝试物理删除底层对象存储文件（失败仅记录告警日志，不中断主流程）。
     *
     * @param bucketName 存储桶名称
     * @param objectKey  对象键
     */
    void removeObjectQuietly(String bucketName, String objectKey) {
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

    /**
     * 校验文件体积上限与扩展名白名单。
     *
     * @param sizeBytes 文件大小（字节）
     * @param extension 文件扩展名（小写）
     */
    void validateSizeAndExtension(long sizeBytes, String extension) {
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
     * 规范化预签名 URL 过期秒数（约束在 60 ~ 86400 秒之间）。
     *
     * @param requestedExpiry 请求指定的过期秒数
     * @return 有效过期秒数
     */
    int normalizeExpiry(Integer requestedExpiry) {
        int seconds = requestedExpiry != null && requestedExpiry > 0
                ? requestedExpiry
                : minioProperties.getPresignExpirySeconds();
        return Math.max(MIN_PRESIGN_SECONDS, Math.min(seconds, MAX_PRESIGN_SECONDS));
    }

    /**
     * 生成按租户、业务分类与日期分层的对象键路径。
     *
     * @param tenantId  租户 ID
     * @param bizType   业务分类
     * @param id        文件 UUIDv7
     * @param extension 扩展名
     * @return 对象存储 objectKey
     */
    static String buildObjectKey(String tenantId, String bizType, UUID id, String extension) {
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
    static String sanitizeFilename(String rawFilename) {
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
    static String extractExtension(String filename) {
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
    static String normalizeBizType(String bizType) {
        return StrUtil.isBlank(bizType) ? DEFAULT_BIZ_TYPE : bizType.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 规范化访问级别，仅允许 {@code PUBLIC} 或 {@code PRIVATE}。
     *
     * @param accessLevel 原始访问级别
     * @return 规范化后的访问级别
     */
    static String normalizeAccessLevel(String accessLevel) {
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
     * 将实体转换为前端展示视图对象。
     *
     * @param entity 文件元数据实体
     * @return 文件视图对象
     */
    static FileObjectVO toVO(FileObjectEntity entity) {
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
