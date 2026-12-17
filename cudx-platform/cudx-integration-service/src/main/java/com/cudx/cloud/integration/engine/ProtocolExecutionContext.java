package com.cudx.cloud.integration.engine;

import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;

import java.util.Map;

/**
 * 多协议出站调用上下文。
 *
 * @param system       所属外部系统连接器
 * @param endpoint     外部接口定义
 * @param auth         解析后的鉴权头与 Query 参数
 * @param params       调用业务参数
 * @param extraHeaders 本次调用附加请求头
 */
public record ProtocolExecutionContext(
        IntSystemEntity system,
        IntEndpointEntity endpoint,
        AuthResolver.ResolvedAuth auth,
        Map<String, Object> params,
        Map<String, String> extraHeaders
) {}
