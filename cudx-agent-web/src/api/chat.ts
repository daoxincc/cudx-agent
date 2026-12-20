import { ApiError, buildAuthHeaders, executeFetch, handleApiError, request, throwHttpError } from '../utils/http'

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
  agentAppId?: string | null
  message: string
  modelId?: string | null
  enableWebSearch?: boolean
  knowledgeBaseIds?: string[]
  attachmentDocIds?: string[]
  mentionedSkills?: string[]
  promptKey?: string | null
  promptVariables?: Record<string, any>
}

export const chatApi = {
  listSessions: () => request<ChatSession[]>('/api/v1/sessions'),
  createSession: (title?: string, modelId?: string, agentAppId?: string) =>
    request<{ id: string }>('/api/v1/sessions', { method: 'POST', body: JSON.stringify({ title, modelId, agentAppId }) }),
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
  const url = '/api/v1/chat/stream'
  const res = await executeFetch(url, {
    method: 'POST',
    timeoutMs: 0,
    headers: buildAuthHeaders({
      'Content-Type': 'application/json',
      Accept: 'text/event-stream'
    }),
    body: JSON.stringify(payload),
    signal,
    errorMessage: '对话流连接失败，请稍后重试'
  })
  if (!res.ok) {
    await throwHttpError(res, url, { errorMessage: '对话流请求失败，请稍后重试' })
  }
  if (!res.body) {
    throw handleApiError(new ApiError('响应流为空，请稍后重试', res.status, res.status, 'SERVER', undefined, url))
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
