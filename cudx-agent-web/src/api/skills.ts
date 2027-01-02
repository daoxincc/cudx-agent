import { request } from '@/utils/http'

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
  /** 查询当前用户角色已获授权可用的技能列表（技能中心与 AI 对话工作台共用） */
  listAuthorizedSkills: () => request<SkillSummary[]>('/api/v1/ai-registry/skills'),
  /** 管理端：查询全量已上线技能目录（用于给各角色赋权） */
  listAdminAllSkills: () => request<SkillSummary[]>('/api/v1/ai-registry/admin/skills'),
  /** 查看指定技能的详情（仅允许查看已获授权的技能，或具备技能赋权管理权限时预览） */
  getSkillDetail: (name: string) => request<SkillDetail>(`/api/v1/ai-registry/skills/${encodeURIComponent(name)}`)
}
