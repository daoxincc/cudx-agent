import { onBeforeUnmount, reactive, shallowRef, type Ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { chatApi, streamChat, type ChatSession } from '@/api/chat'
import type { CitationItem } from '@/api/kb'
import type { SkillSummary } from '@/api/skills'
import { logWarn } from '@/utils/errorLog'
import { isAbortError, showApiError } from '@/utils/http'
import { formatServerTime, upsertThoughtStep } from './chatMessageMapper'
import type { ChatMessageItem, PendingAttachmentItem, RequestStatusState } from './types'

interface UseChatStreamOptions {
  sessions: Ref<ChatSession[]>
  currentSessionId: Ref<string | null>
  selectedAgentAppId: Ref<string | null>
  selectedModelId: Ref<string | null>
  enableWebSearch: Ref<boolean>
  selectedKbIds: Ref<string[]>
  authorizedSkills: Ref<SkillSummary[]>
  selectedSkills: Ref<string[]>
  pendingAttachments: Ref<PendingAttachmentItem[]>
  messages: Ref<ChatMessageItem[]>
  setSessionTokens: (prompt?: number, completion?: number, cached?: number) => void
  onResyncSession: (sessionId: string) => void
}

/**
 * 封装对话 SSE 流式发送、事件分发、高危工具审批与中止生命周期。
 */
export function useChatStream(options: UseChatStreamOptions) {
  const {
    sessions,
    currentSessionId,
    selectedAgentAppId,
    selectedModelId,
    enableWebSearch,
    selectedKbIds,
    authorizedSkills,
    selectedSkills,
    pendingAttachments,
    messages,
    setSessionTokens,
    onResyncSession
  } = options

  const isStreaming = shallowRef(false)
  const currentRunId = shallowRef<string | null>(null)
  let abortController: AbortController | null = null

  const requestStatus = reactive<RequestStatusState>({
    phase: 'idle',
    label: '',
    runId: null,
    receivedAt: null
  })

  function resetRequestStatus() {
    requestStatus.phase = 'idle'
    requestStatus.label = ''
    requestStatus.runId = null
    requestStatus.receivedAt = null
  }

  async function sendMessage(rawText: string) {
    const text = rawText.trim()
    if (!text || isStreaming.value) return false

    isStreaming.value = true
    requestStatus.phase = 'sending'
    requestStatus.label = '正在发送消息至服务端...'
    requestStatus.runId = null
    requestStatus.receivedAt = null

    messages.value.push({ key: `u-${Date.now()}`, role: 'user', placement: 'end', content: text })
    const assistantMsg = reactive<ChatMessageItem>({
      key: `a-${Date.now()}`,
      role: 'assistant',
      placement: 'start',
      content: '',
      isMarkdown: true,
      loading: true,
      thinkingContent: '',
      thinkingStatus: 'start',
      thinkingExpanded: true,
      thinkingToggledManually: false,
      thoughtSteps: [],
      citations: []
    })
    messages.value.push(assistantMsg)

    const attachmentIds = pendingAttachments.value.map((a) => a.id)
    pendingAttachments.value = []

    const mentionedFromText = Array.from(text.matchAll(/\/([a-zA-Z0-9_-]+)/g)).map((m) => m[1])
    const allowedSkillNames = new Set(authorizedSkills.value.map((s) => s.name))
    const mergedSkills = Array.from(new Set([...selectedSkills.value, ...mentionedFromText])).filter((s) =>
      allowedSkillNames.has(s)
    )

    abortController = new AbortController()
    let activeStreamSessionId: string | null = currentSessionId.value

    const syncNewSessionIfNeeded = (sessionId?: string) => {
      if (!activeStreamSessionId && sessionId) {
        activeStreamSessionId = sessionId
        if (!currentSessionId.value) {
          currentSessionId.value = sessionId
        }
        void chatApi
          .listSessions()
          .then((s) => {
            sessions.value = s
          })
          .catch((err: unknown) => {
            logWarn('AgentChat', '流式建会话后刷新会话列表失败', err)
          })
      }
    }

    try {
      await streamChat(
        {
          sessionId: activeStreamSessionId,
          agentAppId: selectedAgentAppId.value,
          message: text,
          modelId: selectedModelId.value,
          enableWebSearch: enableWebSearch.value,
          knowledgeBaseIds: selectedKbIds.value,
          attachmentDocIds: attachmentIds,
          mentionedSkills: mergedSkills
        },
        (event, data) => {
          if (event === 'ack') {
            currentRunId.value = data.runId
            requestStatus.phase = 'received'
            requestStatus.runId = data.runId
            requestStatus.receivedAt = formatServerTime(data.receivedAt)
            requestStatus.label = data.message || '服务端已收到消息，正在处理中...'
            syncNewSessionIfNeeded(data.sessionId)
          } else if (event === 'meta') {
            currentRunId.value = data.runId
            if (!requestStatus.runId && data.runId) {
              requestStatus.runId = data.runId
            }
            syncNewSessionIfNeeded(data.sessionId)
          } else if (event === 'thought_step') {
            upsertThoughtStep(assistantMsg, data.stepId || String(Date.now()), data.title, data.status)
            if (data.status === 'RUNNING' && requestStatus.phase !== 'streaming') {
              requestStatus.label = data.title
            }
          } else if (event === 'thinking') {
            const delta = data.delta || ''
            if (delta) {
              assistantMsg.thinkingContent = (assistantMsg.thinkingContent || '') + delta
              assistantMsg.thinkingStatus = 'thinking'
              if (!assistantMsg.thinkingToggledManually) {
                assistantMsg.thinkingExpanded = true
              }
              requestStatus.phase = 'streaming'
              requestStatus.label = '模型正在深度思考...'
            }
          } else if (event === 'citation') {
            if (!assistantMsg.citations) assistantMsg.citations = []
            if (
              data &&
              !assistantMsg.citations.some(
                (c) => c.id === data.id && c.urlOrFileName === data.urlOrFileName
              )
            ) {
              assistantMsg.citations.push(data as CitationItem)
            }
          } else if (event === 'text_delta') {
            assistantMsg.loading = false
            if (assistantMsg.thinkingStatus === 'thinking' || assistantMsg.thinkingStatus === 'start') {
              assistantMsg.thinkingStatus = 'end'
              if (!assistantMsg.thinkingToggledManually) {
                assistantMsg.thinkingExpanded = false
              }
            }
            assistantMsg.content += data.delta || ''
            if (requestStatus.phase !== 'streaming' || requestStatus.label === '模型正在深度思考...') {
              requestStatus.phase = 'streaming'
              requestStatus.label = '正在流式生成回复...'
            }
          } else if (event === 'tool_approval_required') {
            const approvalId = String(data?.approvalId || '')
            const endpointName = String(data?.endpointName || data?.endpointCode || '外部业务操作')
            const httpMethod = String(data?.httpMethod || 'POST')
            const paramsPreview = JSON.stringify(data?.params || {}, null, 2)
            requestStatus.label = `等待人工确认高危操作：${endpointName}`
            if (approvalId) {
              void ElMessageBox.confirm(
                `智能体请求执行高危操作「${endpointName}」(${httpMethod})，参数：${paramsPreview}。是否允许继续执行？`,
                '高危工具执行确认',
                {
                  type: 'warning',
                  confirmButtonText: '允许执行',
                  cancelButtonText: '拒绝执行',
                  distinguishCancelAndClose: true
                }
              )
                .then(() => chatApi.submitToolApprovalDecision(approvalId, true, '用户已确认执行'))
                .catch(() => chatApi.submitToolApprovalDecision(approvalId, false, '用户拒绝执行'))
            }
          } else if (event === 'cancelled') {
            assistantMsg.loading = false
            assistantMsg.thinkingStatus = 'end'
            requestStatus.phase = 'idle'
            requestStatus.label = '已中止生成'
          } else if (event === 'done') {
            assistantMsg.loading = false
            assistantMsg.thinkingStatus = 'end'
            if (!assistantMsg.thinkingToggledManually) {
              assistantMsg.thinkingExpanded = false
            }
            if (
              data.sessionPromptTokens !== undefined ||
              data.sessionCompletionTokens !== undefined ||
              data.sessionCachedTokens !== undefined
            ) {
              const targetSessionId = activeStreamSessionId ?? data.sessionId ?? null
              const nextPrompt = Number(data.sessionPromptTokens ?? 0)
              const nextCompletion = Number(data.sessionCompletionTokens ?? 0)
              const nextCached = Number(data.sessionCachedTokens ?? 0)
              if (targetSessionId) {
                const targetSession = sessions.value.find((s) => s.id === targetSessionId)
                if (targetSession) {
                  targetSession.prompt_tokens = nextPrompt
                  targetSession.completion_tokens = nextCompletion
                  targetSession.cached_tokens = nextCached
                }
              }
              if (targetSessionId && targetSessionId === currentSessionId.value) {
                setSessionTokens(nextPrompt, nextCompletion, nextCached)
              }
            }
            requestStatus.phase = 'done'
            requestStatus.label = data.totalDurationMs
              ? `处理完成（耗时 ${(data.totalDurationMs / 1000).toFixed(1)}s）`
              : '处理完成'
          } else if (event === 'resync_required') {
            assistantMsg.loading = false
            assistantMsg.thinkingStatus = 'end'
            requestStatus.phase = 'idle'
            requestStatus.label = '流式缓冲已过期，正在同步最新会话记录...'
            const targetSessionId = activeStreamSessionId ?? currentSessionId.value
            if (targetSessionId && targetSessionId === currentSessionId.value) {
              onResyncSession(targetSessionId)
            }
          } else if (event === 'error') {
            assistantMsg.loading = false
            assistantMsg.thinkingStatus = 'error'
            requestStatus.phase = 'error'
            requestStatus.label = `处理失败: ${data.message || '未知错误'}`
            ElMessage.error(data.message || '生成失败')
          }
        },
        abortController.signal
      )
    } catch (e: unknown) {
      assistantMsg.loading = false
      if (isAbortError(e)) {
        requestStatus.phase = 'cancelled'
        requestStatus.label = '已手动中止生成'
      } else {
        requestStatus.phase = 'error'
        requestStatus.label = `请求异常: ${e instanceof Error ? e.message : '未知错误'}`
        showApiError(e, '对话请求失败')
      }
    } finally {
      assistantMsg.loading = false
      isStreaming.value = false
      currentRunId.value = null
    }
    return true
  }

  async function stopStreaming() {
    if (currentRunId.value) {
      await chatApi.cancelRun(currentRunId.value).catch((err: unknown) => {
        logWarn('AgentChat', '通知后端取消当前推理运行失败', err)
      })
    }
    abortController?.abort()
    isStreaming.value = false
  }

  onBeforeUnmount(() => {
    abortController?.abort()
  })

  return {
    isStreaming,
    requestStatus,
    resetRequestStatus,
    sendMessage,
    stopStreaming
  }
}
