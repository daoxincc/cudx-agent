package com.cudx.cloud.file.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 文件元数据视图对象。
 *
 * @param id           文件主键 ID（UUIDv7）
 * @param tenantId     租户 ID
 * @param bucketName   MinIO 存储桶名称
 * @param objectKey    MinIO 对象键路径
 * @param originalName 原始文件名
 * @param extension    文件扩展名（小写，不含点号）
 * @param contentType  MIME 类型
 * @param sizeBytes    文件字节大小
 * @param sha256       文件内容 SHA-256 摘要
 * @param bizType      业务分类
 * @param bizId        关联业务单据 ID
 * @param accessLevel  访问级别（PUBLIC / PRIVATE）
 * @param uploadStatus 上传状态（UPLOADING / READY）
 * @param uploaderId   上传人用户 ID
 * @param uploaderName 上传人名称
 * @param remark       备注说明
 * @param publicUrl    公开文件免登录访问路径（仅当 {@code accessLevel=PUBLIC} 时返回）
 * @param createdAt    创建时间
 * @param updatedAt    更新时间
 */
public record FileObjectVO(
        UUID id,
        String tenantId,
        String bucketName,
        String objectKey,
        String originalName,
        String extension,
        String contentType,
        Long sizeBytes,
        String sha256,
        String bizType,
        String bizId,
        String accessLevel,
        String uploadStatus,
        String uploaderId,
        String uploaderName,
        String remark,
        String publicUrl,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
