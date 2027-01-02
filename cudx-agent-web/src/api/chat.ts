import { i18n } from '@/locales'
import { ApiError, buildAuthHeaders, executeFetch, handleApiError, request, throwHttpError } from '@/utils/http'

export interface ChatSession {
  id: string
  title: string
  agent_app_id?: string | null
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
  /** 获取会话列表 */
  listSessions: () => request<ChatSession[]>('/api/v1/sessions'),
  /** 创建新会话 */
  createSession: (title?: string, modelId?: string, agentAppId?: string) =>
    request<{ id: string }>('/api/v1/sessions', { method: 'POST', body: JSON.stringify({ title, modelId, agentAppId }) }),
  /** 更新指定会话属性（支持重命名与置顶/取消置顶） */
  updateSession: (sessionId: string, body: { title?: string; pinned?: boolean }) =>
    request<void>(`/api/v1/sessions/${sessionId}`, { method: 'PATCH', body: JSON.stringify(body) }),
  /** 更新指定会话绑定的模型 */
  updateSessionModel: (sessionId: string, modelId: string) =>
    request<void>(`/api/v1/sessions/${sessionId}/model`, { method: 'PATCH', body: JSON.stringify({ modelId }) }),
  /** 更新指定会话绑定的 Agent 应用（agentAppId 为 null 表示切回通用助手） */
  updateSessionAgent: (sessionId: string, agentAppId: string | null) =>
    request<void>(`/api/v1/sessions/${sessionId}/agent`, { method: 'PATCH', body: JSON.stringify({ agentAppId }) }),
  /** 删除指定会话 */
  deleteSession: (id: string) => request<void>(`/api/v1/sessions/${id}`, { method: 'DELETE' }),
  /** 获取指定会话的历史消息 */
  listMessages: (sessionId: string) => request<any[]>(`/api/v1/sessions/${sessionId}/messages`),
  /** 主动中止指定 runId 对应的流式生成任务（强校验任务归属，禁止跨用户中止） */
  cancelRun: (runId: string) => request<void>(`/api/v1/chat/${runId}/cancel`, { method: 'POST' }),
  /** 对指定高危工具调用提交批准或拒绝决策，并实时唤醒挂起的 Agent 执行任务 */
  submitToolApprovalDecision: (approvalId: string, approved: boolean, reason?: string) =>
    request<void>(`/api/v1/chat/tool-approvals/${encodeURIComponent(approvalId)}/decision`, {
      method: 'POST',
      body: JSON.stringify({ approved, reason })
    })
}

const MAX_SSE_RECONNECT_ATTEMPTS = 3

/** 读取单个 SSE 响应流，持续追踪事件序号与 runId，返回是否已收到终态事件。 */
async function consumeSseResponse(
  res: Response,
  state: { runId: string; lastEventId: number; reachedTerminal: boolean },
  onEvent: (event: string, data: any) => void
) {
  if (!res.body) {
    throw new ApiError('响应流为空，请稍后重试', res.status, res.status, 'SERVER')
  }
  const reader = res.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let currentEvent = 'message'
  let pendingId = state.lastEventId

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
        pendingId = state.lastEventId
      } else if (line.startsWith(':')) {
        // 服务端心跳注释帧，忽略即可
      } else if (line.startsWith('id:')) {
        const parsedId = Number(line.slice(3).trim())
        if (Number.isSafeInteger(parsedId) && parsedId > state.lastEventId) {
          pendingId = parsedId
        }
      } else if (line.startsWith('event:')) {
        currentEvent = line.slice(6).trim()
      } else if (line.startsWith('data:')) {
        const rawData = line.slice(5).trim()
        if (!rawData) continue
        let parsed: any
        try {
          parsed = JSON.parse(rawData)
        } catch {
          parsed = { raw: rawData }
        }
        if (currentEvent === 'ack' && parsed?.runId) {
          state.runId = String(parsed.runId)
        }
        if (
          currentEvent === 'done' ||
          currentEvent === 'cancelled' ||
          currentEvent === 'error' ||
          currentEvent === 'resync_required'
        ) {
          state.reachedTerminal = true
        }
        onEvent(currentEvent, parsed)
        // 断线可能发生在编号与数据之间，只确认已经交付的事件。
        state.lastEventId = pendingId
      }
    }
  }
}

/** 未收到终态就断开且无法继续续传时，向调用方报告连接异常。 */
function interruptedStreamError(url: string) {
  // 网络连接异常，请检查网络或服务状态
  return new ApiError(i18n.global.t('common.httpError.network'), 0, 0, 'NETWORK', undefined, url)
}

/** 发起 SSE 流式对话，并在异常断线时按 runId 与 Last-Event-ID 自动重连续传 */
export async function streamChat(
  payload: ChatStreamPayload,
  onEvent: (event: string, data: any) => void,
  signal?: AbortSignal
) {
  const url = '/api/v1/chat/stream'
  const state = { runId: '', lastEventId: 0, reachedTerminal: false }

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

  let streamErr: unknown = null
  try {
    await consumeSseResponse(res, state, onEvent)
  } catch (err) {
    streamErr = err
  }

  // 无论读取抛错还是未收到终态事件即遭遇正常 EOF（如慢客户端被服务端断开），只要未主动中止且已有 runId，均按 Last-Event-ID 续传
  if (signal?.aborted || state.reachedTerminal) {
    if (streamErr && !signal?.aborted) {
      throw streamErr
    }
    return
  }
  if (!state.runId) {
    throw streamErr ?? interruptedStreamError(url)
  }

  let lastError: unknown = streamErr
  for (let attempt = 1; attempt <= MAX_SSE_RECONNECT_ATTEMPTS; attempt++) {
    if (signal?.aborted || state.reachedTerminal) {
      return
    }
    await new Promise((resolve) => setTimeout(resolve, attempt * 1000))
    if (signal?.aborted || state.reachedTerminal) {
      return
    }
    const reconnectUrl = `/api/v1/chat/${encodeURIComponent(state.runId)}/stream?lastEventId=${state.lastEventId}`
    try {
      const retryRes = await executeFetch(reconnectUrl, {
        method: 'GET',
        timeoutMs: 0,
        headers: buildAuthHeaders({
          Accept: 'text/event-stream',
          'Last-Event-ID': String(state.lastEventId)
        }),
        signal,
        silent: true
      })
      if (!retryRes.ok) {
        lastError = new ApiError('重连对话流失败', retryRes.status, retryRes.status, 'SERVER', undefined, reconnectUrl)
        continue
      }
      await consumeSseResponse(retryRes, state, onEvent)
      if (state.reachedTerminal) {
        return
      }
    } catch (retryErr) {
      lastError = retryErr
    }
  }
  if (signal?.aborted) return
  throw lastError ?? interruptedStreamError(url)
}
