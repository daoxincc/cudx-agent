import { request } from '../utils/http'

export interface SkillSummary {
  name: string
  description: string
  updateTime?: number | null
}

export interface SkillDetail {
  name: string
  skillMdContent: string
  resourceFiles: string[]
}

export const skillsApi = {
  listAuthorizedSkills: () => request<SkillSummary[]>('/api/v1/ai-registry/skills'),
  listAdminAllSkills: () => request<SkillSummary[]>('/api/v1/ai-registry/admin/skills'),
  getSkillDetail: (name: string) => request<SkillDetail>(`/api/v1/ai-registry/skills/${encodeURIComponent(name)}`),
  listPrompts: () => request<any[]>('/api/v1/ai-registry/prompts'),
  listMcpServers: () => request<any[]>('/api/v1/ai-registry/mcp')
}
