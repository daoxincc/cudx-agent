package com.cudx.cloud.integration.engine;

import com.cudx.cloud.api.integration.enums.IntegrationProtocol;

/**
 * 外部接口协议适配器 SPI（REST / SOAP 1.1 / SOAP 1.2 及未来扩展协议）。
 */
public interface ProtocolAdapter {

    /**
     * 判断当前适配器是否支持指定协议。
     *
     * @param protocol 协议类型
     * @return 是否支持
     */
    boolean supports(IntegrationProtocol protocol);

    /**
     * 执行出站调用并完成协议级响应解析与字段提取。
     *
     * @param context 执行上下文
     * @return 执行结果
     */
    ProtocolExecutionResult execute(ProtocolExecutionContext context);
}
