package com.cudx.cloud.admin.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * AI 治理控制台业务错误码枚举（对应 {@code cudx-platform-admin/src/main/resources/i18n/messages_*.properties}）。
 */
public enum PlatformAdminErrorCode implements ErrorCode {

    SESSION_EXPIRED(401, "admin.auth.session_expired", "未登录或会话已过期"),
    SESSION_INVALID(401, "admin.auth.session_invalid", "未登录或会话已失效"),
    TENANT_ID_REQUIRED(400, "admin.common.tenant_id_required", "租户标识不能为空"),

    // Agent 应用
    AGENT_CODE_EXISTS(400, "admin.agent.code_exists", "Agent 应用编码已存在：{0}"),
    AGENT_NAME_REQUIRED(400, "admin.agent.name_required", "应用名称不能为空"),
    AGENT_CODE_REQUIRED(400, "admin.agent.code_required", "应用编码不能为空"),
    AGENT_ID_INVALID(400, "admin.agent.id_invalid", "无效的 Agent 应用 ID"),
    AGENT_DISABLED(403, "admin.agent.disabled", "该 Agent 应用已停用，无法运行"),
    AGENT_DISABLED_WITH_CODE(403, "admin.agent.disabled_with_code", "该 Agent 应用已停用，无法运行：{0}"),
    AGENT_UNPUBLISHED(404, "admin.agent.unpublished", "该 Agent 应用尚未发布可用版本"),
    AGENT_UNPUBLISHED_WITH_CODE(404, "admin.agent.unpublished_with_code", "该 Agent 应用尚未发布可用版本：{0}"),
    AGENT_VERSION_NOT_FOUND(404, "admin.agent.version_not_found", "指定的 Agent 历史版本不存在或不属于该应用"),
    AGENT_NOT_FOUND_BY_CODE(404, "admin.agent.not_found_by_code", "Agent 应用不存在：{0}"),
    AGENT_PUBLISHED_VERSION_NOT_FOUND(404, "admin.agent.published_version_not_found", "Agent 应用已发布版本不存在：{0}"),
    AGENT_CROSS_TENANT_FORBIDDEN(403, "admin.agent.cross_tenant_forbidden", "无权跨租户访问该 Agent 应用"),
    AGENT_ACCESS_DENIED(403, "admin.agent.access_denied", "无权访问该 Agent 应用"),
    AGENT_DRAFT_DEBUG_FORBIDDEN(403, "admin.agent.draft_debug_forbidden", "无权调试该 Agent 应用的草稿版本"),
    AGENT_NOT_FOUND(404, "admin.agent.not_found", "Agent 应用不存在或无权操作"),

    // 模型与供应商
    MODEL_NOT_FOUND_OR_FORBIDDEN(404, "admin.model.not_found_or_forbidden", "模型定义不存在或无权操作"),
    MODEL_NOT_FOUND(404, "admin.model.not_found", "模型定义不存在"),
    LOCAL_PROVIDER_NOT_FOUND(404, "admin.model.local_provider_not_found", "未找到当前租户下对应的本地模型供应商"),
    PROVIDER_BASE_URL_MISSING(400, "admin.model.provider_base_url_missing", "模型供应商未配置服务地址"),
    REMOTE_MODEL_LIST_FETCH_FAILED(400, "admin.model.remote_list_fetch_failed", "拉取远程模型列表失败：{0}"),
    IMPORT_MODEL_REQUIRED(400, "admin.model.import_required", "请至少勾选一个要导入的模型"),
    ENABLED_MODEL_NOT_FOUND_BY_TYPE(404, "admin.model.enabled_not_found_by_type", "未找到当前租户下已启用的 {0} 模型"),
    PROVIDER_NAME_REQUIRED(400, "admin.model.provider_name_required", "供应商名称不能为空"),
    PROVIDER_BASE_URL_REQUIRED(400, "admin.model.provider_base_url_required", "服务基础地址不能为空"),
    PROVIDER_HEALTH_PATH_INVALID(400, "admin.model.provider_health_path_invalid", "自定义探活路径必须为合法相对路径，例如 /health 或 /v1/models"),
    PROVIDER_NOT_FOUND_OR_FORBIDDEN(404, "admin.model.provider_not_found_or_forbidden", "模型供应商不存在或无权操作"),
    MODEL_PROVIDER_NOT_FOUND(404, "admin.model.provider_not_found", "模型所属供应商不存在"),
    MODEL_SNAPSHOT_NOT_FOUND(404, "admin.model.snapshot_not_found", "模型配置快照不存在"),

    // Prompt 工坊
    PROMPT_CODE_EXISTS(400, "admin.prompt.code_exists", "Prompt 模板编码已存在：{0}"),
    PROMPT_TARGET_VERSION_NOT_FOUND(404, "admin.prompt.target_version_not_found", "目标 Prompt 版本不存在"),
    PROMPT_CODE_REQUIRED(400, "admin.prompt.code_required", "Prompt 模板编码不能为空"),
    PROMPT_NOT_FOUND_BY_CODE(404, "admin.prompt.not_found_by_code", "Prompt 模板不存在：{0}"),
    PROMPT_UNPUBLISHED_BY_CODE(404, "admin.prompt.unpublished_by_code", "Prompt 模板尚未发布可用版本：{0}"),
    PROMPT_PUBLISHED_VERSION_NOT_FOUND(404, "admin.prompt.published_version_not_found", "Prompt 已发布版本不存在：{0}"),
    PROMPT_VERSION_ID_REQUIRED(400, "admin.prompt.version_id_required", "Prompt 版本 ID 不能为空"),
    PROMPT_VERSION_NOT_FOUND(404, "admin.prompt.version_not_found", "Prompt 版本不存在"),
    PROMPT_OWNER_TEMPLATE_NOT_FOUND(404, "admin.prompt.owner_template_not_found", "所属 Prompt 模板不存在"),
    PROMPT_RENDER_REQUEST_REQUIRED(400, "admin.prompt.render_request_required", "渲染请求不能为空"),
    PROMPT_TEMPLATE_CODE_REQUIRED(400, "admin.prompt.template_code_required", "模板编码不能为空"),
    PROMPT_TEMPLATE_NAME_REQUIRED(400, "admin.prompt.template_name_required", "模板名称不能为空"),
    PROMPT_TEMPLATE_NOT_FOUND(404, "admin.prompt.template_not_found", "Prompt 模板不存在或无权操作"),

    // 发布门禁与候选包
    BUNDLE_PILOT_CODE_REQUIRED(400, "admin.bundle.pilot_code_required", "试点编码 pilotCode 不能为空"),
    BUNDLE_AGENT_FROZEN_REQUIRED(400, "admin.bundle.agent_frozen_required", "候选发布包必须同时冻结 agentAppId 与 agentAppVersionId"),
    BUNDLE_WORKFLOW_FROZEN_REQUIRED(400, "admin.bundle.workflow_frozen_required", "候选发布包必须同时冻结 workflowDefinitionId 与有效 workflowVersion"),
    BUNDLE_MODEL_REQUIRED(400, "admin.bundle.model_required", "候选发布包必须指定 modelDefinitionId 以冻结不可变模型快照"),
    BUNDLE_EVAL_CASE_FIELDS_REQUIRED(400, "admin.bundle.eval_case_fields_required", "评测用例缺少输入内容或期望断言关键词（expectedKeyword），禁止空断言通过门禁"),
    BUNDLE_EVAL_CASE_ID_INVALID(400, "admin.bundle.eval_case_id_invalid", "手工评测用例编号不能为空或重复"),
    BUNDLE_EVAL_MIN_CASES_REQUIRED(400, "admin.bundle.eval_min_cases_required", "评测门禁至少需要 {0} 条有效用例（当前仅 {1} 条），禁止单条简单用例通过门禁"),
    BUNDLE_WORKFLOW_CONTRACT_LOAD_FAILED(409, "admin.bundle.workflow_contract_load_failed", "无法加载候选包绑定工作流版本（{0} v{1}）的 AI 节点契约，按 fail-closed 阻断评测：{2}"),
    BUNDLE_WORKFLOW_CONTRACT_UNAVAILABLE(503, "admin.bundle.workflow_contract_unavailable", "查询工作流版本 AI 节点契约服务不可用，按 fail-closed 阻断评测：{0}"),
    BUNDLE_NODE_AGENT_UNCONFIGURED(409, "admin.bundle.node_agent_unconfigured", "工作流节点（{0}）未配置关联的 agentAppId 或 agentAppCode，生产执行将失败，拒绝评测"),
    BUNDLE_NODE_AGENT_ID_MISMATCH(409, "admin.bundle.node_agent_id_mismatch", "工作流节点（{0}）配置的 agentAppId={1} 与候选发布包冻结的 agentAppId={2} 不一致，拒绝评测以防上线后版本归属校验失败"),
    BUNDLE_NODE_AGENT_CODE_MISMATCH(409, "admin.bundle.node_agent_code_mismatch", "工作流节点（{0}）配置的 agentAppCode={1} 与候选发布包冻结的 agentAppCode={2} 不一致，拒绝评测"),
    BUNDLE_EVAL_TARGET_NODE_NOT_FOUND(400, "admin.bundle.eval_target_node_not_found", "评测用例（{0}）指定的目标节点 targetNodeId={1} 不存在于绑定工作流版本的 AI_AGENT 节点中"),
    BUNDLE_NODE_NO_EVAL_CASES(400, "admin.bundle.node_no_eval_cases", "工作流节点（{0}）未分配任何评测用例，禁止跳过节点通过发布门禁"),
    BUNDLE_MISSING_FROZEN_AGENT(409, "admin.bundle.missing_frozen_agent", "候选发布包缺少冻结的 agentAppId 或 agentAppVersionId，禁止评测、激活或回退"),
    BUNDLE_MISSING_FROZEN_WORKFLOW(409, "admin.bundle.missing_frozen_workflow", "候选发布包缺少冻结的 workflowDefinitionId 或 workflowVersion，禁止评测、激活或回退"),
    BUNDLE_MISSING_FROZEN_MODEL_SNAPSHOT(409, "admin.bundle.missing_frozen_model_snapshot", "候选发布包缺少不可变模型配置快照 modelSnapshotId，禁止评测、激活或回退"),
    BUNDLE_FROZEN_AGENT_VERSION_MISSING(409, "admin.bundle.frozen_agent_version_missing", "候选包绑定的冻结 Agent 版本（{0}）不存在，拒绝退回静态 Prompt 执行评测"),
    BUNDLE_FROZEN_AGENT_VERSION_LOAD_FAILED(409, "admin.bundle.frozen_agent_version_load_failed", "无法加载候选包绑定的冻结 Agent 版本（{0}），按 fail-closed 阻断评测：{1}"),
    BUNDLE_EVAL_GATE_NOT_PASSED(409, "admin.bundle.eval_gate_not_passed", "候选发布包未通过匹配的评测门禁，禁止激活生效"),
    BUNDLE_MODEL_SNAPSHOT_MISSING(409, "admin.bundle.model_snapshot_missing", "候选发布包引用的不可变模型配置快照缺失，禁止激活"),
    BUNDLE_MODEL_DELETED(409, "admin.bundle.model_deleted", "关联模型定义已删除，请重新冻结候选包并评测"),
    BUNDLE_MODEL_REVISION_DRIFT(409, "admin.bundle.model_revision_drift", "关联模型配置已发生变更（候选包修订={0}，当前最新修订={1}），旧评测已失效，请重新冻结候选包并完成评测"),
    BUNDLE_PROVIDER_DELETED(409, "admin.bundle.provider_deleted", "关联模型供应商已删除，请重新冻结候选包并评测"),
    BUNDLE_PROVIDER_CONFIG_DRIFT(409, "admin.bundle.provider_config_drift", "关联模型或供应商配置（地址/密钥/参数）已发生变更，旧评测已失效，请重新冻结候选包并完成评测"),
    BUNDLE_EVAL_DETAIL_MISSING(409, "admin.bundle.eval_detail_missing", "评测记录缺少服务端执行明细，禁止激活或回退"),
    BUNDLE_EVAL_DETAIL_INVALID(409, "admin.bundle.eval_detail_invalid", "评测记录明细格式非法，禁止激活或回退"),
    BUNDLE_EVAL_SOURCE_UNTRUSTED(409, "admin.bundle.eval_source_untrusted", "仅认可服务端真实模型评测执行器生成的门禁记录，禁止使用自报评测激活发布包"),
    BUNDLE_EVAL_GATE_VERSION_EXPIRED(409, "admin.bundle.eval_gate_version_expired", "历史评测记录的门禁规则版本已过期（当前={0}，要求={1}），请按最新工作流契约重新评测后再激活或回退"),
    BUNDLE_EVAL_DETAIL_PARSE_FAILED(409, "admin.bundle.eval_detail_parse_failed", "评测记录明细解析失败，禁止激活或回退：{0}"),
    BUNDLE_NOT_FOUND(404, "admin.bundle.not_found", "候选发布包不存在"),
    BUNDLE_CROSS_TENANT_FORBIDDEN(403, "admin.bundle.cross_tenant_forbidden", "无权跨租户操作该候选发布包"),

    // Token 配额规则
    QUOTA_RULE_EXISTS(400, "admin.quota.rule_exists", "该生效维度与目标已存在配额规则，请直接编辑"),
    QUOTA_RULE_NOT_FOUND(404, "admin.quota.rule_not_found", "配额规则不存在"),
    QUOTA_RULE_CONFLICT(400, "admin.quota.rule_conflict", "目标配额规则已存在冲突，请检查维度与对象"),
    QUOTA_SCOPE_REQUIRED(400, "admin.quota.scope_required", "配额生效维度不能为空"),
    QUOTA_TARGET_REQUIRED(400, "admin.quota.target_required", "请选择配额目标对象");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    PlatformAdminErrorCode(int code, String messageCode, String defaultMessage) {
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
