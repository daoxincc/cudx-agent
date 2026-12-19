package com.cudx.cloud.api.audit.enums;

import java.util.Locale;

/**
 * Agent 运行期审计事件与步骤类型枚举（跨 {@code cudx-agent-runtime} 与 {@code cudx-audit-service} 共享）。
 */
public enum AgentAuditEventType {

    /** 用户输入意图事件。 */
    USER_INPUT,

    /** 大模型推理调用事件。 */
    LLM_CALL,

    /** 本地工具调用事件。 */
    TOOL_CALL,

    /** 外部 MCP 工具调用事件。 */
    MCP_CALL,

    /** 安全护栏拦截事件。 */
    GUARDRAIL;

    /**
     * 判断给定事件类型字符串是否匹配当前枚举（大小写不敏感）。
     *
     * @param raw 原始事件类型字符串
     * @return 匹配返回 {@code true}
     */
    public boolean matches(String raw) {
        return raw != null && this.name().equalsIgnoreCase(raw.trim());
    }

    /**
     * 规范化解析事件类型字符串，为空或非法时返回 {@code null}。
     *
     * @param raw 原始事件类型字符串
     * @return 解析后的枚举，无法匹配时返回 {@code null}
     */
    public static AgentAuditEventType parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return AgentAuditEventType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
