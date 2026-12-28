package com.cudx.cloud.audit.entity;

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
 * 审计冷热分离归档记录实体类，对应表 {@code audit_center.audit_archive_log}。
 */
@Data
@TableName("audit_center.audit_archive_log")
public class AuditArchiveLogEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String auditType;
    private OffsetDateTime cutoffTime;
    private Long recordCount;
    private String archivePath;
    private String fileSha256;
    private String triggeredBy;
    private String status;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
