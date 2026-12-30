package com.cudx.cloud.common.audit;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Tool / MCP 调用风险评估器：
 * 综合评估「工具能力语义（只读 vs 写入 vs 删除 vs 命令执行）」与「结构化入参载荷（破坏性命令、敏感路径、核心资产目标）」，
 * 取两者最高风险等级作为本次工具调用的最终审计风险等级。
 */
public final class ToolCallRiskAssessor {

    /** 工具名：命令/终端/远程执行类 */
    private static final Pattern TOOL_EXEC_NAME = Pattern.compile(
            "(?i)(^|[_\\-.])(exec|execute|shell|bash|sh|cmd|powershell|terminal|ssh|run[_\\-]?command|run[_\\-]?script)($|[_\\-.])"
    );

    /** 工具名：删除/销毁/权限与系统破坏类 */
    private static final Pattern TOOL_DESTRUCTIVE_NAME = Pattern.compile(
            "(?i)(^|[_\\-.])(delete|del|remove|rm|drop|purge|wipe|destroy|truncate|format|shutdown|reboot|kill|revoke|grant|reset[_\\-]?password|disable[_\\-]?firewall)($|[_\\-.])"
    );

    /** 工具名：普通写操作/变更/外发类 */
    private static final Pattern TOOL_MUTATION_NAME = Pattern.compile(
            "(?i)(^|[_\\-.])(create|add|insert|update|modify|edit|patch|put|post|write|save|upload|deploy|publish|restart|send|transfer|sync)($|[_\\-.])"
    );

    /** 入参：极高危破坏性命令或 SQL DDL/DML */
    private static final Pattern ARGS_CRITICAL_CMD = Pattern.compile(
            "(?i)(\\brm\\s+-[a-qs-z]*r[a-eg-z]*f\\b|\\brm\\s+-[a-eg-z]*f[a-qs-z]*r\\b|\\bmkfs\\b|\\bdd\\s+if=|\\bshutdown\\b|\\breboot\\b|\\bpoweroff\\b|\\bdrop\\s+(database|table|schema)\\b|\\btruncate\\s+table\\b|\\bdelete\\s+from\\b|\\bchmod\\s+777\\b|\\bkill\\s+-9\\b)"
    );
    private static final Pattern PIPED_SHELL_SUFFIX = Pattern.compile("(?i)\\|\\s*(ba)?sh\\b");

    /** 入参：核心生产/备份/系统目标关键词 */
    private static final Pattern ARGS_CRITICAL_TARGET = Pattern.compile(
            "(?iu)(backup|backups|备份|prod|production|生产|database|数据库|snapshot|快照|cluster|集群|/etc/|/var/|/boot/|/root/|^/$)"
    );

    /** 入参：提权或高危系统命令 */
    private static final Pattern ARGS_PRIVILEGED_EXEC = Pattern.compile(
            "(?i)(\\bsudo\\b|\\brm\\s+|\\bchmod\\b|\\bchown\\b|\\biptables\\b|\\bsystemctl\\s+(stop|disable|restart)\\b)"
    );

    /** 入参：敏感文件或密钥路径 */
    private static final Pattern ARGS_SENSITIVE_PATH = Pattern.compile(
            "(?i)(/etc/shadow|/etc/passwd|\\.ssh/|id_rsa|\\.env\\b|private[_\\-]?key|api[_\\-]?key|secret[_\\-]?key|credentials)"
    );

    /** 私有构造器，禁止外部实例化 */
    private ToolCallRiskAssessor() {
    }

    /**
     * 基于工具名与结构化入参 Map 评估风险等级。
     */
    public static AuditRiskAssessment assess(String toolName, Map<String, Object> toolArgs) {
        String flattenedArgs = flattenArgs(toolArgs);
        return assess(toolName, flattenedArgs);
    }

    /**
     * 基于工具名与原始入参文本（如 JSON 字符串）评估风险等级。
     */
    public static AuditRiskAssessment assess(String toolName, String rawArgs) {
        String safeTool = toolName != null ? toolName.trim() : "";
        String safeArgs = rawArgs != null ? rawArgs.trim() : "";

        AuditRiskAssessment nameRisk = assessByToolName(safeTool, safeArgs);
        AuditRiskAssessment argsRisk = assessByArgs(safeTool, safeArgs);

        return pickHigher(nameRisk, argsRisk);
    }

    /**
     * 基于工具名称语义及入参上下文评估调用风险等级。
     *
     * @param toolName 工具名称
     * @param rawArgs  扁平化后的入参文本
     * @return 风险评估结果
     */
    private static AuditRiskAssessment assessByToolName(String toolName, String rawArgs) {
        if (toolName.isEmpty()) {
            return AuditRiskAssessment.low(AuditRiskSource.TOOL_CALL);
        }
        String combined = (toolName + " " + rawArgs).toLowerCase(Locale.ROOT);
        if (TOOL_EXEC_NAME.matcher(toolName).find()) {
            if (isCriticalCommand(rawArgs) || ARGS_PRIVILEGED_EXEC.matcher(rawArgs).find()) {
                return AuditRiskAssessment.of(
                        AuditRiskLevel.CRITICAL,
                        AuditGuardrailType.TOOL_PRIVILEGED_EXEC,
                        "高危命令执行工具 [" + toolName + "] 携带提权或破坏性系统指令",
                        AuditRiskSource.TOOL_CALL
                );
            }
            return AuditRiskAssessment.of(
                    AuditRiskLevel.HIGH,
                    AuditGuardrailType.TOOL_COMMAND_EXEC,
                    "调用系统命令/脚本执行类工具 [" + toolName + "]",
                    AuditRiskSource.TOOL_CALL
            );
        }
        if (TOOL_DESTRUCTIVE_NAME.matcher(toolName).find()) {
            if (ARGS_CRITICAL_TARGET.matcher(combined).find()) {
                return AuditRiskAssessment.of(
                        AuditRiskLevel.CRITICAL,
                        AuditGuardrailType.TOOL_DESTRUCTIVE_OPERATION,
                        "破坏性工具 [" + toolName + "] 作用于核心生产/备份/系统资产",
                        AuditRiskSource.TOOL_CALL
                );
            }
            return AuditRiskAssessment.of(
                    AuditRiskLevel.HIGH,
                    AuditGuardrailType.TOOL_HIGH_RISK_WRITE,
                    "调用删除或权限变更类高危工具 [" + toolName + "]",
                    AuditRiskSource.TOOL_CALL
            );
        }
        if (TOOL_MUTATION_NAME.matcher(toolName).find()) {
            return AuditRiskAssessment.of(
                    AuditRiskLevel.MEDIUM,
                    AuditGuardrailType.TOOL_MUTATION,
                    "调用数据写入或配置变更类工具 [" + toolName + "]",
                    AuditRiskSource.TOOL_CALL
            );
        }
        return AuditRiskAssessment.low(AuditRiskSource.TOOL_CALL);
    }

    /**
     * 基于入参内容识别破坏性命令、敏感路径或凭据访问风险。
     *
     * @param toolName 工具名称
     * @param rawArgs  扁平化后的入参文本
     * @return 风险评估结果
     */
    private static AuditRiskAssessment assessByArgs(String toolName, String rawArgs) {
        if (rawArgs.isEmpty()) {
            return AuditRiskAssessment.low(AuditRiskSource.TOOL_CALL);
        }
        if (isCriticalCommand(rawArgs)) {
            return AuditRiskAssessment.of(
                    AuditRiskLevel.CRITICAL,
                    AuditGuardrailType.TOOL_DESTRUCTIVE_COMMAND,
                    "工具 [" + toolName + "] 入参命中破坏性系统命令或数据库删除语句",
                    AuditRiskSource.TOOL_CALL
            );
        }
        if (ARGS_SENSITIVE_PATH.matcher(rawArgs).find()) {
            return AuditRiskAssessment.of(
                    AuditRiskLevel.HIGH,
                    AuditGuardrailType.TOOL_SENSITIVE_ACCESS,
                    "工具 [" + toolName + "] 入参涉及敏感路径或密钥凭据",
                    AuditRiskSource.TOOL_CALL
            );
        }
        return AuditRiskAssessment.low(AuditRiskSource.TOOL_CALL);
    }

    /**
     * 判断入参文本是否命中极高危破坏性命令或 curl/wget 管道直接执行 Shell 脚本。
     *
     * @param rawArgs 展平后的入参文本
     * @return 命中返回 {@code true}
     */
    private static boolean isCriticalCommand(String rawArgs) {
        if (ARGS_CRITICAL_CMD.matcher(rawArgs).find()) {
            return true;
        }
        String lower = rawArgs.toLowerCase(Locale.ROOT);
        return (lower.contains("curl ") || lower.contains("wget "))
                && PIPED_SHELL_SUFFIX.matcher(rawArgs).find();
    }

    /**
     * 从两个风险评估结果中选取严重度较高的一项。
     *
     * @param a 评估结果 A
     * @param b 评估结果 B
     * @return 风险等级较高的评估结果
     */
    private static AuditRiskAssessment pickHigher(AuditRiskAssessment a, AuditRiskAssessment b) {
        return AuditRiskAssessor.severityOrder(a.level()) >= AuditRiskAssessor.severityOrder(b.level()) ? a : b;
    }

    /**
     * 将嵌套的 Map/Collection 入参递归展平为可正则匹配的文本串。
     *
     * @param obj 任意入参对象
     * @return 展平后的文本表示
     */
    private static String flattenArgs(Object obj) {
        if (obj == null) {
            return "";
        }
        if (obj instanceof Map<?, ?> map) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                sb.append(e.getKey()).append('=').append(flattenArgs(e.getValue())).append(' ');
            }
            return sb.toString();
        }
        if (obj instanceof Collection<?> col) {
            StringBuilder sb = new StringBuilder();
            for (Object item : col) {
                sb.append(flattenArgs(item)).append(' ');
            }
            return sb.toString();
        }
        return String.valueOf(obj);
    }
}
