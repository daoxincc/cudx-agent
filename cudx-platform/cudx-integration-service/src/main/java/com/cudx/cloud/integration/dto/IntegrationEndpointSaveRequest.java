package com.cudx.cloud.integration.dto;

import java.util.UUID;

/**
 * 创建或更新外部接口定义请求。
 */
public record IntegrationEndpointSaveRequest(
        UUID systemId,
        String endpointCode,
        String endpointName,
        String protocol,
        String httpMethod,
        String path,
        String soapAction,
        String contentType,
        String headersTemplate,
        String queryTemplate,
        String bodyTemplate,
        String successRule,
        String extractRules,
        Integer timeoutMs,
        String description,
        String status
) {}
