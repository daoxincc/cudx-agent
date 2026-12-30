package com.cudx.cloud.admin.enums;

/**
 * 模型供应商连通性健康状态枚举。
 */
public enum ProviderHealthStatus {

    /** 尚未探测或状态未知。 */
    UNKNOWN,

    /** 探活或模型列表拉取正常。 */
    UP,

    /** 探活失败或不可达。 */
    DOWN
}
