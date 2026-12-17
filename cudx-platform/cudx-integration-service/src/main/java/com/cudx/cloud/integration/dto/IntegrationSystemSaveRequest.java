package com.cudx.cloud.integration.dto;

import java.util.Map;

/**
 * 创建或更新外部系统连接器请求。
 */
public record IntegrationSystemSaveRequest(
        String systemCode,
        String systemName,
        String baseUrl,
        String defaultProtocol,
        String authType,
        Map<String, Object> authConfig,
        Integer timeoutMs,
        String description,
        String status
) {}
