import { request } from '@/utils/http'

export interface AgentAppItem {
  id: string
  appCode: string
  name: string
  icon: string
  description: string
  mode: 'REACT' | 'GRAPH' | 'MULTI_AGENT' | string
  visibility: 'PRIVATE' | 'ORG' | 'TENANT' | string
  status: string
  publishedVersionId?: string | null
  publishedVersionNo?: number | null
  publishedAt?: string | null
  createdBy: string
  createdAt: string
  updatedAt: string
  // 工作台扩展字段
  openingStatement?: string
  suggestedQuestions?: string[]
  modelDefinitionId?: string | null
  kbIds?: string[]
  skillNames?: string[]
  toolCodes?: string[]
  mcpServerIds?: string[]
  webSearchEnabled?: boolean
  memoryEnabled?: boolean
}

export interface AgentAppVersion {
  id: string
  appId: string
  versionNo: number
  isDraft: boolean
  modelDefinitionId?: string | null
  promptVersionId?: string | null
  systemPromptOverride: string
  kbIds: string[]
  skillNames: string[]
  toolCodes?: string[]
  mcpServerIds?: string[]
  memoryEnabled: boolean
  webSearchEnabled: boolean
  temperature?: number | null
  topP?: number | null
  contextMaxMessages?: number | null
  contextMaxChars?: number | null
  openingStatement: string
  suggestedQuestions: string[]
  publishedAt?: string | null
  updatedAt?: string
}

export interface AgentAppDetail extends AgentAppItem {
  draft: AgentAppVersion
  versions: AgentAppVersion[]
  grantedRoles: string[]
}

export const agentAppApi = {
  listApps: (keyword?: string) => {
    const qs = keyword ? `?keyword=${encodeURIComponent(keyword)}` : ''
    return request<AgentAppItem[]>(`/api/v1/agents${qs}`)
  },
  listWorkspaceApps: () => request<AgentAppItem[]>('/api/v1/agents/workspace'),
  getDetail: (id: string) => request<AgentAppDetail>(`/api/v1/agents/${id}`),
  createApp: (body: {
    appCode: string
    name: string
    icon?: string
    description?: string
    mode?: string
    visibility?: string
  }) => request<{ id: string }>('/api/v1/agents', { method: 'POST', body: JSON.stringify(body) }),
  updateApp: (
    id: string,
    body: {
      appCode: string
      name: string
      icon?: string
      description?: string
      mode?: string
      visibility?: string
      status?: string
    }
  ) => request<void>(`/api/v1/agents/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  saveDraft: (
    id: string,
    body: {
      modelDefinitionId?: string | null
      promptVersionId?: string | null
      systemPromptOverride: string
      kbIds: string[]
      skillNames: string[]
      toolCodes?: string[]
      mcpServerIds?: string[]
      memoryEnabled: boolean
      webSearchEnabled: boolean
      temperature?: number | null
      topP?: number | null
      contextMaxMessages?: number | null
      contextMaxChars?: number | null
      openingStatement: string
      suggestedQuestions: string[]
    }
  ) => request<void>(`/api/v1/agents/${id}/draft`, { method: 'PUT', body: JSON.stringify(body) }),
  publishApp: (id: string) =>
    request<{ versionId: string; versionNo: number }>(`/api/v1/agents/${id}/publish`, { method: 'POST' }),
  deleteApp: (id: string) => request<void>(`/api/v1/agents/${id}`, { method: 'DELETE' }),
  updateAssetGrants: (assetType: string, assetId: string, roleCodes: string[]) =>
    request<void>(`/api/v1/grants/${assetType}/${assetId}`, {
      method: 'PUT',
      body: JSON.stringify({ roleCodes })
    })
}
