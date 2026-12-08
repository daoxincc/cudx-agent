export interface ApiResponse<T> {
  code: number
  message: string
  data: T
}

export interface ModelDefinition {
  id: string
  provider_id: string
  provider_name: string
  provider_type: 'OPENAI_COMPATIBLE' | 'OLLAMA'
  base_url: string
  model_name: string
  display_name: string
  model_type: string
  is_default: boolean
  enabled: boolean
}

export interface ModelProvider {
  id: string
  name: string
  provider_type: 'OPENAI_COMPATIBLE' | 'OLLAMA'
  base_url: string
  api_key_masked: string
  health_status: string
}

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

export interface KnowledgeBase {
  id: string
  name: string
  description: string
  chunk_size: number
  chunk_overlap: number
  doc_count: number
  total_chunks: number
  created_at: string
}

export interface DocumentFile {
  id: string
  kb_id?: string
  file_name: string
  file_type: string
  file_size: number
  parse_status: string
  chunk_count: number
  error_message?: string
  created_at: string
}

export interface CitationItem {
  id: string
  sourceType: 'DOC' | 'WEB'
  title: string
  urlOrFileName: string
  snippet: string
  score: number
}

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    headers: { 'Content-Type': 'application/json', ...(init?.headers || {}) },
    ...init
  })
  const json = (await res.json()) as ApiResponse<T>
  if (!res.ok || json.code !== 0) {
    throw new Error(json.message || `HTTP ${res.status}`)
  }
  return json.data
}

export const api = {
  listProviders: () => request<ModelProvider[]>('/api/v1/models/providers'),
  createProvider: (body: { name: string; providerType: string; baseUrl: string; apiKey: string }) =>
    request<{ id: string }>('/api/v1/models/providers', { method: 'POST', body: JSON.stringify(body) }),
  deleteProvider: (id: string) => request<void>(`/api/v1/models/providers/${id}`, { method: 'DELETE' }),
  syncOllama: (id: string) => request<string[]>(`/api/v1/models/providers/${id}/sync-ollama`, { method: 'POST' }),

  listModels: () => request<ModelDefinition[]>('/api/v1/models/definitions'),
  createModel: (body: {
    providerId: string
    modelName: string
    displayName: string
    modelType: string
    supportsToolCalling: boolean
    supportsThinking: boolean
    isDefault: boolean
  }) => request<{ id: string }>('/api/v1/models/definitions', { method: 'POST', body: JSON.stringify(body) }),

  listSessions: () => request<ChatSession[]>('/api/v1/sessions'),
  createSession: (title?: string, modelId?: string) =>
    request<{ id: string }>('/api/v1/sessions', { method: 'POST', body: JSON.stringify({ title, modelId }) }),
  updateSession: (sessionId: string, body: { title?: string; pinned?: boolean }) =>
    request<void>(`/api/v1/sessions/${sessionId}`, { method: 'PATCH', body: JSON.stringify(body) }),
  updateSessionModel: (sessionId: string, modelId: string) =>
    request<void>(`/api/v1/sessions/${sessionId}/model`, { method: 'PATCH', body: JSON.stringify({ modelId }) }),
  deleteSession: (id: string) => request<void>(`/api/v1/sessions/${id}`, { method: 'DELETE' }),
  listMessages: (sessionId: string) => request<any[]>(`/api/v1/sessions/${sessionId}/messages`),
  cancelRun: (runId: string) => request<void>(`/api/v1/chat/${runId}/cancel`, { method: 'POST' }),

  listKbs: () => request<KnowledgeBase[]>('/api/v1/kb'),
  createKb: (body: { name: string; description?: string; chunkSize?: number; chunkOverlap?: number }) =>
    request<{ id: string }>('/api/v1/kb', { method: 'POST', body: JSON.stringify(body) }),
  deleteKb: (id: string) => request<void>(`/api/v1/kb/${id}`, { method: 'DELETE' }),
  listKbDocs: (kbId: string) => request<DocumentFile[]>(`/api/v1/kb/${kbId}/docs`),
  deleteDoc: (docId: string) => request<void>(`/api/v1/docs/${docId}`, { method: 'DELETE' }),
  uploadDoc: async (file: File, kbId?: string | null, sessionId?: string | null) => {
    const form = new FormData()
    form.append('file', file)
    const params = new URLSearchParams()
    if (kbId) params.set('kbId', kbId)
    if (sessionId) params.set('sessionId', sessionId)
    const qs = params.toString() ? `?${params.toString()}` : ''
    const res = await fetch(`/api/v1/docs/upload${qs}`, { method: 'POST', body: form })
    const json = (await res.json()) as ApiResponse<{ id: string; fileName: string; chunkCount: number; parseStatus: string }>
    if (!res.ok || json.code !== 0) {
      throw new Error(json.message || `Upload failed: HTTP ${res.status}`)
    }
    return json.data
  },
  searchDocs: (query: string, kbIds?: string[]) =>
    request<CitationItem[]>('/api/v1/search/docs', { method: 'POST', body: JSON.stringify({ query, kbIds, topK: 5 }) })
}

export async function streamChat(
  payload: {
    sessionId?: string | null
    message: string
    modelId?: string | null
    enableWebSearch?: boolean
    knowledgeBaseIds?: string[]
    attachmentDocIds?: string[]
  },
  onEvent: (event: string, data: any) => void,
  signal?: AbortSignal
) {
  const res = await fetch('/api/v1/chat/stream', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify(payload),
    signal
  })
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
