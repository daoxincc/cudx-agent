import { request } from '../utils/http'

export interface PromptTemplateItem {
  id: string
  code: string
  name: string
  category: string
  description: string
  publishedVersionId?: string | null
  publishedVersionNo?: number | null
  publishedVariables?: string[]
  publishedModelParams?: Record<string, any>
  versionCount: number
  status: string
  createdBy: string
  createdAt: string
  updatedAt: string
}

export interface PromptVersionItem {
  id: string
  templateId: string
  versionNo: number
  systemPrompt: string
  userPromptTemplate: string
  variablesSchema: string[]
  modelParams: Record<string, any>
  changeLog: string
  isPublished: boolean
  publishedAt?: string | null
  createdBy: string
  createdAt: string
}

export const promptApi = {
  listTemplates: (keyword?: string) => {
    const qs = keyword ? `?keyword=${encodeURIComponent(keyword)}` : ''
    return request<PromptTemplateItem[]>(`/api/v1/prompts${qs}`)
  },
  createTemplate: (body: { code: string; name: string; category?: string; description?: string }) =>
    request<{ id: string }>('/api/v1/prompts', { method: 'POST', body: JSON.stringify(body) }),
  updateTemplate: (id: string, body: { code: string; name: string; category?: string; description?: string }) =>
    request<void>(`/api/v1/prompts/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteTemplate: (id: string) => request<void>(`/api/v1/prompts/${id}`, { method: 'DELETE' }),
  listVersions: (id: string) => request<PromptVersionItem[]>(`/api/v1/prompts/${id}/versions`),
  createVersion: (
    id: string,
    body: {
      systemPrompt: string
      userPromptTemplate?: string
      modelParams?: Record<string, any>
      changeLog?: string
      publishImmediately?: boolean
    }
  ) => request<{ id: string }>(`/api/v1/prompts/${id}/versions`, { method: 'POST', body: JSON.stringify(body) }),
  publishVersion: (templateId: string, versionId: string) =>
    request<void>(`/api/v1/prompts/${templateId}/versions/${versionId}/publish`, { method: 'POST' }),
  preview: (body: { systemPrompt: string; userPromptTemplate: string; variables: Record<string, string> }) =>
    request<{ variables: string[]; renderedSystemPrompt: string; renderedUserPrompt: string }>('/api/v1/prompts/preview', {
      method: 'POST',
      body: JSON.stringify(body)
    })
}
