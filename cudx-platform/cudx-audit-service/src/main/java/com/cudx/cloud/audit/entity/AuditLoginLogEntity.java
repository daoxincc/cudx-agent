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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    @TableField("tenant_id")
    private String tenantId;

    /** 所属组织 ID */
    @TableField("org_id")
    private UUID orgId;

    /** 用户 ID */
    @TableField("user_id")
    private String userId;

    /** 登录用户名 */
    @TableField("username")
    private String username;

    /** 审计事件类型（如 LOGIN / LOGOUT / SWITCH_ORG） */
    @TableField("event_type")
    private String eventType;

    /** 登录认证方式（如 PASSWORD / OAUTH2 等） */
    @TableField("login_method")
    private String loginMethod;

    /** 认证客户端 ID */
    @TableField("client_id")
    private String clientId;

    /** 执行状态（SUCCESS / FAILED） */
    @TableField("status")
    private String status;

    /** 失败原因说明 */
    @TableField("failure_reason")
    private String failureReason;

    /** 客户端 IP 地址 */
    @TableField("client_ip")
    private String clientIp;

    /** 客户端 User-Agent 原始字符串 */
    @TableField("user_agent")
    private String userAgent;

    /** 解析后的浏览器名称与版本 */
    @TableField("browser")
    private String browser;

    /** 解析后的操作系统名称与版本 */
    @TableField("os")
    private String os;

    /** 分布式链路追踪 ID */
    @TableField("trace_id")
    private String traceId;

    /** 是否已冷归档 */
    @TableField("archived")
    private Boolean archived;

    /** 创建时间 */
    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
