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

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String bucketName;
    private String objectKey;
    /** 任务状态：PENDING / PROCESSING / DONE / FAILED */
    private String status;
    private Integer retryCount;
    private OffsetDateTime nextRetryAt;
    private String leaseOwner;
    private OffsetDateTime leaseUntil;
    private String lastError;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
