import { buildAuthHeaders, notifyUnauthorized, request } from './http'

export interface ChatSession {
  id: string
  title: string
  model_definition_id?: string
  is_pinned?: boolean
  pinned_at?: string | null
  prompt_tokens?: number
  completion_tokens?: number
  cached_tokens?: number
  updated_at: string
}

export interface ChatStreamPayload {
  sessionId?: string | null
  message: string
  modelId?: string | null
  enableWebSearch?: boolean
  knowledgeBaseIds?: string[]
  attachmentDocIds?: string[]
  mentionedSkills?: string[]
  promptKey?: string | null
}

export const chatApi = {
  listSessions: () => request<ChatSession[]>('/api/v1/sessions'),
  createSession: (title?: string, modelId?: string) =>
    request<{ id: string }>('/api/v1/sessions', { method: 'POST', body: JSON.stringify({ title, modelId }) }),
  updateSession: (sessionId: string, body: { title?: string; pinned?: boolean }) =>
    request<void>(`/api/v1/sessions/${sessionId}`, { method: 'PATCH', body: JSON.stringify(body) }),
  updateSessionModel: (sessionId: string, modelId: string) =>
    request<void>(`/api/v1/sessions/${sessionId}/model`, { method: 'PATCH', body: JSON.stringify({ modelId }) }),
  deleteSession: (id: string) => request<void>(`/api/v1/sessions/${id}`, { method: 'DELETE' }),
  listMessages: (sessionId: string) => request<any[]>(`/api/v1/sessions/${sessionId}/messages`),
  cancelRun: (runId: string) => request<void>(`/api/v1/chat/${runId}/cancel`, { method: 'POST' })
}

export async function streamChat(
  payload: ChatStreamPayload,
  onEvent: (event: string, data: any) => void,
  signal?: AbortSignal
) {
  const res = await fetch('/api/v1/chat/stream', {
    method: 'POST',
    headers: buildAuthHeaders({
      'Content-Type': 'application/json',
      Accept: 'text/event-stream'
    }),
    body: JSON.stringify(payload),
    signal
  })
  if (res.status === 401) {
    notifyUnauthorized()
    throw new Error('登录已过期，请重新登录')
  }
  if (!res.ok || !res.body) {
    throw new Error(`SSE stream failed: HTTP ${res.status}`)
  }
  const reader = res.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let currentEvent = 'message'

  while (true) {
    const { value, done } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    const lines = buffer.split('\n')
    buffer = lines.pop() || ''

    for (const rawLine of lines) {
      const line = rawLine.trimEnd()
      if (line === '') {
        currentEvent = 'message'
      } else if (line.startsWith('event:')) {
        currentEvent = line.slice(6).trim()
      } else if (line.startsWith('data:')) {
        const rawData = line.slice(5).trim()
        if (!rawData) continue
        try {
          onEvent(currentEvent, JSON.parse(rawData))
        } catch {
          onEvent(currentEvent, { raw: rawData })
        }
      }
    }
  }
}
