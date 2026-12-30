package com.cudx.cloud.integration.enums;

/**
 * 外部集成系统与接口定义启用状态枚举。
 */
public enum IntegrationEnableStatus {

    /** 已启用（允许参与对外调用与发现）。 */
    ENABLED,

    /** 已停用（禁止被外部或内部通道调用）。 */
    DISABLED
}
