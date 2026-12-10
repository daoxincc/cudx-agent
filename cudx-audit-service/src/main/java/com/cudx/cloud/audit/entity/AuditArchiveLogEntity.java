package com.cudx.cloud.audit.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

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
    private OffsetDateTime createdAt;
}
