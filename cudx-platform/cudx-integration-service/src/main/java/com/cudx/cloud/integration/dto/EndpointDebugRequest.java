package com.cudx.cloud.integration.dto;

import java.util.Map;

/**
 * 外部接口在线调试请求。
 */
public record EndpointDebugRequest(
        Map<String, Object> params,
        Map<String, String> extraHeaders
) {}
