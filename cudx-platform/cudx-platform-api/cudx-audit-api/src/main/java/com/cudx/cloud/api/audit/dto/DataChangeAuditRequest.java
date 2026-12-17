package com.cudx.cloud.api.audit.dto;

import com.cudx.cloud.common.audit.AuditActionType;
import com.cudx.cloud.common.audit.AuditActorType;
import com.cudx.cloud.common.audit.AuditDiffUtil;

import java.util.List;
import java.util.Map;

/**
 * 数据变更审计上报载荷（Append-Only）。
 *
 * @param tenantId      租户标识
 * @param bizModule     业务模块标识
 * @param bizTable      业务表名
 * @param bizId         业务主键 ID
 * @param action        操作类型（CREATE / UPDATE / DELETE）
 * @param actorType     操作人类型（USER / SYSTEM）
 * @param actorId       操作人 ID
 * @param actorName     操作人名称
 * @param actorRole     操作人角色
 * @param traceId       链路追踪 ID
 * @param sessionId     会话 ID
 * @param clientIp      客户端 IP
 * @param requestUri    请求 URI
 * @param beforeData    变更前数据快照
 * @param afterData     变更后数据快照
 * @param changedFields 字段级变更明细列表
 * @param executedSql   脱敏后的执行 SQL
 * @param affectedRows  影响行数
 * @param reason        变更原因
 * @param ticketNo      关联工单号
 */
public record DataChangeAuditRequest(
        String tenantId,
        String bizModule,
        String bizTable,
        String bizId,
        AuditActionType action,
        AuditActorType actorType,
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
        String executedSql,
        Integer affectedRows,
        String reason,
        String ticketNo
) {
}
