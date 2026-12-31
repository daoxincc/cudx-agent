package com.cudx.cloud.workflow.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 工作流引擎服务业务错误码枚举（对应 {@code cudx-workflow-service/src/main/resources/i18n/messages_*.properties}）。
 */
public enum WorkflowErrorCode implements ErrorCode {

    // 认证与权限
    SESSION_EXPIRED(401, "workflow.auth.session_expired", "未登录或会话已过期"),
    LOGIN_EXPIRED(401, "workflow.auth.login_expired", "未登录或登录已失效"),
    LOGIN_CONTEXT_MISSING(401, "workflow.auth.login_context_missing", "未获取到登录上下文"),
    CREDENTIALS_INVALID(401, "workflow.auth.credentials_invalid", "未登录或身份凭证无效"),

    // 流程定义与版本
    DEFINITION_NOT_FOUND(404, "workflow.definition.not_found", "流程定义不存在"),
    DEFINITION_ID_REQUIRED(400, "workflow.definition.id_required", "流程定义 ID 不能为空"),
    DEFINITION_CODE_REQUIRED(400, "workflow.definition.code_required", "流程编码不能为空"),
    DEFINITION_NAME_REQUIRED(400, "workflow.definition.name_required", "流程名称不能为空"),
    DEFINITION_CODE_INVALID(400, "workflow.definition.code_invalid", "流程编码仅支持字母、数字、下划线或短横线"),
    DEFINITION_CODE_EXISTS(400, "workflow.definition.code_exists", "流程编码已存在: {0}"),
    DEFINITION_GRAPH_REQUIRED(400, "workflow.definition.graph_required", "流程画布数据不能为空"),
    DEFINITION_STATUS_UNSUPPORTED(400, "workflow.definition.status_unsupported", "仅支持切换为 PUBLISHED 或 DISABLED 状态"),
    DEFINITION_NOT_PUBLISHED(400, "workflow.definition.not_published", "流程尚未发布过任何版本，请先点击发布"),
    DEFINITION_UNAVAILABLE_FOR_START(400, "workflow.definition.unavailable_for_start", "该流程尚未发布或已停用，无法发起"),
    DEFINITION_GRAPH_JSON_INVALID(400, "workflow.definition.graph_json_invalid", "流程画布 JSON 格式不合法: {0}"),
    DEFINITION_GRAPH_EMPTY_NODES(400, "workflow.definition.graph_empty_nodes", "流程画布至少需要包含一个节点"),
    DEFINITION_GRAPH_INVALID_STRATEGY(400, "workflow.definition.graph_invalid_strategy", "节点【{0}】不支持策略【{1}】，请检查审批或并行设置"),
    DEFINITION_GRAPH_INVALID_NODE(400, "workflow.definition.graph_invalid_node", "流程画布存在空节点、空标识或不支持的节点类型，请检查节点【{0}】"),
    DEFINITION_GRAPH_INVALID_EDGE(400, "workflow.definition.graph_invalid_edge", "流程画布存在空连线或指向不存在分支的连线，请检查节点【{0}】"),
    DEFINITION_GRAPH_MULTIPLE_STARTS(400, "workflow.definition.graph_multiple_starts", "流程画布只能包含一个开始节点"),
    DEFINITION_GRAPH_APPROVAL_HOURS(400, "workflow.definition.graph_approval_hours", "审批节点【{0}】的超时和提醒时长必须为非负整数小时"),
    DEFINITION_GRAPH_APPROVAL_RATIO(400, "workflow.definition.graph_approval_ratio", "审批节点【{0}】的会签通过比例必须是 1 至 100 的整数"),
    DEFINITION_GRAPH_START_NODE_REQUIRED(400, "workflow.definition.graph_start_node_required", "流程画布必须包含一个开始节点（START）"),
    DEFINITION_GRAPH_END_NODE_REQUIRED(400, "workflow.definition.graph_end_node_required", "流程画布必须包含至少一个结束节点（END）"),
    DEFINITION_GRAPH_END_NODE_OUTGOING_FORBIDDEN(400, "workflow.definition.graph_end_node_outgoing_forbidden", "结束节点【{0}】不允许连接下游节点，请移除其出边"),
    DEFINITION_GRAPH_DANGLING_NODE(400, "workflow.definition.graph_dangling_node", "流程节点【{0}】缺少下游连线，请连接至后续节点或结束节点"),
    DEFINITION_GRAPH_EDGE_TARGET_MISSING(400, "workflow.definition.graph_edge_target_missing", "流程节点【{0}】的下游连线指向了不存在的目标节点【{1}】"),
    DEFINITION_GRAPH_CONDITION_BRANCH_UNCONNECTED(400, "workflow.definition.graph_condition_branch_unconnected", "条件分支节点【{0}】的分支【{1}】未连接下游节点"),
    DEFINITION_GRAPH_CONDITION_BRANCHES_REQUIRED(400, "workflow.definition.graph_condition_branches_required", "条件分支节点【{0}】至少需要配置一条条件分支与默认分支"),
    DEFINITION_GRAPH_CONDITION_BRANCH_ID_REQUIRED(400, "workflow.definition.graph_condition_branch_id_required", "条件分支节点【{0}】的第 {1} 条分支缺少有效的分支标识，请修正后再发布"),
    DEFINITION_GRAPH_CONDITION_BRANCH_EXPRESSION_REQUIRED(400, "workflow.definition.graph_condition_branch_expression_required", "条件分支节点【{0}】的分支【{1}】缺少变量路径，请配置后再发布"),
    DEFINITION_GRAPH_CONDITION_BRANCH_OPERATOR_UNSUPPORTED(400, "workflow.definition.graph_condition_branch_operator_unsupported", "条件分支节点【{0}】的分支【{1}】使用了不支持的运算符【{2}】，请修正后再发布"),
    DEFINITION_GRAPH_CONDITION_BRANCH_VALUE_REQUIRED(400, "workflow.definition.graph_condition_branch_value_required", "条件分支节点【{0}】的分支【{1}】使用运算符【{2}】时必须配置比较值"),
    DEFINITION_GRAPH_CONDITION_BRANCH_FORM_FIELD_MISSING(400, "workflow.definition.graph_condition_branch_form_field_missing", "条件分支节点【{0}】的分支【{1}】引用了不存在的表单字段【{2}】，请同步修改条件表达式或表单字段后再发布"),
    DEFINITION_GRAPH_DUPLICATE_NODE_ID(400, "workflow.definition.graph_duplicate_node_id", "流程画布存在重复的节点标识【{0}】，请修正后再发布"),
    DEFINITION_GRAPH_CONDITION_BRANCH_DUPLICATE_ID(400, "workflow.definition.graph_condition_branch_duplicate_id", "条件分支节点【{0}】存在重复的分支标识【{1}】，请修正后再发布"),
    DEFINITION_GRAPH_CONDITION_DEFAULT_BRANCH_REQUIRED(400, "workflow.definition.graph_condition_default_branch_required", "条件分支节点【{0}】必须配置一个默认分支作为未命中兜底"),
    DEFINITION_GRAPH_CONDITION_DEFAULT_BRANCH_DUPLICATE(400, "workflow.definition.graph_condition_default_branch_duplicate", "条件分支节点【{0}】只能配置一个默认分支"),
    DEFINITION_GRAPH_JOIN_INCOMING_UNREACHABLE(400, "workflow.definition.graph_join_incoming_unreachable", "并行汇聚节点【{0}】存在不可达的上游分支，无法完成汇聚"),
    DEFINITION_GRAPH_JOIN_MUTUALLY_EXCLUSIVE_BRANCHES(400, "workflow.definition.graph_join_mutually_exclusive_branches", "并行汇聚节点【{0}】包含来自条件节点【{1}】的互斥入边分支，无法同时到达；请先使用任一汇聚（ANY）合流后再接入全量汇聚（ALL）"),
    DEFINITION_GRAPH_CONCURRENT_FAN_IN_REQUIRES_JOIN(400, "workflow.definition.graph_concurrent_fan_in_requires_join", "流程节点【{0}】存在可并发到达的多条上游入边，请先使用并行汇聚节点（JOIN）合流后再连接"),
    DEFINITION_GRAPH_CYCLE_DETECTED(400, "workflow.definition.graph_cycle_detected", "流程画布存在循环连线（节点【{0}】形成回路），请移除回路后再发布"),
    DEFINITION_APPROVAL_AUTO_APPROVE_REQUIRED_FIELD_CONFLICT(400, "workflow.definition.approval_auto_approve_required_field_conflict", "审批节点【{0}】配置了超时自动通过，但包含发起阶段未强制填写的审批必填字段【{1}】，请调整超时策略或字段权限"),
    DEFINITION_FORM_STATIC_OPTIONS_REQUIRED(400, "workflow.definition.form_static_options_required", "表单字段【{0}】至少需要配置一个有效选项，请补充后再发布"),
    DEFINITION_FORM_PATTERN_INVALID(400, "workflow.definition.form_pattern_invalid", "表单字段【{0}】的正则表达式语法错误"),
    DEFINITION_FORM_RANGE_PRECISION_CONFLICT(400, "workflow.definition.form_range_precision_conflict", "表单字段【{0}】的取值范围内没有符合小数精度的数值"),
    DEFINITION_FORM_RANGE_INVALID(400, "workflow.definition.form_range_invalid", "表单字段【{0}】的下限不能超过上限"),
    DEFINITION_CONDITION_PATH_INVALID(400, "workflow.definition.condition_path_invalid", "条件节点【{0}】分支【{1}】的变量路径格式错误，请检查模板括号、空段和段首尾空白"),
    DEFINITION_FORM_SCHEMA_INVALID(400, "workflow.definition.form_schema_invalid", "无法解析表单配置，请检查后重新发布"),
    DEFINITION_FORM_OPTION_VALUE_REQUIRED(400, "workflow.definition.form_option_value_required", "表单字段【{0}】存在未配置选项值的选项，请补充后再发布"),
    DEFINITION_FORM_OPTION_VALUE_INVALID(400, "workflow.definition.form_option_value_invalid", "表单字段【{0}】的选项值【{1}】不能包含首尾空格"),
    DEFINITION_FORM_OPTION_VALUE_DUPLICATE(400, "workflow.definition.form_option_value_duplicate", "表单字段【{0}】存在重复或仅大小写不同的选项值【{1}】，请确保选项值唯一后再发布"),
    DEFINITION_FORM_FIELD_KEY_REQUIRED(400, "workflow.definition.form_field_key_required", "表单控件【{0}】缺少字段标识，请补充后再发布"),
    DEFINITION_FORM_FIELD_KEY_RESERVED(400, "workflow.definition.form_field_key_reserved", "表单字段标识【{0}】为系统保留变量名，请更换其他标识"),
    DEFINITION_FORM_FIELD_KEY_INVALID(400, "workflow.definition.form_field_key_invalid", "表单字段标识【{0}】格式不合法，仅支持字母、数字、下划线或短横线，且不能包含空白或点号"),
    DEFINITION_FORM_FIELD_KEY_DUPLICATE(400, "workflow.definition.form_field_key_duplicate", "表单存在重复的字段标识【{0}】，请确保所有字段标识唯一后再发布"),
    DEFINITION_DRAFT_REVISION_REQUIRED(400, "workflow.definition.draft_revision_required", "发布流程必须携带草稿修订时间，请刷新页面后重试"),
    DEFINITION_DRAFT_CONFLICT(409, "workflow.definition.draft_conflict", "流程草稿已被其他成员更新，请刷新设计器核对最新内容后再保存或发布"),
    DEFINITION_START_NODE_MISSING(400, "workflow.definition.start_node_missing", "流程定义中未找到起始节点"),
    VERSION_NOT_FOUND(404, "workflow.version.not_found", "指定工作流发布版本不存在: definitionId={0}, version={1}"),
    VERSION_GRAPH_PARSE_FAILED(400, "workflow.version.graph_parse_failed", "工作流版本流程图解析失败"),
    VERSION_SNAPSHOT_NOT_FOUND(404, "workflow.version.snapshot_not_found", "流程发布版本快照不存在"),

    // 表单校验
    FORM_FIELD_REQUIRED(400, "workflow.form.field_required", "请填写「{0}」"),
    FORM_FIELD_MIN_VALUE(400, "workflow.form.field_min_value", "「{0}」不能小于 {1}"),
    FORM_FIELD_MAX_VALUE(400, "workflow.form.field_max_value", "「{0}」不能大于 {1}"),
    FORM_FIELD_MIN_LENGTH(400, "workflow.form.field_min_length", "「{0}」长度不能少于 {1} 个字符"),
    FORM_FIELD_MAX_LENGTH(400, "workflow.form.field_max_length", "「{0}」长度不能超过 {1} 个字符"),
    FORM_FIELD_PATTERN_INVALID(400, "workflow.form.field_pattern_invalid", "「{0}」格式不正确"),
    FORM_FIELD_NUMBER_INVALID(400, "workflow.form.field_number_invalid", "「{0}」必须为有效数字"),
    FORM_FIELD_INTEGER_REQUIRED(400, "workflow.form.field_integer_required", "「{0}」必须为整数"),
    FORM_FIELD_PRECISION_EXCEEDED(400, "workflow.form.field_precision_exceeded", "「{0}」最多允许 {1} 位小数"),
    FORM_FIELD_OPTION_INVALID(400, "workflow.form.field_option_invalid", "「{0}」包含无效选项，请重新选择"),
    FORM_FIELD_CONCURRENT_CONFLICT(409, "workflow.form.field_concurrent_conflict", "字段「{0}」已被其他审批人修改，请刷新详情核对最新内容后再提交"),
    FORM_FIELD_CUSTOM_ERROR(400, "workflow.form.field_custom_error", "{0}"),

    // 监听器
    LISTENER_BLOCKED(400, "workflow.listener.blocked", "业务监听器拦截：{0}"),
    LISTENER_BLOCKED_DEFAULT(400, "workflow.listener.blocked_default", "业务监听器拦截：业务校验未通过"),
    LISTENER_LOG_NOT_FOUND(404, "workflow.listener.log_not_found", "监听器执行日志不存在"),
    LISTENER_LOG_ALREADY_SUCCEEDED(409, "workflow.listener.log_already_succeeded", "该监听器日志已执行成功，无需重复重试"),
    LISTENER_PAYLOAD_PARSE_FAILED(400, "workflow.listener.payload_parse_failed", "原始事件载荷解析失败，无法重放：{0}"),
    LISTENER_RESULT_PAYLOAD_CORRUPTED(500, "workflow.listener.result_payload_corrupted", "已成功监听器日志（{0}）的响应载荷已损坏，无法安全恢复回写变量"),
    LISTENER_EXECUTION_OUTCOME_UNCERTAIN(409, "workflow.listener.execution_outcome_uncertain", "监听器事件（{0}）上次调用结果未确认落盘，已中止自动重调以防重复执行，请人工核实后处理"),
    LISTENER_RECONCILE_STATUS_NOT_ALLOWED(409, "workflow.listener.reconcile_status_not_allowed", "仅允许对结果未确认（IN_PROGRESS）的监听器日志进行人工核实对账，当前状态={0}"),
    LISTENER_RECONCILE_OUTCOME_UNSUPPORTED(400, "workflow.listener.reconcile_outcome_unsupported", "不支持的监听器对账核实结论：{0}，仅支持 SUCCESS 或 FAILED"),

    // 发布门禁与流程实例运行时
    BUNDLE_DEFINITION_MISMATCH(409, "workflow.release_gate.definition_mismatch", "生效发布包绑定的流程定义（{0}）与当前发起流程（{1}）不一致，拒绝绕过评测门禁发起"),
    BUNDLE_MISSING_WORKFLOW_VERSION(409, "workflow.release_gate.missing_workflow_version", "生效发布包缺少冻结的流程版本号，拒绝回退使用当前版本发起"),
    BUNDLE_MISSING_FROZEN_AGENT(409, "workflow.release_gate.missing_frozen_agent", "生效发布包缺少冻结的 agentAppId 或 agentAppVersionId，拒绝读取最新可变 Agent 版本发起"),
    BUNDLE_MISSING_MODEL_SNAPSHOT(409, "workflow.release_gate.missing_model_snapshot", "生效发布包缺少冻结的模型配置快照 modelSnapshotId，拒绝发起"),
    RELEASE_GATE_PILOT_CODE_REQUIRED(409, "workflow.release_gate.pilot_code_required", "受控试点流程缺少试点编码，禁止绕过发布门禁发起"),
    RELEASE_GATE_SERVICE_NOT_READY(503, "workflow.release_gate.service_not_ready", "发布门禁服务未就绪，受控试点流程按 fail-closed 拒绝发起"),
    RELEASE_GATE_BUNDLE_CONFLICT(409, "workflow.release_gate.bundle_conflict", "{0}"),
    RELEASE_GATE_BUNDLE_CONFLICT_DEFAULT(409, "workflow.release_gate.bundle_conflict_default", "当前试点生效发布包不完整或存在冲突，禁止发起流程"),
    RELEASE_GATE_RESPONSE_ABNORMAL(503, "workflow.release_gate.response_abnormal", "发布门禁查询返回异常，受控试点流程拒绝降级发起"),
    RELEASE_GATE_NO_ACTIVE_BUNDLE(409, "workflow.release_gate.no_active_bundle", "当前试点【{0}】尚未激活通过评测的生效发布包，禁止发起"),
    RELEASE_GATE_LOOKUP_FAILED(503, "workflow.release_gate.lookup_failed", "发布门禁服务查询失败，受控试点流程按 fail-closed 拒绝发起"),
    INSTANCE_CONCURRENT_IDEMPOTENT_CONFLICT(409, "workflow.instance.concurrent_idempotent_conflict", "并发幂等发起冲突，请重试查询流程实例"),
    INSTANCE_IDEMPOTENT_DIGEST_MISMATCH(409, "workflow.instance.idempotent_digest_mismatch", "同一幂等请求标识（requestId）已用于不同参数的流程申请，拒绝复用"),
    INSTANCE_START_VERSION_MISMATCH(409, "workflow.instance.start_version_mismatch", "当前流程已发布新版本（v{1}），您正在填写的表单基于旧版本（v{0}），请刷新表单确认后再提交"),
    INSTANCE_NOT_FOUND(404, "workflow.instance.not_found", "流程实例不存在"),
    INSTANCE_TERMINATE_FORBIDDEN(403, "workflow.instance.terminate_forbidden", "仅发起人或管理员可终止该流程实例"),
    INSTANCE_ALREADY_ENDED(400, "workflow.instance.already_ended", "当前流程实例已结束，无需终止"),
    INSTANCE_ACTIVE_CONTROLLED_ACTION_BLOCKS_TERMINATE(409, "workflow.instance.active_controlled_action_blocks_terminate", "当前流程存在执行中或已确认生效的外部受控动作，禁止直接终止，请先完成核对或人工对账"),
    INSTANCE_RETRY_ONLY_FAILED(400, "workflow.instance.retry_only_failed", "仅执行失败（FAILED）状态的流程实例支持重试"),
    INSTANCE_NO_RETRYABLE_NODE(400, "workflow.instance.no_retryable_node", "未找到可重试的失败节点记录"),
    INSTANCE_RETRY_BLOCKED_BY_INFLIGHT_ACTION(409, "workflow.instance.retry_blocked_by_inflight_action", "当前流程存在执行中或结果待核对的外部受控动作，禁止重试，请先完成核对或人工对账"),
    INSTANCE_RETRY_BLOCKED_BY_CONFIRMED_ACTION(409, "workflow.instance.retry_blocked_by_confirmed_action", "当前并行分支存在已确认生效的外部受控动作，禁止回退分叉节点重跑以防重复写入"),
    INSTANCE_VIEW_FORBIDDEN(403, "workflow.instance.view_forbidden", "无权查看该流程实例详情"),

    // 受控外部动作与对账
    CONTROLLED_ACTION_NOT_FOUND(404, "workflow.action.not_found", "受控动作不存在"),
    CONTROLLED_ACTION_RECORD_NOT_FOUND(404, "workflow.action.record_not_found", "受控动作记录不存在"),
    CONTROLLED_ACTION_ID_REQUIRED(400, "workflow.action.id_required", "受控动作 ID 不能为空"),
    CONTROLLED_ACTION_INVALID_STATUS(409, "workflow.action.invalid_status", "受控动作当前状态为 {0}，仅允许审批通过（APPROVED）或已认领（EXECUTING）后执行"),
    CONTROLLED_ACTION_ENDPOINT_UNBOUND(400, "workflow.action.endpoint_unbound", "受控动作未绑定目标写端点编码"),
    CONTROLLED_ACTION_PARAMS_TAMPERED(403, "workflow.action.params_tampered", "受控动作参数与审批快照不一致，已拒绝执行外部写入"),
    CONTROLLED_ACTION_STARTER_UNAUTHORIZED(403, "workflow.action.starter_unauthorized", "发起人已不具备该受控动作的执行权限，已拒绝执行外部写入"),
    CONTROLLED_ACTION_AGENT_UNAUTHORIZED(403, "workflow.action.agent_unauthorized", "当前 Agent 或流程契约未授权执行该受控写动作，已拒绝执行外部写入"),
    CONTROLLED_ACTION_BIZ_OBJECT_CHANGED(409, "workflow.action.biz_object_changed", "目标业务对象在审批后已发生变更，请重新发起审批后再执行"),
    CONTROLLED_ACTION_SIGNING_SECRET_MISSING(403, "workflow.action.signing_secret_missing", "受控动作执行凭据密钥未配置，已拒绝执行外部写入"),
    CONTROLLED_ACTION_INTEGRATION_FAILED(502, "workflow.action.integration_failed", "{0}"),
    CONTROLLED_ACTION_INTEGRATION_FAILED_DEFAULT(502, "workflow.action.integration_failed_default", "外部集成服务调用失败"),
    CONTROLLED_ACTION_PARAMS_SERIALIZE_FAILED(500, "workflow.action.params_serialize_failed", "受控动作参数序列化失败"),
    CONTROLLED_ACTION_TERMINAL_RECONCILE_FORBIDDEN(409, "workflow.action.terminal_reconcile_forbidden", "受控动作已处于终态（{0}），禁止重复对账覆写"),
    CONTROLLED_ACTION_RECONCILE_STATUS_NOT_ALLOWED(409, "workflow.action.reconcile_status_not_allowed", "仅允许对已进入外部执行链路（RESULT_UNKNOWN/ACCEPTED/EXECUTING）的动作进行人工对账，当前状态={0}"),
    CONTROLLED_ACTION_RECONCILE_ASSIGNEE_FORBIDDEN(403, "workflow.action.reconcile_assignee_forbidden", "仅指定对账人（{0}）或管理员有权裁决该受控动作"),
    CONTROLLED_ACTION_RECONCILE_RECEIPT_REQUIRED(400, "workflow.action.reconcile_receipt_required", "裁决为外部已生效时必须提供外部回执号"),
    CONTROLLED_ACTION_RECONCILE_DECISION_UNSUPPORTED(400, "workflow.action.reconcile_decision_unsupported", "不支持的对账裁决结论：{0}"),
    CONTROLLED_ACTION_WRITEBACK_RETRY_NOT_ALLOWED(409, "workflow.action.writeback_retry_not_allowed", "仅外部已确认生效且本地回写失败（WRITEBACK_FAILED）的受控动作支持补做本地回写，当前状态={0}，回写状态={1}"),

    // 审批任务处理
    TASK_ACTION_REQUIRED(400, "workflow.task.action_required", "审批动作不能为空"),
    TASK_TERMINATE_BY_APPROVER_FORBIDDEN(400, "workflow.task.terminate_by_approver_forbidden", "审批人无权中止流程，请使用驳回（退回至指定节点）操作"),
    TASK_ACTION_ONLY_APPROVE(400, "workflow.task.action_only_approve", "审批动作仅支持 APPROVE"),
    TASK_INSTANCE_NOT_WAITING_HUMAN(400, "workflow.task.instance_not_waiting_human", "对应流程实例当前不在待审批状态"),
    TASK_ALREADY_HANDLED_CONFLICT(409, "workflow.task.already_handled_conflict", "该任务已处理或已失效"),
    TASK_ALREADY_HANDLED(400, "workflow.task.already_handled", "该任务已处理或已失效"),
    TASK_TRANSFER_TARGET_REQUIRED(400, "workflow.task.transfer_target_required", "请选择转办接收人"),
    TASK_TRANSFER_TO_SELF_FORBIDDEN(400, "workflow.task.transfer_to_self_forbidden", "不能转办给当前处理人自己"),
    TASK_ADD_SIGN_TARGET_REQUIRED(400, "workflow.task.add_sign_target_required", "请选择被加签人"),
    TASK_TARGET_USER_NOT_FOUND(400, "workflow.task.target_user_not_found", "指定的接收人不存在或不可用，无法派发审批任务"),
    TASK_RETURN_COMMENT_REQUIRED(400, "workflow.task.return_comment_required", "驳回时请填写驳回意见"),
    TASK_RETURN_BLOCKED_BY_ACTIVE_ACTION(409, "workflow.task.return_blocked_by_active_action", "当前流程存在执行中或已确认生效的外部受控动作，禁止驳回退回，请先完成核对或人工对账"),
    TASK_NOT_FOUND(404, "workflow.task.not_found", "审批任务不存在"),
    TASK_EXPIRED(409, "workflow.task.expired", "该审批任务已超时失效，禁止继续办理"),
    TASK_NOT_ASSIGNED_APPROVER(403, "workflow.task.not_assigned_approver", "您不是该任务的指定审批人"),
    TASK_RETURN_FIXED_TARGET_UNCONFIGURED(400, "workflow.task.return_fixed_target_unconfigured", "当前节点配置了驳回到指定节点，但未指定目标节点"),
    TASK_RETURN_TARGET_IS_SELF(400, "workflow.task.return_target_is_self", "驳回目标节点不能是当前审批节点自身"),
    TASK_RETURN_FIXED_TARGET_NOT_UPSTREAM(400, "workflow.task.return_fixed_target_not_upstream", "配置的指定驳回节点必须是当前节点的上游节点"),
    TASK_RETURN_FIXED_TARGET_NOT_FOUND(400, "workflow.task.return_fixed_target_not_found", "配置的指定驳回节点在当前流程版本中不存在"),
    TASK_RETURN_TARGET_REQUIRED(400, "workflow.task.return_target_required", "请选择驳回退回的目标节点"),
    TASK_RETURN_TARGET_NOT_UPSTREAM(400, "workflow.task.return_target_not_upstream", "驳回目标只能是当前节点的上游节点"),
    TASK_RETURN_TARGET_NOT_FOUND(400, "workflow.task.return_target_not_found", "目标节点在当前流程版本中不存在"),
    TASK_RETURN_TARGET_NOT_ALLOWED(400, "workflow.task.return_target_not_allowed", "当前审批节点不允许驳回至该目标节点"),
    TASK_RETURN_PREVIOUS_NOT_FOUND(400, "workflow.task.return_previous_not_found", "未找到可驳回的上一级节点"),
    TASK_RESUBMIT_UNSUPPORTED_OPERATION(400, "workflow.task.resubmit_unsupported_operation", "当前为退回给发起人的重新提交任务，不支持转办、加签或再次驳回");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    WorkflowErrorCode(int code, String messageCode, String defaultMessage) {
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
