export default {
  cc: {
    targetsLabel: 'CC Recipients (Users / Roles / Orgs / Starter / Form Users)',
    selectorTitle: 'Select CC Recipients (Users / Roles / Orgs / Starter / Form Users)',
    selectorPlaceholder: 'Select CC users, roles, orgs, starter, or form user fields'
  },
  parallel: {
    modeLabel: 'Gateway Mode',
    fork: 'Parallel Fork',
    join: 'Parallel Join',
    joinStrategyLabel: 'Join Strategy',
    joinAll: 'Wait for all upstream branches',
    joinAny: 'Continue on first arriving branch'
  },
  http: {
    methodLabel: 'HTTP Method',
    urlLabel: 'Request URL (supports variable templates)',
    timeoutLabel: 'Timeout (seconds)',
    headersLabel: 'Headers JSON (optional)',
    bodyLabel: 'Body JSON Template'
  },
  approval: {
    modeLabel: 'Approval Mode',
    passRatioLabel: 'Pass Ratio (%, default 100 for unanimous)',
    assigneesLabel: 'Approvers (Users / Roles / Orgs / Starter / Form Users)',
    assigneesTitle: 'Select Approvers (Users / Roles / Orgs / Starter / Form Users)',
    assigneesPlaceholder: 'Select approvers, roles, orgs, starter, or form user fields',
    rejectStrategyLabel: 'Return Strategy',
    rejectTargetLabel: 'Target Return Node (upstream only)',
    rejectTargetPlaceholder: 'Select an upstream target node',
    rejectSelectableLabel: 'Allowed Return Range (upstream only; empty = unlimited)',
    rejectSelectablePlaceholder: 'Unlimited (all visited upstream nodes allowed)',
    noUpstreamNodes: 'Please connect upstream nodes on the canvas first',
    timeoutHoursLabel: 'Timeout (hours, 0 = no limit)',
    timeoutActionLabel: 'Timeout Action',
    timeoutRemind: 'Send reminder notification',
    timeoutAutoApprove: 'Auto-approve on timeout',
    timeoutAutoReject: 'Auto-reject on timeout'
  },
  ai: {
    fieldExprExample: "{'{{start.field}}'}",
    queryTemplateLabel: 'Query Template (supports {expr})',
    topKLabel: 'Top-K Results',
    enableRerankLabel: 'Enable Rerank',
    skillNameLabel: 'Skill Code (published in Skill Center)',
    skillNamePlaceholder: 'e.g. contract-audit',
    chatModelOptionalLabel: 'Chat Model (leave empty for default)',
    chatModelPlatformDefaultLabel: 'Chat Model (leave empty for platform default)',
    chatModelPlatformPlaceholder: 'Platform default chat model',
    inputTemplateLabel: 'Input Template (supports {expr})',
    publishedAgentAppLabel: 'Published Agent App',
    publishedAgentAppPlaceholder: 'Select a published Agent app',
    chatModelOverrideLabel: 'Model Override (leave empty to inherit app model)',
    chatModelInheritPlaceholder: 'Inherit Agent app model',
    taskInputTemplateLabel: 'Task Input Template (supports {expr})',
    enableToolsLabel: 'Enable app knowledge bases & business tools',
    outputJsonLabel: 'Structured JSON Output (auto-parse fields for downstream branches)',
    promptSourceLabel: 'Prompt Source',
    promptSourceTemplate: 'Prompt Studio',
    promptSourceCustom: 'Custom Prompt',
    promptTemplateLabel: 'Prompt Template (follows published version)',
    promptTemplatePlaceholder: 'Select a published Prompt Studio template',
    promptVarLabel: 'Template Variable {varExpr} (supports {expr})',
    promptVarPlaceholder: 'e.g. {expr}',
    extraUserPromptLabel: 'Additional User Input (optional, supports {expr})',
    extraUserPromptPlaceholder: 'Used when the template has no user prompt defined',
    systemPromptLabel: 'System Prompt (Role)',
    userPromptLabel: 'User Prompt (supports {expr})'
  },
  condition: {
    header: 'Branch Rules',
    addBranch: 'Add Branch',
    branchNamePlaceholder: 'Branch name',
    expressionPlaceholder: 'Variable path, e.g. start.amount or ai_1.riskLevel',
    valuePlaceholder: 'Expected value',
    defaultTip: 'Automatically taken when no condition above matches',
    operators: {
      EQ: 'Equals',
      NE: 'Not Equals',
      GT: 'Greater Than',
      GTE: 'Greater or Equal',
      LT: 'Less Than',
      LTE: 'Less or Equal',
      CONTAINS: 'Contains',
      EMPTY: 'Empty',
      NOT_EMPTY: 'Not Empty'
    }
  },
  fieldPerm: {
    selectNodeTip: 'Please select a "Start" or "Approval" node on the canvas first',
    unsupportedNodeTip: 'Field visibility and edit permissions are only available for "Start" and "Approval" nodes',
    noFieldsTip: 'No form fields configured yet',
    goFormDesign: 'Go to Form Designer',
    currentNodePrefix: 'Current Node: ',
    defaultPermHint: ' (unconfigured fields default to {perm})',
    defaultEditable: 'Editable',
    defaultReadonly: 'Read-only',
    batchSet: 'Batch Set:',
    allEdit: 'All Editable',
    allReadonly: 'All Read-only',
    allHidden: 'All Hidden',
    options: {
      EDIT: 'Editable',
      REQUIRED: 'Required',
      READONLY: 'Read-only',
      HIDDEN: 'Hidden'
    }
  }
} as const
