package com.cudx.cloud.file.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 对象存储文件元数据实体类，对应表 {@code file_storage.file_object}。
 */
@Data
@TableName("file_storage.file_object")
public class FileObjectEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;

    /** 所属组织 ID */
    private UUID orgId;

    /** 对象存储桶名称 */
    private String bucketName;

    /** 对象存储键路径 */
    private String objectKey;

    /** 原始文件名 */
    private String originalName;

    /** 文件扩展名 */
    private String extension;

    /** 文件 MIME 内容类型 */
    private String contentType;

    /** 文件大小（字节） */
    private Long sizeBytes;

    /** 文件内容 SHA-256 校验摘要 */
    private String sha256;

    /** 归属业务类型 */
    private String bizType;

    /** 访问权限级别（如 PRIVATE / PUBLIC） */
    private String accessLevel;

    /** 上传状态（如 READY / UPLOADING / FAILED） */
    private String uploadStatus;

    /** 上传人用户 ID */
    private String uploaderId;

    /** 上传人名称 */
    private String uploaderName;

    /** 文件备注说明 */
    private String remark;

    /** 软删除标记 */
    private Boolean deleted;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最近更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
