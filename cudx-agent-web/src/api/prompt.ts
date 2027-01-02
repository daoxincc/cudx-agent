import { request } from '@/utils/http'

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
  /** 查询 Prompt 模板列表 */
  listTemplates: (keyword?: string) => {
    const qs = keyword ? `?keyword=${encodeURIComponent(keyword)}` : ''
    return request<PromptTemplateItem[]>(`/api/v1/prompts${qs}`)
  },
  /** 新建 Prompt 模板 */
  createTemplate: (body: { code: string; name: string; category?: string; description?: string }) =>
    request<{ id: string }>('/api/v1/prompts', { method: 'POST', body: JSON.stringify(body) }),
  /** 编辑 Prompt 模板基础信息 */
  updateTemplate: (id: string, body: { code: string; name: string; category?: string; description?: string }) =>
    request<void>(`/api/v1/prompts/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  /** 删除 Prompt 模板及其全部版本 */
  deleteTemplate: (id: string) => request<void>(`/api/v1/prompts/${id}`, { method: 'DELETE' }),
  /** 查询指定模板的全部历史版本 */
  listVersions: (id: string) => request<PromptVersionItem[]>(`/api/v1/prompts/${id}/versions`),
  /** 新建不可变版本（可选立即发布） */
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
  /** 发布或回滚到指定版本 */
  publishVersion: (templateId: string, versionId: string) =>
    request<void>(`/api/v1/prompts/${templateId}/versions/${versionId}/publish`, { method: 'POST' }),
  /** 在线变量渲染预览 */
  preview: (body: { systemPrompt: string; userPromptTemplate: string; variables: Record<string, string> }) =>
    request<{ variables: string[]; renderedSystemPrompt: string; renderedUserPrompt: string }>('/api/v1/prompts/preview', {
      method: 'POST',
      body: JSON.stringify(body)
    })
}
