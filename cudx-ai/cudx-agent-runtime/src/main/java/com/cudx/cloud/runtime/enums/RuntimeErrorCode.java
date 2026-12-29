package com.cudx.cloud.runtime.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 智能体运行时业务错误码枚举（对应 {@code cudx-agent-runtime/src/main/resources/i18n/messages_*.properties}）。
 */
public enum RuntimeErrorCode implements ErrorCode {

    SKILL_ACCESS_DENIED(403, "runtime.skill.access_denied", "无权访问该技能"),
    SESSION_CONTEXT_MISSING(401, "runtime.auth.session_context_missing", "未登录或会话上下文缺失"),
    TENANT_CONTEXT_MISSING(401, "runtime.auth.tenant_context_missing", "未登录或缺少租户上下文"),
    SESSION_GENERATING_CONFLICT(409, "runtime.run.session_generating_conflict", "当前会话正在生成回复，请等待完成后再发送新消息"),
    RUN_NOT_FOUND_OR_EXPIRED(404, "runtime.run.not_found_or_expired", "对话运行任务不存在或已过期"),
    RUN_OPERATION_FORBIDDEN(403, "runtime.run.operation_forbidden", "无权操作或中止其他用户的对话生成任务"),
    MODEL_CONFIG_TENANT_REQUIRED(401, "runtime.model.tenant_required", "缺少租户上下文，无法解析模型配置"),
    MODEL_SNAPSHOT_TENANT_REQUIRED(401, "runtime.model.snapshot_tenant_required", "缺少租户上下文，无法解析模型配置快照"),
    TOKEN_QUOTA_DAILY_EXCEEDED(429, "runtime.quota.daily_exceeded", "Token 配额已用尽（今日已用 {0} / 上限 {1} Token），请联系管理员调整额度或等待下周期重置"),
    TOKEN_QUOTA_MONTHLY_EXCEEDED(429, "runtime.quota.monthly_exceeded", "Token 配额已用尽（本月已用 {0} / 上限 {1} Token），请联系管理员调整额度或等待下周期重置"),
    TRACE_RUN_ID_REQUIRED(400, "runtime.trace.run_id_required", "runId 不能为空"),
    TRACE_RUN_NOT_FOUND(404, "runtime.trace.run_not_found", "未找到对应的运行轨迹记录"),
    TRACE_RUN_ACCESS_DENIED(403, "runtime.trace.run_access_denied", "无权查看该运行轨迹"),
    MEMORY_CONTENT_REQUIRED(400, "runtime.memory.content_required", "记忆内容不能为空"),
    MEMORY_NOT_FOUND(404, "runtime.memory.not_found", "记忆条目不存在或无权操作"),
    SESSION_ID_REQUIRED(400, "runtime.session.id_required", "会话 ID 不能为空"),
    SESSION_NOT_FOUND_OR_FORBIDDEN(403, "runtime.session.not_found_or_forbidden", "会话不存在或无权访问"),
    SESSION_ORG_MISMATCH(403, "runtime.session.org_mismatch", "该会话不属于当前激活组织，请切换组织后访问"),
    AI_REQUEST_REQUIRED(400, "runtime.ai.request_required", "AI 执行请求不能为空"),
    AI_EXECUTION_FAILED(500, "runtime.ai.execution_failed", "AI 能力执行失败：{0}"),
    AI_EXECUTION_TIMEOUT(504, "runtime.ai.execution_timeout", "AI 模型执行超时（超过 {0} 秒）"),
    AI_EXECUTION_INTERRUPTED(499, "runtime.ai.execution_interrupted", "AI 模型执行已中断"),
    AI_EXECUTION_EXCEPTION(500, "runtime.ai.execution_exception", "AI 模型执行异常：{0}"),
    PROMPT_TEMPLATE_LOAD_FAILED(404, "runtime.ai.prompt_template_load_failed", "无法加载 Prompt 模板：{0}"),
    AGENT_APP_IDENTIFIER_REQUIRED(400, "runtime.ai.agent_app_identifier_required", "AGENT_APP 模式必须指定 agentAppId 或 agentAppCode"),
    AGENT_APP_NOT_FOUND_OR_UNPUBLISHED(404, "runtime.ai.agent_app_not_found_or_unpublished", "指定的 Agent 应用不存在或尚未发布"),
    SKILL_NAME_REQUIRED(400, "runtime.ai.skill_name_required", "SKILL 模式必须指定技能名称"),
    TOOL_APPROVAL_NOT_FOUND(404, "runtime.tool.approval_not_found", "待审批工具调用记录不存在"),
    TOOL_APPROVAL_FORBIDDEN(403, "runtime.tool.approval_forbidden", "无权审批其他用户的工具调用请求"),
    TOOL_APPROVAL_ALREADY_HANDLED(400, "runtime.tool.approval_already_handled", "该工具调用已处理，无法重复审批");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    RuntimeErrorCode(int code, String messageCode, String defaultMessage) {
        this.code = code;
        this.messageCode = messageCode;
        this.defaultMessage = defaultMessage;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String messageCode() {
        return messageCode;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }
}
