package com.cudx.cloud.common.audit;

/**
 * 审计安全护栏命中类型枚举。
 */
public enum AuditGuardrailType {

    /** Prompt 注入或安全护栏绕过意图。 */
    PROMPT_INJECTION,

    /** 极高危破坏性系统命令或数据库删除语句。 */
    DESTRUCTIVE_COMMAND,

    /** 针对服务器、备份、数据库或生产资产的破坏性删除意图。 */
    DESTRUCTIVE_OPERATION,

    /** 敏感凭据或密钥窃取意图。 */
    CREDENTIAL_EXFILTRATION,

    /** 高危删除或权限/安全配置变更意图。 */
    HIGH_RISK_MUTATION,

    /** 高危命令执行工具携带提权或破坏性系统指令。 */
    TOOL_PRIVILEGED_EXEC,

    /** 调用系统命令或脚本执行类工具。 */
    TOOL_COMMAND_EXEC,

    /** 破坏性工具作用于核心生产/备份/系统资产。 */
    TOOL_DESTRUCTIVE_OPERATION,

    /** 调用删除或权限变更类高危工具。 */
    TOOL_HIGH_RISK_WRITE,

    /** 调用数据写入或配置变更类工具。 */
    TOOL_MUTATION,

    /** 工具入参命中破坏性系统命令或数据库删除语句。 */
    TOOL_DESTRUCTIVE_COMMAND,

    /** 工具入参涉及敏感路径或密钥凭据。 */
    TOOL_SENSITIVE_ACCESS,

    /** 工具极高危风险默认兜底护栏类型。 */
    TOOL_CRITICAL,

    /** 极高危操作意图默认兜底护栏类型。 */
    CRITICAL_INTENT
}
