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
 * 审计实时异常告警实体类，对应表 {@code audit_center.audit_alert}。
 */
@Data
@TableName("audit_center.audit_alert")
public class AuditAlertEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;
    private String alertType;
    private String severity;
    private String title;
    private String detail;
    private String traceId;
    private String sessionId;
    private String actorName;
    private String status;
    private String handledBy;
    private String handledComment;
    private OffsetDateTime handledAt;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
