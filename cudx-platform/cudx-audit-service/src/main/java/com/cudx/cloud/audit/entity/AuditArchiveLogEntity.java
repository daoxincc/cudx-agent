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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户编号，历史混合批次为空。 */
    private String tenantId;

    /** 归档审计日志类型 */
    private String auditType;

    /** 归档截止时间点 */
    private OffsetDateTime cutoffTime;

    /** 本次归档记录条数 */
    private Long recordCount;

    /** 归档文件存储路径 */
    private String archivePath;

    /** 归档文件 SHA-256 校验摘要 */
    private String fileSha256;

    /** 归档任务触发人 */
    private String triggeredBy;

    /** 归档执行状态（如 SUCCESS / FAILED） */
    private String status;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
