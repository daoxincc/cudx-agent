package com.cudx.cloud.api.audit.dto;

import com.cudx.cloud.api.audit.enums.LoginAuditEventType;
import com.cudx.cloud.api.audit.enums.LoginAuditMethod;
import com.cudx.cloud.common.audit.AuditStatus;

import java.util.UUID;

/**
 * 登录审计事件上报请求体（由认证服务通过 {@code AuditReporter} 异步推送至审计中心）。
 *
 * @param tenantId      租户 ID
 * @param orgId         用户当前激活组织 ID（登录失败无法定位用户时可为空）
 * @param userId        用户主键 ID（账号不存在时可为空）
 * @param username      登录用户名
 * @param eventType     登录事件类型（LOGIN / LOGOUT / SWITCH_ORG）
 * @param loginMethod   认证方式（PASSWORD / OAUTH2）
 * @param clientId      OAuth2 客户端标识（如 cudx-web）
 * @param status        认证结果状态（SUCCESS / FAILED）
 * @param failureReason 失败原因（成功时为空，严禁包含明文密码）
 * @param clientIp      客户端真实 IP
 * @param userAgent     客户端原始 User-Agent
 * @param traceId       链路追踪 TraceId
 */
public record LoginAuditEventRequest(
        String tenantId,
        UUID orgId,
        String userId,
        String username,
        LoginAuditEventType eventType,
        LoginAuditMethod loginMethod,
        String clientId,
        AuditStatus status,
        String failureReason,
        String clientIp,
        String userAgent,
        String traceId
) {}
