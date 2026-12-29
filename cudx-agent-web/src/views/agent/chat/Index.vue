<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { chatApi, streamChat, type ChatSession } from '@/api/chat'
import { fileApi } from '@/api/file'
import { isAbortError, showApiError } from '@/utils/http'
import { isUserCancelError, logWarn, withFallback } from '@/utils/errorLog'
import { kbApi, type CitationItem, type KnowledgeBase } from '@/api/kb'
import { modelApi, type ModelDefinition } from '@/api/model'
import { skillsApi, type SkillSummary } from '@/api/skills'
import { agentAppApi, type AgentAppItem } from '@/api/agentApp'
import { useChatDrawerStore } from '@/stores/chatDrawer'
import MemoryDrawer from './MemoryDrawer.vue'
import ChatSessionSidebar from './ChatSessionSidebar.vue'
import ChatHeaderBar from './ChatHeaderBar.vue'
import ChatMessageFeed from './ChatMessageFeed.vue'
import ChatInputArea from './ChatInputArea.vue'
import type {
  ChatMessageItem,
  PendingAttachmentItem,
  RequestStatusState,
  SessionTokenStats,
  ThinkingUiStatus
} from './types'

defineOptions({ name: 'ChatView' })

const props = withDefaults(
  defineProps<{
    /** 是否以全局浮窗抽屉嵌入模式运行 */
    embedded?: boolean
  }>(),
  {
    embedded: false
  }
)

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const chatDrawerStore = useChatDrawerStore()

const LAST_MODEL_STORAGE_KEY = 'cudx_agent_last_model_id'

const sessionPanelVisible = shallowRef(true)
const workspaceReady = shallowRef(false)
const sessions = ref<ChatSession[]>([])
const currentSessionId = shallowRef<string | null>(null)
const models = ref<ModelDefinition[]>([])
const selectedModelId = shallowRef<string | null>(null)
const workspaceApps = ref<AgentAppItem[]>([])
const selectedAgentAppId = shallowRef<string | null>(null)
const memoryDrawerRef = ref<InstanceType<typeof MemoryDrawer> | null>(null)

const inputText = shallowRef('')
const isStreaming = shallowRef(false)
const currentRunId = shallowRef<string | null>(null)
let abortController: AbortController | null = null

const messages = ref<ChatMessageItem[]>([])
const sessionTokens = reactive<SessionTokenStats>({ prompt: 0, completion: 0, cached: 0 })
const enableWebSearch = shallowRef(false)
const knowledgeBases = ref<KnowledgeBase[]>([])
const selectedKbIds = ref<string[]>([])
const authorizedSkills = ref<SkillSummary[]>([])
const selectedSkills = ref<string[]>([])
const pendingAttachments = ref<PendingAttachmentItem[]>([])
const uploadingAttachment = shallowRef(false)

const requestStatus = reactive<RequestStatusState>({
  phase: 'idle',
  label: '',
  runId: null,
  receivedAt: null
})

const chatModels = computed(() =>
  models.value.filter((m) => m.enabled !== false && (!m.model_type || m.model_type === 'CHAT'))
)

function setSessionTokens(prompt = 0, completion = 0, cached = 0) {
  sessionTokens.prompt = Number(prompt) || 0
  sessionTokens.completion = Number(completion) || 0
  sessionTokens.cached = Number(cached) || 0
}

function resetRequestStatus() {
  requestStatus.phase = 'idle'
  requestStatus.label = ''
  requestStatus.runId = null
  requestStatus.receivedAt = null
}

function safeParseJsonArray(raw: unknown): unknown[] {
  if (Array.isArray(raw)) return raw
  let text: string | null = null
  if (typeof raw === 'string') {
    text = raw
  } else if (raw && typeof raw === 'object' && 'value' in raw && typeof (raw as { value: unknown }).value === 'string') {
    text = (raw as { value: string }).value
  }
  if (text && text.trim()) {
    try {
      const parsed = JSON.parse(text)
      return Array.isArray(parsed) ? parsed : []
    } catch (err: unknown) {
      logWarn('AgentChat', '解析消息附加 JSON 数组失败，已降级为空数组', err)
      return []
    }
  }
  return []
}

function resolvePreferredChatModelId(): string | null {
  const list = chatModels.value
  if (list.length === 0) return null
  const savedId = localStorage.getItem(LAST_MODEL_STORAGE_KEY)
  if (savedId && list.some((m) => m.id === savedId)) {
    return savedId
  }
  const defaultModel = list.find((m) => m.is_default)
  return defaultModel?.id ?? list[0].id
}

async function handleAgentAppChange(appId: string | null) {
  const normalizedAppId = appId || null
  selectedAgentAppId.value = normalizedAppId
  const app = normalizedAppId ? workspaceApps.value.find((a) => a.id === normalizedAppId) : undefined

  let syncedModelId: string | null = null
  if (app) {
    if (app.modelDefinitionId && chatModels.value.some((m) => m.id === app.modelDefinitionId)) {
      selectedModelId.value = app.modelDefinitionId
      syncedModelId = app.modelDefinitionId
    }
    selectedKbIds.value = app.kbIds && app.kbIds.length > 0 ? [...app.kbIds] : []
    enableWebSearch.value = Boolean(app.webSearchEnabled)
    // 已切换至 Agent 应用：{name}
    ElMessage.success(t('agent.chat.switchedAgentApp', { name: app.name }))
  } else {
    selectedKbIds.value = []
    enableWebSearch.value = false
    // 已切换为通用助手
    ElMessage.info(t('agent.chat.switchedGeneralAssistant'))
  }

  if (currentSessionId.value) {
    const target = sessions.value.find((s) => s.id === currentSessionId.value)
    if (target) {
      target.agent_app_id = normalizedAppId
      if (syncedModelId) {
        target.model_definition_id = syncedModelId
      }
    }
    try {
      await chatApi.updateSessionAgent(currentSessionId.value, normalizedAppId)
      if (syncedModelId) {
        await chatApi.updateSessionModel(currentSessionId.value, syncedModelId).catch((err: unknown) => {
          logWarn('AgentChat', '切换 Agent 后同步会话默认模型失败', err)
        })
      }
    } catch (err: unknown) {
      // 同步会话绑定 Agent 失败
      showApiError(err, t('agent.chat.sessionAgentUpdateFailed'))
    }
  }
}

async function handleModelChange(modelId: string | null) {
  selectedModelId.value = modelId
  if (!modelId) return
  localStorage.setItem(LAST_MODEL_STORAGE_KEY, modelId)
  if (currentSessionId.value) {
    const target = sessions.value.find((s) => s.id === currentSessionId.value)
    if (target) target.model_definition_id = modelId
    await chatApi.updateSessionModel(currentSessionId.value, modelId).catch((err: unknown) => {
      logWarn('AgentChat', '同步会话默认模型到后端失败', err)
    })
  }
}

function formatServerTime(iso?: string): string {
  const date = iso ? new Date(iso) : new Date()
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleTimeString('zh-CN', { hour12: false })
}

function upsertThoughtStep(msg: ChatMessageItem, stepId: string, title: string, rawStatus?: string) {
  if (!msg.thoughtSteps) {
    msg.thoughtSteps = []
  }
  const status: 'loading' | 'success' | 'error' =
    rawStatus === 'ERROR' ? 'error' : rawStatus === 'RUNNING' ? 'loading' : 'success'
  const existing = msg.thoughtSteps.find((item) => item.id === stepId)
  if (existing) {
    existing.title = title
    existing.status = status
  } else {
    msg.thoughtSteps.push({ id: stepId, title, status, isCanExpand: false, thinkContent: '' })
  }
}

function toggleThinkingPanel(item: ChatMessageItem) {
  item.thinkingToggledManually = true
  item.thinkingExpanded = !item.thinkingExpanded
}

let historyLoadSeq = 0

async function selectSession(id: string) {
  const seq = ++historyLoadSeq
  currentSessionId.value = id
  resetRequestStatus()
  const targetSession = sessions.value.find((s) => s.id === id)
  setSessionTokens(
    targetSession?.prompt_tokens,
    targetSession?.completion_tokens,
    targetSession?.cached_tokens
  )

  // 还原会话绑定的 Agent 应用及其关联配置
  if (targetSession?.agent_app_id) {
    const boundApp = workspaceApps.value.find((a) => a.id === targetSession.agent_app_id)
    if (boundApp) {
      selectedAgentAppId.value = boundApp.id
      selectedKbIds.value = boundApp.kbIds && boundApp.kbIds.length > 0 ? [...boundApp.kbIds] : []
      enableWebSearch.value = Boolean(boundApp.webSearchEnabled)
    } else {
      selectedAgentAppId.value = null
      selectedKbIds.value = []
      enableWebSearch.value = false
      // 该会话原绑定的 Agent 应用已不可用，已切换为通用助手
      ElMessage.info(t('agent.chat.sessionAgentUnavailable'))
    }
  } else {
    selectedAgentAppId.value = null
    selectedKbIds.value = []
    enableWebSearch.value = false
  }

  if (targetSession?.model_definition_id) {
    if (chatModels.value.some((m) => m.id === targetSession.model_definition_id)) {
      selectedModelId.value = targetSession.model_definition_id
    } else {
      selectedModelId.value = resolvePreferredChatModelId()
      ElMessage.info('该会话原绑定模型已不可用，已切换至默认对话模型')
    }
  } else {
    const boundApp = selectedAgentAppId.value
      ? workspaceApps.value.find((a) => a.id === selectedAgentAppId.value)
      : undefined
    if (boundApp?.modelDefinitionId && chatModels.value.some((m) => m.id === boundApp.modelDefinitionId)) {
      selectedModelId.value = boundApp.modelDefinitionId
    } else if (!selectedModelId.value) {
      selectedModelId.value = resolvePreferredChatModelId()
    }
  }
  const list = await chatApi.listMessages(id)
  if (seq !== historyLoadSeq || currentSessionId.value !== id) {
    return
  }
  messages.value = list.map((m: Record<string, any>) => {
    const rawSteps = safeParseJsonArray(m.thought_steps) as Array<Record<string, any>>
    const thoughtSteps = rawSteps.map((s, idx) => ({
      id: s.stepId || String(idx),
      title: s.title || '',
      status: (s.status === 'RUNNING'
        ? 'loading'
        : s.status === 'ERROR' || s.status === 'CANCELLED'
          ? 'error'
          : 'success') as 'loading' | 'success' | 'error',
      isCanExpand: false,
      thinkContent: ''
    }))
    const rawCitations = safeParseJsonArray(m.citations) as CitationItem[]
    const citations: CitationItem[] = []
    for (const item of rawCitations) {
      if (
        item &&
        !citations.some((c) => c.id === item.id && c.urlOrFileName === item.urlOrFileName)
      ) {
        citations.push(item)
      }
    }
    const hasError = m.status === 'ERROR'
    return {
      key: m.id,
      role: m.role === 'USER' ? 'user' : 'assistant',
      placement: m.role === 'USER' ? 'end' : 'start',
      content: m.content || '',
      isMarkdown: m.role !== 'USER',
      thinkingContent: m.thinking_content || '',
      thinkingStatus: (hasError ? 'error' : 'end') as ThinkingUiStatus,
      thinkingExpanded: false,
      thoughtSteps,
      citations
    }
  })
}

function createNewSession() {
  historyLoadSeq++
  currentSessionId.value = null
  messages.value = []
  resetRequestStatus()
  setSessionTokens(0, 0, 0)
  selectedModelId.value = resolvePreferredChatModelId()
}

async function refreshSessions() {
  sessions.value = await chatApi.listSessions()
}

async function handleSessionAction(command: 'pin' | 'rename' | 'delete', session: ChatSession) {
  if (command === 'pin') {
    const nextPinned = !session.is_pinned
    await chatApi.updateSession(session.id, { pinned: nextPinned })
    await refreshSessions()
    ElMessage.success(nextPinned ? '会话已置顶' : '已取消置顶')
  } else if (command === 'rename') {
    try {
      const { value } = await ElMessageBox.prompt('请输入新的会话名称', '重命名会话', {
        inputValue: session.title,
        confirmButtonText: '保存',
        cancelButtonText: '取消',
        inputValidator: (v) => (v && v.trim().length > 0 ? true : '会话名称不能为空')
      })
      await chatApi.updateSession(session.id, { title: value.trim() })
      await refreshSessions()
      ElMessage.success('会话已重命名')
    } catch (err: unknown) {
      if (!isUserCancelError(err)) {
        showApiError(err, '重命名会话失败')
      }
    }
  } else if (command === 'delete') {
    try {
      await ElMessageBox.confirm(
        `确定要删除会话「${session.title}」吗？删除后聊天记录不可恢复。`,
        '删除会话',
        { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' }
      )
      await chatApi.deleteSession(session.id)
      if (currentSessionId.value === session.id) {
        createNewSession()
      }
      await refreshSessions()
      ElMessage.success('会话已删除')
    } catch (err: unknown) {
      if (!isUserCancelError(err)) {
        showApiError(err, '删除会话失败')
      }
    }
  }
}

async function handleUploadAttachment(file: File) {
  uploadingAttachment.value = true
  try {
    const uploaded = await fileApi.uploadFile(file, {
      bizType: 'CHAT_ATTACHMENT',
      accessLevel: 'PRIVATE'
    })
    const res = await kbApi.ingestFromFileObject({
      fileObjectId: uploaded.id,
      sessionId: currentSessionId.value,
      asyncParse: false
    })
    pendingAttachments.value.push({ id: res.id, fileName: res.fileName, chunkCount: res.chunkCount })
    ElMessage.success(`附件「${res.fileName}」已解析就绪（${res.chunkCount} 切片）`)
  } catch (err: unknown) {
    showApiError(err, '附件上传失败')
  } finally {
    uploadingAttachment.value = false
  }
}

function handleAddSkill(skillName: string) {
  if (!selectedSkills.value.includes(skillName)) {
    selectedSkills.value.push(skillName)
  }
}

function handleRemoveSkill(skillName: string) {
  selectedSkills.value = selectedSkills.value.filter((s) => s !== skillName)
}

function handleRemoveAttachment(attachmentId: string) {
  pendingAttachments.value = pendingAttachments.value.filter((a) => a.id !== attachmentId)
}

async function handleSend() {
  const text = inputText.value.trim()
  if (!text || isStreaming.value) return
  inputText.value = ''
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
          if (!activeStreamSessionId && data.sessionId) {
            activeStreamSessionId = data.sessionId
            if (!currentSessionId.value) {
              currentSessionId.value = data.sessionId
            }
            void chatApi.listSessions().then((s) => (sessions.value = s))
          }
        } else if (event === 'meta') {
          currentRunId.value = data.runId
          if (!requestStatus.runId && data.runId) {
            requestStatus.runId = data.runId
          }
          if (!activeStreamSessionId && data.sessionId) {
            activeStreamSessionId = data.sessionId
            if (!currentSessionId.value) {
              currentSessionId.value = data.sessionId
            }
            void chatApi.listSessions().then((s) => (sessions.value = s))
          }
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
            void selectSession(targetSessionId)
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
}

async function handleStop() {
  if (currentRunId.value) {
    await chatApi.cancelRun(currentRunId.value).catch((err: unknown) => {
      logWarn('AgentChat', '通知后端取消当前推理运行失败', err)
    })
  }
  abortController?.abort()
  isStreaming.value = false
}

async function refreshAuthorizedSkills() {
  authorizedSkills.value = await withFallback(
    skillsApi.listAuthorizedSkills(),
    [],
    'AgentChat.listAuthorizedSkills'
  )
}

function applyPendingSkill(skillName?: string | null) {
  if (!skillName) return
  if (authorizedSkills.value.some((s) => s.name === skillName)) {
    handleAddSkill(skillName)
    ElMessage.success(`已在对话中激活技能「${skillName}」`)
  }
}

watch(isStreaming, (streaming) => {
  if (props.embedded) {
    chatDrawerStore.setStreaming(streaming)
  }
})

watch(
  () => chatDrawerStore.visible,
  async (open) => {
    if (!props.embedded || !open || !workspaceReady.value) return
    await refreshAuthorizedSkills()
    const pending = chatDrawerStore.consumePendingSkill()
    if (pending) {
      applyPendingSkill(pending)
    }
  }
)

watch(
  () => chatDrawerStore.pendingSkill,
  async (skill) => {
    if (!props.embedded || !workspaceReady.value || !skill) return
    if (!authorizedSkills.value.some((s) => s.name === skill)) {
      await refreshAuthorizedSkills()
    }
    applyPendingSkill(chatDrawerStore.consumePendingSkill())
  }
)

onMounted(async () => {
  try {
    const [mList, sList, kbList, skills, appList] = await Promise.all([
      modelApi.listModels().catch((e: unknown) => {
        showApiError(e, '加载对话模型失败')
        return []
      }),
      chatApi.listSessions().catch((e: unknown) => {
        showApiError(e, '加载会话列表失败')
        return []
      }),
      withFallback(kbApi.listKbs(), [], 'AgentChat.listKbs'),
      withFallback(skillsApi.listAuthorizedSkills(), [], 'AgentChat.listAuthorizedSkills'),
      withFallback(agentAppApi.listWorkspaceApps(), [] as AgentAppItem[], 'AgentChat.listWorkspaceApps')
    ])
    models.value = mList
    sessions.value = sList
    knowledgeBases.value = kbList
    authorizedSkills.value = skills
    workspaceApps.value = appList
    selectedModelId.value = resolvePreferredChatModelId()
    workspaceReady.value = true

    if (props.embedded) {
      applyPendingSkill(chatDrawerStore.consumePendingSkill())
    } else {
      const preselectedSkill = typeof route.query.skill === 'string' ? route.query.skill : ''
      if (preselectedSkill) {
        applyPendingSkill(preselectedSkill)
        void router.replace({ path: '/chat' })
      }
    }
  } catch (e: unknown) {
    showApiError(e, '加载对话工作台数据失败')
  }
})

onBeforeUnmount(() => {
  abortController?.abort()
  if (props.embedded) {
    chatDrawerStore.setStreaming(false)
  }
})
</script>

<template>
  <div class="chat-workspace" :class="{ 'is-embedded': embedded }">
    <ChatSessionSidebar
      v-show="!embedded || sessionPanelVisible"
      :sessions="sessions"
      :current-session-id="currentSessionId"
      :workspace-apps="workspaceApps"
      :embedded="embedded"
      @create="createNewSession"
      @select="selectSession"
      @action="handleSessionAction"
    />

    <main class="chat-main">
      <ChatHeaderBar
        :embedded="embedded"
        :session-panel-visible="sessionPanelVisible"
        :workspace-apps="workspaceApps"
        :selected-agent-app-id="selectedAgentAppId"
        :chat-models="chatModels"
        :selected-model-id="selectedModelId"
        @toggle-sidebar="sessionPanelVisible = !sessionPanelVisible"
        @change-app="handleAgentAppChange"
        @change-model="handleModelChange"
        @open-memory="memoryDrawerRef?.open()"
      />

      <ChatMessageFeed :messages="messages" @toggle-thinking="toggleThinkingPanel" />

      <ChatInputArea
        v-model:input-text="inputText"
        v-model:enable-web-search="enableWebSearch"
        v-model:selected-kb-ids="selectedKbIds"
        :is-streaming="isStreaming"
        :request-status="requestStatus"
        :knowledge-bases="knowledgeBases"
        :authorized-skills="authorizedSkills"
        :selected-skills="selectedSkills"
        :pending-attachments="pendingAttachments"
        :uploading-attachment="uploadingAttachment"
        :session-tokens="sessionTokens"
        @send="handleSend"
        @stop="handleStop"
        @upload-file="handleUploadAttachment"
        @add-skill="handleAddSkill"
        @remove-skill="handleRemoveSkill"
        @sync-skills="(list) => (selectedSkills = list)"
        @remove-attachment="handleRemoveAttachment"
        @refresh-skills="refreshAuthorizedSkills"
      />
    </main>

    <MemoryDrawer ref="memoryDrawerRef" />
  </div>
</template>

<style scoped>
.chat-workspace {
  flex: 1;
  min-height: 0;
  max-height: 100%;
  display: flex;
  background: var(--cudx-bg-surface);
  overflow: hidden;
}

.chat-main {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
</style>
