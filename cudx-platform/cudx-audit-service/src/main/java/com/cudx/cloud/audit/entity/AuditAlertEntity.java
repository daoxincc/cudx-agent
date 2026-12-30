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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;

    /** 告警类型 */
    private String alertType;

    /** 告警严重级别（如 LOW / MEDIUM / HIGH / CRITICAL） */
    private String severity;

    /** 告警标题 */
    private String title;

    /** 告警详细信息 */
    private String detail;

    /** 关联分布式链路追踪 ID */
    private String traceId;

    /** 关联会话 ID */
    private String sessionId;

    /** 关联操作者名称 */
    private String actorName;

    /** 告警处置状态（如 OPEN / HANDLED / IGNORED） */
    private String status;

    /** 处置人 */
    private String handledBy;

    /** 处置备注说明 */
    private String handledComment;

    /** 处置完成时间 */
    private OffsetDateTime handledAt;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
