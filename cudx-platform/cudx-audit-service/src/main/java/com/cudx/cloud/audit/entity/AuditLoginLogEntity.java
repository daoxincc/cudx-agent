package com.cudx.cloud.audit.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 用户登录/登出/切换组织审计日志实体（对应 {@code audit_center.audit_login_log}）。
 */
@Data
@TableName("audit_center.audit_login_log")
public class AuditLoginLogEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    @TableField("tenant_id")
    private String tenantId;

    @TableField("org_id")
    private UUID orgId;

    @TableField("user_id")
    private String userId;

    @TableField("username")
    private String username;

    @TableField("event_type")
    private String eventType;

    @TableField("login_method")
    private String loginMethod;

    @TableField("client_id")
    private String clientId;

    @TableField("status")
    private String status;

    @TableField("failure_reason")
    private String failureReason;

    @TableField("client_ip")
    private String clientIp;

    @TableField("user_agent")
    private String userAgent;

    @TableField("browser")
    private String browser;

    @TableField("os")
    private String os;

    @TableField("trace_id")
    private String traceId;

    @TableField("archived")
    private Boolean archived;

    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
