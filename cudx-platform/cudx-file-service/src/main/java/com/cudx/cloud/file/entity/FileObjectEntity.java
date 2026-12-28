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

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;
    private UUID orgId;
    private String bucketName;
    private String objectKey;
    private String originalName;
    private String extension;
    private String contentType;
    private Long sizeBytes;
    private String sha256;
    private String bizType;
    private String accessLevel;
    private String uploadStatus;
    private String uploaderId;
    private String uploaderName;
    private String remark;
    private Boolean deleted;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
