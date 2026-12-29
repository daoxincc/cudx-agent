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
        String status,
        Boolean controlledWriteAction
) {
    /**
     * 兼容历史 16 参数构造器，默认 {@code controlledWriteAction = false}。
     */
    public IntegrationEndpointSaveRequest(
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
    ) {
        this(systemId, endpointCode, endpointName, protocol, httpMethod, path, soapAction, contentType,
                headersTemplate, queryTemplate, bodyTemplate, successRule, extractRules,
                timeoutMs, description, status, Boolean.FALSE);
    }
}
