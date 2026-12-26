import type { RouteComponent } from 'vue-router'

export interface ViewComponentOption {
  label: string
  value: string
}

/**
 * 后端菜单 componentKey -> 前端异步懒加载页面组件映射表（单一数据源）。
 * 新增业务页面时只需在此登记，动态路由注册与菜单管理下拉选项将自动同步。
 */
export const VIEW_COMPONENT_MAP: Record<string, () => Promise<RouteComponent>> = {
  ChatView: () => import('@/views/agent/chat/Index.vue'),
  KbView: () => import('@/views/knowledge/base/Index.vue'),
  KbEvalView: () => import('@/views/knowledge/eval/Index.vue'),
  SkillsView: () => import('@/views/agent/skills/Index.vue'),
  ModelsView: () => import('@/views/model/provider/Index.vue'),
  AgentAppsView: () => import('@/views/agent/apps/Index.vue'),
  PromptsView: () => import('@/views/agent/prompts/Index.vue'),
  TokenQuotasView: () => import('@/views/agent/quotas/Index.vue'),
  AgentTracesView: () => import('@/views/agent/traces/Index.vue'),
  SystemUsersView: () => import('@/views/system/user/Index.vue'),
  SystemRolesView: () => import('@/views/system/role/Index.vue'),
  SystemMenusView: () => import('@/views/system/menu/Index.vue'),
  SystemOrgsView: () => import('@/views/system/org/Index.vue'),
  SystemFilesView: () => import('@/views/system/file/Index.vue'),
  SystemDictsView: () => import('@/views/system/dict/Index.vue'),
  IntegrationManageView: () => import('@/views/system/integration/Index.vue'),
  IntegrationLogsView: () => import('@/views/system/integration-logs/Index.vue'),
  AuditOverviewView: () => import('@/views/audit/overview/Index.vue'),
  AuditDataChangesView: () => import('@/views/audit/data-changes/Index.vue'),
  AuditAgentTracesView: () => import('@/views/audit/agent-traces/Index.vue'),
  AuditLoginLogsView: () => import('@/views/audit/login-logs/Index.vue'),
  JobListView: () => import('@/views/jobs/list/Index.vue'),
  JobLogsView: () => import('@/views/jobs/logs/Index.vue'),
  WorkflowDefinitionsView: () => import('@/views/workflow/definitions/Index.vue'),
  WorkflowStartView: () => import('@/views/workflow/start/Index.vue'),
  WorkflowTasksView: () => import('@/views/workflow/tasks/Index.vue'),
  WorkflowInstancesView: () => import('@/views/workflow/instances/Index.vue'),
  IframeView: () => import('@/views/common/iframe/Index.vue'),
  CustomDynamicView: () => import('@/views/common/dynamic/Index.vue')
}

/**
 * 菜单管理表单中可选的页面组件元数据列表。
 */
export const VIEW_COMPONENT_OPTIONS: ViewComponentOption[] = [
  { label: 'Layout（目录容器）', value: 'Layout' },
  { label: 'ChatView（对话工作台）', value: 'ChatView' },
  { label: 'KbView（知识库管理）', value: 'KbView' },
  { label: 'KbEvalView（检索评测与归因）', value: 'KbEvalView' },
  { label: 'SkillsView（技能中心）', value: 'SkillsView' },
  { label: 'ModelsView（模型管理）', value: 'ModelsView' },
  { label: 'AgentAppsView（Agent 应用管理）', value: 'AgentAppsView' },
  { label: 'PromptsView（Prompt 工坊）', value: 'PromptsView' },
  { label: 'TokenQuotasView（Token 配额管理）', value: 'TokenQuotasView' },
  { label: 'AgentTracesView（Agent 链路可观测）', value: 'AgentTracesView' },
  { label: 'SystemUsersView（用户管理）', value: 'SystemUsersView' },
  { label: 'SystemRolesView（角色授权）', value: 'SystemRolesView' },
  { label: 'SystemMenusView（菜单管理）', value: 'SystemMenusView' },
  { label: 'SystemOrgsView（组织机构）', value: 'SystemOrgsView' },
  { label: 'SystemFilesView（文件管理）', value: 'SystemFilesView' },
  { label: 'SystemDictsView（字典管理）', value: 'SystemDictsView' },
  { label: 'IntegrationManageView（外部接口管理）', value: 'IntegrationManageView' },
  { label: 'IntegrationLogsView（接口调用日志）', value: 'IntegrationLogsView' },
  { label: 'AuditOverviewView（审计概览）', value: 'AuditOverviewView' },
  { label: 'AuditDataChangesView（数据变更日志）', value: 'AuditDataChangesView' },
  { label: 'AuditAgentTracesView（Agent 审计轨迹）', value: 'AuditAgentTracesView' },
  { label: 'AuditLoginLogsView（登录日志）', value: 'AuditLoginLogsView' },
  { label: 'JobListView（定时任务列表）', value: 'JobListView' },
  { label: 'JobLogsView（定时任务执行日志）', value: 'JobLogsView' },
  { label: 'WorkflowDefinitionsView（流程设计）', value: 'WorkflowDefinitionsView' },
  { label: 'WorkflowStartView（发起流程）', value: 'WorkflowStartView' },
  { label: 'WorkflowTasksView（我的待办）', value: 'WorkflowTasksView' },
  { label: 'WorkflowInstancesView（流程监控）', value: 'WorkflowInstancesView' },
  { label: 'IframeView（外链内嵌页）', value: 'IframeView' },
  { label: 'CustomDynamicView（动态扩展页）', value: 'CustomDynamicView' }
]

/**
 * 根据后端下发的 componentKey 解析对应的懒加载页面组件；未注册标识统一回退至 CustomDynamicView。
 */
export function resolveViewComponent(componentKey?: string): () => Promise<RouteComponent> {
  if (componentKey && VIEW_COMPONENT_MAP[componentKey]) {
    return VIEW_COMPONENT_MAP[componentKey]
  }
  return VIEW_COMPONENT_MAP.CustomDynamicView
}
