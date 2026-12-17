package com.cudx.cloud.api.integration.enums;

/**
 * 外部接口通信协议类型。
 */
public enum IntegrationProtocol {

    /** 标准 HTTP REST（JSON / Form） */
    REST,

    /** SOAP 1.1 WebService（兼容 Axis1 / Axis2 / Apache CXF） */
    SOAP_1_1,

    /** SOAP 1.2 WebService（兼容 Apache CXF / .NET WCF / SAP） */
    SOAP_1_2;

    /**
     * 安全解析协议枚举，未匹配时回退为 {@link #REST}。
     *
     * @param raw 原始字符串
     * @return 协议枚举
     */
    public static IntegrationProtocol parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return REST;
        }
        try {
            return IntegrationProtocol.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return REST;
        }
    }
}
