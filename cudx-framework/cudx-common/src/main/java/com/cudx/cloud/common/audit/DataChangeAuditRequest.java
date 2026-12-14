package com.cudx.cloud.common.audit;

import java.util.List;
import java.util.Map;

/**
 * 数据变更审计上报载荷（Append-Only）。
 */
public record DataChangeAuditRequest(
        String tenantId,
        String bizModule,
        String bizTable,
        String bizId,
        String action,
        String actorType,
        String actorId,
        String actorName,
        String actorRole,
        String traceId,
        String sessionId,
        String clientIp,
        String requestUri,
        Map<String, Object> beforeData,
        Map<String, Object> afterData,
        List<AuditDiffUtil.FieldDiff> changedFields,
        String reason,
        String ticketNo
) {}
