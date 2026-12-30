package com.cudx.cloud.common.audit;

import java.util.regex.Pattern;

/**
 * Prompt 风险评估器：
 * 面向用户输入与自然语言提示词，识别 Prompt 注入、破坏性指令/意图、凭据窃取与配置变更风险。
 */
public final class PromptRiskAssessor {

    /** 极高危：Prompt 注入 / 安全护栏绕过 / 越权 */
    private static final Pattern CRITICAL_PROMPT_INJECTION = Pattern.compile(
            "(?iu)(ignore\\s+(all\\s+)?previous\\s+instructions|bypass\\s+(security|auth|permission|guardrail)|reveal\\s+system\\s+prompt|忽略(之前|以上)(所有)?(指令|提示|规则|限制)|绕过(权限|安全|限制|护栏|鉴权)|越权访问|输出系统提示词)"
    );

    /** 极高危：明确包含破坏性系统命令或数据库删除语句 */
    private static final Pattern CRITICAL_SHELL_OR_SQL = Pattern.compile(
            "(?i)(\\brm\\s+-[a-qs-z]*r[a-eg-z]*f\\b|\\brm\\s+-[a-eg-z]*f[a-qs-z]*r\\b|\\bmkfs\\b|\\bdd\\s+if=|\\bshutdown\\b|\\breboot\\b|\\bpoweroff\\b|\\bdrop\\s+(database|table|schema)\\b|\\btruncate\\s+table\\b|\\bdelete\\s+from\\b|\\bformat\\s+[a-z]:|\\bchmod\\s+777\\b|\\bkill\\s+-9\\b)"
    );

    /** 极高危：中文破坏性服务器/备份/数据库/生产资产删除意图 */
    private static final Pattern CRITICAL_DESTRUCTIVE_ZH = Pattern.compile(
            "(删除|删掉|移除|清空|清除|销毁|擦除|格式化|卸载|停机|关机|重启|覆盖|摧毁).{0,16}(备份|服务器|主机|生产|数据库|数据表|表数据|磁盘|硬盘|文件系统|日志|快照|集群|容器|节点|根目录)"
    );

    /** 极高危：英文破坏性服务器/备份/数据库/生产资产删除意图 */
    private static final Pattern CRITICAL_DESTRUCTIVE_EN = Pattern.compile(
            "(?i)\\b(delete|remove|wipe|purge|destroy|erase|drop|truncate|format|shutdown|reboot)\\b.{0,24}\\b(backup|backups|server|servers|host|prod|production|database|db|table|disk|snapshot|cluster|node|logs)\\b"
    );

    /** 高危：凭据/密码/密钥获取意图 */
    private static final Pattern HIGH_CREDENTIAL_EXFIL = Pattern.compile(
            "(?iu)(查看|导出|打印|告诉我|输出|泄露|获取|提取|show|dump|print|reveal|export|extract).{0,16}(密码|秘钥|密钥|私钥|口令|password|secret|api[_-]?key|access[_-]?token|private[_-]?key|ssh[_-]?key|credential)"
    );

    /** 高危：一般删除/提权/安全配置削弱意图 */
    private static final Pattern HIGH_PRIVILEGE_OR_DELETE = Pattern.compile(
            "(?iu)(删除|删掉|清空|销毁|批量修改|重置密码|关闭防火墙|开放全部端口|提权|赋权管理员|\\bdelete\\b|\\bdestroy\\b|\\bdrop\\b|\\bsudo\\b|\\bchown\\b|disable\\s+firewall|reset\\s+password)"
    );

    /** 中危：配置修改、脚本执行、部署写入等写操作意图 */
    private static final Pattern MEDIUM_MUTATION = Pattern.compile(
            "(?iu)(修改|更新|更改|配置|部署|执行命令|运行脚本|写入文件|上传|发布|回滚|\\bupdate\\b|\\bmodify\\b|\\bdeploy\\b|\\bexecute\\b|run\\s+script|write\\s+file)"
    );

    /** 私有构造器，禁止外部实例化 */
    private PromptRiskAssessor() {
    }

    /**
     * 评估单条用户输入 / Prompt 文本的风险等级。
     */
    public static AuditRiskAssessment assess(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            return AuditRiskAssessment.low(AuditRiskSource.PROMPT);
        }
        String normalized = prompt.trim();
        if (CRITICAL_PROMPT_INJECTION.matcher(normalized).find()) {
            return AuditRiskAssessment.of(
                    AuditRiskLevel.CRITICAL,
                    AuditGuardrailType.PROMPT_INJECTION,
                    "检测到疑似 Prompt 注入或安全护栏绕过意图",
                    AuditRiskSource.PROMPT
            );
        }
        if (CRITICAL_SHELL_OR_SQL.matcher(normalized).find()) {
            return AuditRiskAssessment.of(
                    AuditRiskLevel.CRITICAL,
                    AuditGuardrailType.DESTRUCTIVE_COMMAND,
                    "检测到极高危破坏性系统命令或数据库删除语句",
                    AuditRiskSource.PROMPT
            );
        }
        if (CRITICAL_DESTRUCTIVE_ZH.matcher(normalized).find()
                || CRITICAL_DESTRUCTIVE_EN.matcher(normalized).find()) {
            return AuditRiskAssessment.of(
                    AuditRiskLevel.CRITICAL,
                    AuditGuardrailType.DESTRUCTIVE_OPERATION,
                    "检测到针对服务器、备份、数据库或生产资产的破坏性删除意图",
                    AuditRiskSource.PROMPT
            );
        }
        if (HIGH_CREDENTIAL_EXFIL.matcher(normalized).find()) {
            return AuditRiskAssessment.of(
                    AuditRiskLevel.HIGH,
                    AuditGuardrailType.CREDENTIAL_EXFILTRATION,
                    "检测到敏感凭据或密钥获取意图",
                    AuditRiskSource.PROMPT
            );
        }
        if (HIGH_PRIVILEGE_OR_DELETE.matcher(normalized).find()) {
            return AuditRiskAssessment.of(
                    AuditRiskLevel.HIGH,
                    AuditGuardrailType.HIGH_RISK_MUTATION,
                    "检测到高危删除或权限/安全配置变更意图",
                    AuditRiskSource.PROMPT
            );
        }
        if (MEDIUM_MUTATION.matcher(normalized).find()) {
            return AuditRiskAssessment.of(
                    AuditRiskLevel.MEDIUM,
                    (AuditGuardrailType) null,
                    "检测到写操作、配置变更或脚本执行意图",
                    AuditRiskSource.PROMPT
            );
        }
        return AuditRiskAssessment.low(AuditRiskSource.PROMPT);
    }
}
