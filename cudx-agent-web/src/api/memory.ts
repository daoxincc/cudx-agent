import { request } from '@/utils/http'

export interface LongTermMemoryItem {
  id: string
  category: 'PROFILE' | 'FACT' | 'EPISODIC' | string
  content: string
  importance: number
  agentId: string
  accessCount: number
  lastAccessedAt?: string | null
  createdAt: string
  updatedAt: string
}

export const memoryApi = {
  /** 查询当前登录用户的长期记忆列表 */
  listMyMemories: (category?: string, keyword?: string) => {
    const params = new URLSearchParams()
    if (category) params.set('category', category)
    if (keyword) params.set('keyword', keyword)
    const qs = params.toString()
    return request<LongTermMemoryItem[]>(`/api/v1/memories${qs ? '?' + qs : ''}`)
  },
  /** 手动新增长期记忆 */
  createMemory: (body: { category: string; content: string; importance?: number; agentId?: string }) =>
    request<{ id: string }>('/api/v1/memories', { method: 'POST', body: JSON.stringify(body) }),
  /** 编辑指定长期记忆 */
  updateMemory: (id: string, body: { category: string; content: string; importance?: number }) =>
    request<void>(`/api/v1/memories/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  /** 删除指定长期记忆 */
  deleteMemory: (id: string) => request<void>(`/api/v1/memories/${id}`, { method: 'DELETE' })
}
