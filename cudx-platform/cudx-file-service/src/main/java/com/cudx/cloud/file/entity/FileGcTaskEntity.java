package com.cudx.cloud.file.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 底层对象存储延迟物理清理与故障补偿任务实体。
 */
@Data
@TableName("file_storage.file_gc_task")
public class FileGcTaskEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 对象存储桶名称 */
    private String bucketName;

    /** 对象存储键路径 */
    private String objectKey;

    /** 任务状态：PENDING / PROCESSING / DONE / FAILED */
    private String status;

    /** 已重试次数 */
    private Integer retryCount;

    /** 下次允许重试时间 */
    private OffsetDateTime nextRetryAt;

    /** 当前任务租约持有实例标识 */
    private String leaseOwner;

    /** 任务租约到期时间 */
    private OffsetDateTime leaseUntil;

    /** 最近一次清理失败的错误信息 */
    private String lastError;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最近更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
