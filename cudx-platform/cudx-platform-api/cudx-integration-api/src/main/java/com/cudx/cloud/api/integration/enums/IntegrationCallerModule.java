package com.cudx.cloud.api.integration.enums;

import java.util.Locale;

/**
 * 集成中心外部接口调用来源模块枚举（跨 {@code cudx-integration-service} 与各业务调用方共享）。
 */
public enum IntegrationCallerModule {

    /** 在线调试发起的调用。 */
    DEBUG,

    /** 失败日志手动重试发起的调用。 */
    RETRY,

    /** 平台内部服务默认调用。 */
    INTERNAL,

    /** 工作流引擎或事件监听器发起的调用。 */
    WORKFLOW,

    /** 智能体运行时或无状态 AI 引擎发起的调用。 */
    AGENT,

    /** 受控写动作执行器发起的带一次性凭据调用（Wave 1 G1 唯一写入口）。 */
    CONTROLLED_ACTION;

    /**
     * 安全解析调用来源模块字符串，为空或非法时返回 {@link #INTERNAL}。
     *
     * @param raw 原始来源模块字符串
     * @return 解析后的来源模块枚举
     */
    public static IntegrationCallerModule parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return INTERNAL;
        }
        try {
            return IntegrationCallerModule.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return INTERNAL;
        }
    }
}
