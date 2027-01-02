export default {
  cc: {
    targetsLabel: '抄送对象（人员 / 角色 / 组织 / 发起人 / 表单人员可并列）',
    selectorTitle: '选择抄送对象（人员 / 角色 / 组织 / 发起人 / 表单人员）',
    selectorPlaceholder: '点击选择抄送人、角色、组织、发起人相关或表单人员'
  },
  parallel: {
    modeLabel: '网关模式',
    fork: '并行分叉（Fork）',
    join: '并行汇聚（Join）',
    joinStrategyLabel: '汇聚等待策略',
    joinAll: '全部上游分支到达后继续',
    joinAny: '任一上游分支到达即继续'
  },
  http: {
    methodLabel: '请求方法',
    urlLabel: '请求 URL（支持变量模板）',
    timeoutLabel: '超时时间（秒）',
    headersLabel: '请求头 JSON（选填）',
    bodyLabel: '请求体 JSON 模板'
  },
  approval: {
    modeLabel: '审批方式',
    passRatioLabel: '会签通过比例（%，默认 100 全票通过）',
    assigneesLabel: '审批对象（人员 / 角色 / 组织 / 发起人 / 表单人员可并列）',
    assigneesTitle: '选择审批对象（人员 / 角色 / 组织 / 发起人 / 表单人员）',
    assigneesPlaceholder: '点击选择审批人、角色、组织、发起人相关或表单人员',
    rejectStrategyLabel: '驳回策略',
    rejectTargetLabel: '指定驳回目标节点（仅限上游节点）',
    rejectTargetPlaceholder: '请选择上游驳回目标节点',
    rejectSelectableLabel: '允许驳回范围（仅限上游节点，留空表示不限）',
    rejectSelectablePlaceholder: '不限（默认允许驳回至全部已走过的上游节点）',
    noUpstreamNodes: '请先在画布中连接上游节点',
    timeoutHoursLabel: '超时时长（小时，0 表示不限）',
    timeoutActionLabel: '超时自动动作',
    timeoutRemind: '发送催办站内信',
    timeoutAutoApprove: '超时自动通过',
    timeoutAutoReject: '超时自动驳回'
  },
  ai: {
    fieldExprExample: "{'{{start.字段}}'}",
    queryTemplateLabel: '检索查询模板（支持 {expr}）',
    topKLabel: '召回条数（Top-K）',
    enableRerankLabel: '启用精排（Rerank）',
    skillNameLabel: '技能名称（技能中心已上线技能编码）',
    skillNamePlaceholder: '如 contract-audit',
    chatModelOptionalLabel: '对话模型（留空使用默认模型）',
    chatModelPlatformDefaultLabel: '对话模型（留空使用平台默认模型）',
    chatModelPlatformPlaceholder: '平台默认对话模型',
    inputTemplateLabel: '输入参数模板（支持 {expr}）',
    publishedAgentAppLabel: '已发布 Agent 应用',
    publishedAgentAppPlaceholder: '选择已发布的业务 Agent 应用',
    chatModelOverrideLabel: '对话模型覆盖（留空继承应用默认模型）',
    chatModelInheritPlaceholder: '继承 Agent 应用绑定模型',
    taskInputTemplateLabel: '任务输入模板（支持 {expr}）',
    enableToolsLabel: '启用应用绑定的知识库与业务接口工具',
    outputJsonLabel: '结构化 JSON 输出（自动解析字段供下游分支判断）',
    promptSourceLabel: '提示词来源',
    promptSourceTemplate: '引用 Prompt 工坊',
    promptSourceCustom: '自定义手写',
    promptTemplateLabel: 'Prompt 模板（跟随线上发布版本）',
    promptTemplatePlaceholder: '选择 Prompt 工坊已发布模板',
    promptVarLabel: '模板变量 {varExpr}（支持 {expr}）',
    promptVarPlaceholder: '如 {expr}',
    extraUserPromptLabel: '补充用户输入（可选，支持 {expr}）',
    extraUserPromptPlaceholder: '若模板未定义用户提示词模板，将使用此处内容',
    systemPromptLabel: 'System Prompt（角色设定）',
    userPromptLabel: 'User Prompt（支持 {expr} 引用）'
  },
  condition: {
    header: '分支规则列表',
    addBranch: '添加分支',
    branchNamePlaceholder: '分支名称',
    expressionPlaceholder: '变量路径，如 start.amount 或 ai_1.riskLevel',
    valuePlaceholder: '期望值',
    defaultTip: '未命中上述任何条件时自动走此默认分支',
    operators: {
      EQ: '等于',
      NE: '不等于',
      GT: '大于',
      GTE: '大于等于',
      LT: '小于',
      LTE: '小于等于',
      CONTAINS: '包含',
      EMPTY: '为空',
      NOT_EMPTY: '非空'
    }
  },
  fieldPerm: {
    selectNodeTip: '请先在画布中选中「开始」或「人工审批」节点',
    unsupportedNodeTip: '仅「开始」与「人工审批」节点支持配置字段显隐与编辑权限',
    noFieldsTip: '尚未配置任何表单字段',
    goFormDesign: '前往表单设计',
    currentNodePrefix: '当前节点：',
    defaultPermHint: '（未显式配置的字段默认{perm}）',
    defaultEditable: '可修改',
    defaultReadonly: '只读',
    batchSet: '批量设置：',
    allEdit: '全可改',
    allReadonly: '全只读',
    allHidden: '全隐藏',
    options: {
      EDIT: '可修改',
      REQUIRED: '必填',
      READONLY: '只读',
      HIDDEN: '隐藏'
    }
  }
} as const
