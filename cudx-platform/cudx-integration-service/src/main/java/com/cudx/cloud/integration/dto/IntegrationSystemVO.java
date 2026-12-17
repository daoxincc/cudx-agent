package com.cudx.cloud.integration.dto;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * 外部系统连接器前端视图对象（敏感鉴权字段已脱敏）。
 */
public record IntegrationSystemVO(
        UUID id,
        String tenantId,
        String systemCode,
        String systemName,
        String baseUrl,
        String defaultProtocol,
        String authType,
        Map<String, Object> authConfig,
        Integer timeoutMs,
        String description,
        String status,
        Long endpointCount,
        String createdBy,
        OffsetDateTime createdAt,
        String updatedBy,
        OffsetDateTime updatedAt
) {}
