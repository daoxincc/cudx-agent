<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CollectionTag, Expand, Fold } from '@element-plus/icons-vue'
import { BubbleList, MentionSender, ThoughtChain } from 'vue-element-plus-x'
import { chatApi, streamChat, type ChatSession } from '../../../api/chat'
import { isAbortError, showApiError } from '../../../utils/http'
import { kbApi, type CitationItem, type KnowledgeBase } from '../../../api/kb'
import { modelApi, type ModelDefinition } from '../../../api/model'
import { skillsApi, type SkillSummary } from '../../../api/skills'
import { agentAppApi, type AgentAppItem } from '../../../api/agentApp'
import { useChatDrawerStore } from '../../../stores/chatDrawer'
import MemoryDrawer from './MemoryDrawer.vue'

const props = withDefaults(
  defineProps<{
    /** 是否以全局浮窗抽屉嵌入模式运行 */
    embedded?: boolean
  }>(),
  {
    embedded: false
  }
)

const route = useRoute()
const router = useRouter()
const chatDrawerStore = useChatDrawerStore()
const sessionPanelVisible = ref(true)
const workspaceReady = ref(false)

const LAST_MODEL_STORAGE_KEY = 'cudx_agent_last_model_id'

const sessions = ref<ChatSession[]>([])
const currentSessionId = ref<string | null>(null)
const models = ref<ModelDefinition[]>([])
const selectedModelId = ref<string | null>(null)
const workspaceApps = ref<AgentAppItem[]>([])
const selectedAgentAppId = ref<string | null>(null)
const memoryDrawerRef = ref<InstanceType<typeof MemoryDrawer> | null>(null)

function handleAgentAppChange(appId: string | null) {
  selectedAgentAppId.value = appId || null
  const app = workspaceApps.value.find((a) => a.id === appId)
  if (!app) return
  if (app.modelDefinitionId && chatModels.value.some((m) => m.id === app.modelDefinitionId)) {
    selectedModelId.value = app.modelDefinitionId
  }
  if (app.kbIds && app.kbIds.length > 0) {
    selectedKbIds.value = [...app.kbIds]
  }
  if (typeof app.webSearchEnabled === 'boolean') {
    enableWebSearch.value = app.webSearchEnabled
  }
  ElMessage.success(`已切换至 Agent 应用：${app.name}`)
}

function safeParseJsonArray(raw: any): any[] {
  if (Array.isArray(raw)) return raw
  if (typeof raw === 'string' && raw.trim()) {
    try {
      const parsed = JSON.parse(raw)
      return Array.isArray(parsed) ? parsed : []
    } catch {
      return []
    }
  }
  return []
}

const chatModels = computed(() =>
  models.value.filter((m) => m.enabled !== false && (!m.model_type || m.model_type === 'CHAT'))
)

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

async function handleModelChange(modelId: string | null) {
  if (!modelId) return
  localStorage.setItem(LAST_MODEL_STORAGE_KEY, modelId)
  if (currentSessionId.value) {
    const target = sessions.value.find((s) => s.id === currentSessionId.value)
    if (target) target.model_definition_id = modelId
    await chatApi.updateSessionModel(currentSessionId.value, modelId).catch(() => {})
  }
}

const inputText = ref('')
const isStreaming = ref(false)
const currentRunId = ref<string | null>(null)
let abortController: AbortController | null = null

type ThinkingUiStatus = 'start' | 'thinking' | 'end' | 'error' | 'cancel'
interface ThoughtStepItem {
  id: string
  title: string
  status: 'loading' | 'success' | 'error'
  isCanExpand: boolean
  thinkContent: string
}
interface ChatMessageItem {
  key: string
  role: 'user' | 'assistant'
  placement: 'end' | 'start'
  content: string
  isMarkdown?: boolean
  loading?: boolean
  thinkingContent?: string
  thinkingStatus?: ThinkingUiStatus
  thinkingExpanded?: boolean
  thinkingToggledManually?: boolean
  thoughtSteps?: ThoughtStepItem[]
  citations?: CitationItem[]
}

const messages = ref<ChatMessageItem[]>([])
const sessionTokens = reactive({ prompt: 0, completion: 0, cached: 0 })

function setSessionTokens(prompt = 0, completion = 0, cached = 0) {
  sessionTokens.prompt = Number(prompt) || 0
  sessionTokens.completion = Number(completion) || 0
  sessionTokens.cached = Number(cached) || 0
}

function formatTokenCount(n: number): string {
  return (Number(n) || 0).toLocaleString('en-US')
}

const enableWebSearch = ref(false)
const knowledgeBases = ref<KnowledgeBase[]>([])
const selectedKbIds = ref<string[]>([])
const authorizedSkills = ref<SkillSummary[]>([])
const selectedSkills = ref<string[]>([])
const pendingAttachments = ref<Array<{ id: string; fileName: string; chunkCount: number }>>([])
const uploadingAttachment = ref(false)
const chatFileInputRef = ref<HTMLInputElement | null>(null)

const mentionSenderRef = ref<InstanceType<typeof MentionSender> | null>(null)
let suppressNextSubmit = false

const skillMentionOptions = computed(() =>
  authorizedSkills.value.map((sk) => ({
    value: sk.name,
    label: `/${sk.name}`
  }))
)

function filterSkillOption(pattern: string, option: { value: string; label?: string }) {
  const kw = pattern.trim().toLowerCase()
  if (!kw) return true
  return option.value.toLowerCase().includes(kw)
}

function escapeRegExp(str: string): string {
  return str.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

function hasSkillMentionInText(text: string, skillName: string): boolean {
  const re = new RegExp(`(^|\\s)/${escapeRegExp(skillName)}(?=\\s|$)`)
  return re.test(text)
}

function handleMentionSelect(option: { value: string }) {
  suppressNextSubmit = true
  setTimeout(() => {
    suppressNextSubmit = false
  }, 0)
  if (option?.value && !selectedSkills.value.includes(option.value)) {
    selectedSkills.value.push(option.value)
  }
}

function removeSelectedSkill(name: string) {
  selectedSkills.value = selectedSkills.value.filter((s) => s !== name)
  if (hasSkillMentionInText(inputText.value, name)) {
    const re = new RegExp(`(^|\\s)/${escapeRegExp(name)}(?=\\s|$)\\s?`, 'g')
    inputText.value = inputText.value.replace(re, '$1').replace(/^\s+/, '')
  }
}

// 双向同步：当用户在输入框中删除已输入的 /skill 文本时，自动移除上方对应的技能标签
watch(inputText, (newVal, oldVal) => {
  if (!oldVal || selectedSkills.value.length === 0) return
  selectedSkills.value = selectedSkills.value.filter((name) => {
    const wasInInput = hasSkillMentionInText(oldVal, name)
    const stillInInput = hasSkillMentionInText(newVal, name)
    return !(wasInInput && !stillInInput)
  })
})

type RequestPhase = 'idle' | 'sending' | 'received' | 'streaming' | 'done' | 'cancelled' | 'error'
const requestStatus = reactive<{
  phase: RequestPhase
  label: string
  runId: string | null
  receivedAt: string | null
}>({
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
    msg.thoughtSteps.push({
      id: stepId,
      title,
      status,
      isCanExpand: false,
      thinkContent: ''
    })
  }
}

function toggleThinkingPanel(item: ChatMessageItem) {
  item.thinkingToggledManually = true
  item.thinkingExpanded = !item.thinkingExpanded
}

function getThinkingTriggerLabel(item: ChatMessageItem): string {
  const hasThinking = Boolean(item.thinkingContent && item.thinkingContent.trim())
  const stepCount = item.thoughtSteps?.length || 0
  if (item.thinkingStatus === 'error') {
    return '处理出现异常'
  }
  if (item.thinkingStatus === 'thinking' || item.thinkingStatus === 'start') {
    return hasThinking ? '深度思考中...' : '正在调度与处理...'
  }
  if (hasThinking && stepCount > 0) {
    return `已深度思考 · ${stepCount} 个执行步骤`
  }
  if (hasThinking) {
    return '已深度思考'
  }
  return `执行过程 · ${stepCount} 步`
}

async function selectSession(id: string) {
  currentSessionId.value = id
  resetRequestStatus()
  const targetSession = sessions.value.find((s) => s.id === id)
  setSessionTokens(targetSession?.prompt_tokens, targetSession?.completion_tokens, targetSession?.cached_tokens)
  if (targetSession?.model_definition_id) {
    if (chatModels.value.some((m) => m.id === targetSession.model_definition_id)) {
      selectedModelId.value = targetSession.model_definition_id
    } else {
      selectedModelId.value = resolvePreferredChatModelId()
      ElMessage.info('该会话原绑定模型已不可用，已切换至默认对话模型')
    }
  } else if (!selectedModelId.value) {
    selectedModelId.value = resolvePreferredChatModelId()
  }
  const list = await chatApi.listMessages(id)
  messages.value = list.map((m: any) => {
    const rawSteps = safeParseJsonArray(m.thought_steps)
    const thoughtSteps = rawSteps.map((s: any, idx: number) => ({
      id: s.stepId || String(idx),
      title: s.title || '',
      status: s.status === 'RUNNING' ? 'loading' : s.status === 'ERROR' ? 'error' : 'success'
    }))
    const citations = safeParseJsonArray(m.citations)
    return {
      key: m.id,
      role: m.role === 'USER' ? 'user' : 'assistant',
      placement: m.role === 'USER' ? 'end' : 'start',
      content: m.content || '',
      isMarkdown: m.role !== 'USER',
      thinkingContent: m.thinking_content || '',
      thinkingStatus: 'end' as ThinkingUiStatus,
      thinkingExpanded: false,
      thoughtSteps,
      citations
    }
  })
}

function createNewSession() {
  currentSessionId.value = null
  messages.value = []
  resetRequestStatus()
  setSessionTokens(0, 0, 0)
  selectedModelId.value = resolvePreferredChatModelId()
}

async function refreshSessions() {
  sessions.value = await chatApi.listSessions()
}

async function handleTogglePin(session: ChatSession) {
  const nextPinned = !session.is_pinned
  await chatApi.updateSession(session.id, { pinned: nextPinned })
  await refreshSessions()
  ElMessage.success(nextPinned ? '会话已置顶' : '已取消置顶')
}

async function handleRenameSession(session: ChatSession) {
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
  } catch {
    // 取消重命名
  }
}

async function handleDeleteSession(session: ChatSession) {
  try {
    await ElMessageBox.confirm(`确定要删除会话「${session.title}」吗？删除后聊天记录不可恢复。`, '删除会话', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning'
    })
    await chatApi.deleteSession(session.id)
    if (currentSessionId.value === session.id) {
      createNewSession()
    }
    await refreshSessions()
    ElMessage.success('会话已删除')
  } catch {
    // 取消删除
  }
}

function handleSessionAction(command: 'pin' | 'rename' | 'delete', session: ChatSession) {
  if (command === 'pin') {
    handleTogglePin(session)
  } else if (command === 'rename') {
    handleRenameSession(session)
  } else if (command === 'delete') {
    handleDeleteSession(session)
  }
}

async function handleChatAttachmentChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  uploadingAttachment.value = true
  try {
    const res = await kbApi.uploadDoc(file, null, currentSessionId.value)
    pendingAttachments.value.push({ id: res.id, fileName: res.fileName, chunkCount: res.chunkCount })
    ElMessage.success(`附件「${res.fileName}」已解析就绪（${res.chunkCount} 切片）`)
  } catch (err: any) {
    showApiError(err, '附件上传失败')
  } finally {
    uploadingAttachment.value = false
    input.value = ''
  }
}

function removePendingAttachment(id: string) {
  pendingAttachments.value = pendingAttachments.value.filter((a) => a.id !== id)
}

async function handleSend() {
  if (mentionSenderRef.value?.popoverVisible || suppressNextSubmit) return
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
  try {
    await streamChat(
      {
        sessionId: currentSessionId.value,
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
          if (!currentSessionId.value && data.sessionId) {
            currentSessionId.value = data.sessionId
            chatApi.listSessions().then((s) => (sessions.value = s))
          }
        } else if (event === 'meta') {
          currentRunId.value = data.runId
          if (!requestStatus.runId && data.runId) {
            requestStatus.runId = data.runId
          }
          if (!currentSessionId.value && data.sessionId) {
            currentSessionId.value = data.sessionId
            chatApi.listSessions().then((s) => (sessions.value = s))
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
          if (data && !assistantMsg.citations.some((c) => c.id === data.id && c.urlOrFileName === data.urlOrFileName)) {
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
            setSessionTokens(data.sessionPromptTokens, data.sessionCompletionTokens, data.sessionCachedTokens)
            const activeSession = sessions.value.find((s) => s.id === currentSessionId.value)
            if (activeSession) {
              activeSession.prompt_tokens = sessionTokens.prompt
              activeSession.completion_tokens = sessionTokens.completion
              activeSession.cached_tokens = sessionTokens.cached
            }
          }
          requestStatus.phase = 'done'
          requestStatus.label = data.totalDurationMs
            ? `处理完成（耗时 ${(data.totalDurationMs / 1000).toFixed(1)}s）`
            : '处理完成'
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
  } catch (e: any) {
    assistantMsg.loading = false
    if (isAbortError(e)) {
      requestStatus.phase = 'cancelled'
      requestStatus.label = '已手动中止生成'
    } else {
      requestStatus.phase = 'error'
      requestStatus.label = `请求异常: ${e?.message || '未知错误'}`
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
    await chatApi.cancelRun(currentRunId.value).catch(() => {})
  }
  abortController?.abort()
  isStreaming.value = false
}

function applyPendingSkill(skillName?: string | null) {
  if (!skillName) return
  if (authorizedSkills.value.some((s) => s.name === skillName)) {
    if (!selectedSkills.value.includes(skillName)) {
      selectedSkills.value.push(skillName)
    }
    ElMessage.success(`已在对话中激活技能「${skillName}」`)
  }
}

watch(isStreaming, (streaming) => {
  if (props.embedded) {
    chatDrawerStore.setStreaming(streaming)
  }
})

watch(
  () => chatDrawerStore.pendingSkill,
  (skill) => {
    if (props.embedded && workspaceReady.value && skill) {
      applyPendingSkill(chatDrawerStore.consumePendingSkill())
    }
  }
)

onMounted(async () => {
  try {
    const [mList, sList, kbList, skills, appList] = await Promise.all([
      modelApi.listModels().catch((e: any) => {
        showApiError(e, '加载对话模型失败')
        return []
      }),
      chatApi.listSessions().catch((e: any) => {
        showApiError(e, '加载会话列表失败')
        return []
      }),
      kbApi.listKbs().catch(() => []),
      skillsApi.listAuthorizedSkills().catch(() => []),
      agentAppApi.listWorkspaceApps().catch(() => [] as AgentAppItem[])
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
        router.replace({ path: '/chat' })
      }
    }
  } catch (e: any) {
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
    <aside v-show="!embedded || sessionPanelVisible" class="session-panel">
      <el-button type="primary" style="width: 100%; margin-bottom: 12px" @click="createNewSession">+ 新建对话</el-button>
      <div
        v-for="s in sessions"
        :key="s.id"
        class="session-item"
        :class="{ active: s.id === currentSessionId, pinned: s.is_pinned }"
        @click="selectSession(s.id)"
      >
        <span class="session-title" :title="s.title">
          <span v-if="s.is_pinned" class="pin-mark" title="已置顶">📌</span>
          {{ s.title }}
        </span>
        <el-dropdown trigger="click" @command="(cmd: any) => handleSessionAction(cmd, s)">
          <span class="session-more" @click.stop>⋯</span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="pin">{{ s.is_pinned ? '取消置顶' : '置顶会话' }}</el-dropdown-item>
              <el-dropdown-item command="rename">重命名</el-dropdown-item>
              <el-dropdown-item command="delete" divided style="color: #ef4444">删除会话</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </aside>

    <main class="chat-main">
      <header class="chat-header">
        <div class="chat-header-left">
          <el-tooltip
            v-if="embedded"
            :content="sessionPanelVisible ? '收起历史会话' : '展开历史会话'"
            placement="bottom"
          >
            <el-button
              text
              circle
              :icon="sessionPanelVisible ? Fold : Expand"
              @click="sessionPanelVisible = !sessionPanelVisible"
            />
          </el-tooltip>
          <span>{{ embedded ? '当前对话' : '通用自主 Agent 工作台' }}</span>
        </div>
        <div style="display: flex; align-items: center; gap: 10px">
          <el-select
            v-if="workspaceApps.length > 0"
            v-model="selectedAgentAppId"
            clearable
            placeholder="通用助手（可切换应用）"
            style="width: 210px"
            @change="handleAgentAppChange"
          >
            <el-option v-for="app in workspaceApps" :key="app.id" :label="app.name" :value="app.id" />
          </el-select>
          <el-select v-model="selectedModelId" placeholder="选择对话模型" style="width: 240px" @change="handleModelChange">
            <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name} [${m.provider_type}]`" :value="m.id" />
          </el-select>
          <el-button size="small" :icon="CollectionTag" @click="memoryDrawerRef?.open()">我的记忆</el-button>
        </div>
      </header>

      <section class="chat-body">
        <BubbleList :list="messages">
          <template #header="{ item }">
            <div
              v-if="item.role === 'assistant' && ((item.thinkingContent && item.thinkingContent.trim()) || (item.thoughtSteps && item.thoughtSteps.length > 0))"
              class="thinking-wrapper"
            >
              <button
                type="button"
                class="thinking-trigger"
                :class="[`is-${item.thinkingStatus || 'end'}`, { 'is-expanded': item.thinkingExpanded }]"
                @click="toggleThinkingPanel(item)"
              >
                <span class="thinking-dot" />
                <span class="thinking-label">{{ getThinkingTriggerLabel(item) }}</span>
                <svg class="thinking-chevron" viewBox="0 0 16 16" width="14" height="14" fill="none">
                  <path d="M4.5 6.25L8 9.75L11.5 6.25" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" />
                </svg>
              </button>
              <div v-if="item.thinkingExpanded" class="thinking-drawer">
                <ThoughtChain
                  v-if="item.thoughtSteps && item.thoughtSteps.length > 0"
                  :thinking-items="item.thoughtSteps"
                  dot-size="small"
                />
                <div
                  v-if="item.thoughtSteps && item.thoughtSteps.length > 0 && item.thinkingContent && item.thinkingContent.trim()"
                  class="thinking-divider"
                />
                <div v-if="item.thinkingContent && item.thinkingContent.trim()" class="thinking-text">
                  {{ item.thinkingContent }}
                </div>
              </div>
            </div>
          </template>
          <template #footer="{ item }">
            <div v-if="item.role === 'assistant' && item.citations && item.citations.length > 0" class="citation-list">
              <div class="citation-header">参考来源（{{ item.citations.length }}）</div>
              <div class="citation-grid">
                <a
                  v-for="(c, idx) in item.citations"
                  :key="`${c.id}-${idx}`"
                  class="citation-card"
                  :href="c.sourceType === 'WEB' ? c.urlOrFileName : undefined"
                  :target="c.sourceType === 'WEB' ? '_blank' : undefined"
                  rel="noopener noreferrer"
                >
                  <div class="citation-title">
                    <span class="citation-tag" :class="c.sourceType === 'WEB' ? 'is-web' : 'is-doc'">
                      {{ c.sourceType === 'WEB' ? 'WEB' : 'DOC' }}
                    </span>
                    <span class="citation-name" :title="c.title">{{ c.title }}</span>
                  </div>
                  <div class="citation-snippet">{{ c.snippet }}</div>
                </a>
              </div>
            </div>
          </template>
        </BubbleList>
      </section>

      <footer class="chat-footer">
        <div v-if="requestStatus.phase !== 'idle'" class="status-bar" :class="`status-${requestStatus.phase}`">
          <div class="status-left">
            <span class="status-dot" />
            <span class="status-text">{{ requestStatus.label }}</span>
          </div>
          <span v-if="requestStatus.runId" class="ack-badge">
            ✓ 服务端已签收 · Run #{{ requestStatus.runId.slice(0, 8) }}
            <template v-if="requestStatus.receivedAt"> · {{ requestStatus.receivedAt }}</template>
          </span>
        </div>
        <div class="chat-tools-bar">
          <button
            type="button"
            class="tool-pill"
            :class="{ active: enableWebSearch }"
            @click="enableWebSearch = !enableWebSearch"
          >
            🌐 联网搜索{{ enableWebSearch ? '（已开）' : '' }}
          </button>
          <el-select
            v-model="selectedKbIds"
            multiple
            collapse-tags
            collapse-tags-tooltip
            clearable
            size="small"
            placeholder="挂载知识库（可选）"
            style="width: 190px"
          >
            <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="`${kb.name} (${kb.doc_count}文档)`" :value="kb.id" />
          </el-select>
          <input ref="chatFileInputRef" type="file" accept=".pdf,.md,.txt,.html,.json,.csv,.yaml,.yml" style="display: none" @change="handleChatAttachmentChange" />
          <button type="button" class="tool-pill" :disabled="uploadingAttachment" @click="chatFileInputRef?.click()">
            📎 {{ uploadingAttachment ? '解析中...' : '上传附件' }}
          </button>
          <span v-for="sk in selectedSkills" :key="sk" class="skill-chip">
            ⚡ /{{ sk }}
            <span class="chip-close" @click="removeSelectedSkill(sk)">×</span>
          </span>
          <span v-for="att in pendingAttachments" :key="att.id" class="attachment-chip">
            📄 {{ att.fileName }}
            <span class="chip-close" @click="removePendingAttachment(att.id)">×</span>
          </span>
          <div
            class="token-stats"
            :title="`当前会话累计 Token：总计 ${formatTokenCount(sessionTokens.prompt + sessionTokens.completion)}`"
          >
            <span class="token-item">输入 <strong>{{ formatTokenCount(sessionTokens.prompt) }}</strong></span>
            <span class="token-sep">·</span>
            <span class="token-item">输出 <strong>{{ formatTokenCount(sessionTokens.completion) }}</strong></span>
            <span class="token-sep">·</span>
            <span class="token-item is-cached">缓存 <strong>{{ formatTokenCount(sessionTokens.cached) }}</strong></span>
          </div>
        </div>
        <MentionSender
          ref="mentionSenderRef"
          v-model="inputText"
          :loading="isStreaming"
          :options="skillMentionOptions"
          :filter-option="filterSkillOption"
          :trigger-strings="['/']"
          trigger-popover-placement="top"
          whole
          placeholder="输入你的任务（输入 / 选择已授权技能），按 Enter 发送..."
          @select="handleMentionSelect"
          @submit="handleSend"
          @cancel="handleStop"
        />
      </footer>
    </main>
    <MemoryDrawer ref="memoryDrawerRef" />
  </div>
</template>

<style scoped>
.chat-workspace { flex: 1; min-height: 0; max-height: 100%; display: flex; background: #ffffff; overflow: hidden; }
.session-panel { width: 256px; height: 100%; max-height: 100%; border-right: 1px solid #e5e7eb; padding: 12px; overflow-y: auto; flex-shrink: 0; }
.session-item { display: flex; align-items: center; justify-content: space-between; gap: 6px; padding: 9px 10px; border-radius: 8px; cursor: pointer; margin-bottom: 6px; font-size: 14px; }
.session-item:hover { background: #f3f4f6; }
.session-item.pinned { background: #f8fafc; }
.session-item.active { background: #ecf5ff; color: #409eff; font-weight: 500; }
.session-title { flex: 1; min-width: 0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.pin-mark { margin-right: 4px; font-size: 12px; }
.session-more { flex-shrink: 0; width: 22px; height: 22px; line-height: 20px; text-align: center; border-radius: 4px; color: #6b7280; opacity: 0.45; transition: opacity 0.15s, background 0.15s; }
.session-item:hover .session-more, .session-item.active .session-more { opacity: 1; }
.session-more:hover { background: rgba(0, 0, 0, 0.08); color: #111827; }
.chat-main { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.chat-header { height: 52px; flex-shrink: 0; border-bottom: 1px solid #e5e7eb; padding: 0 20px; display: flex; align-items: center; justify-content: space-between; font-weight: 600; color: #1e293b; }
.chat-header-left { display: flex; align-items: center; gap: 6px; min-width: 0; }
.chat-workspace.is-embedded .session-panel { width: 224px; }
.chat-workspace.is-embedded .chat-header { height: 48px; padding: 0 14px; }
.chat-body { flex: 1; min-height: 0; overflow-y: auto; padding: 20px; }
.thinking-wrapper { margin-bottom: 10px; }
.thinking-trigger { display: inline-flex; align-items: center; gap: 7px; padding: 5px 11px; border-radius: 999px; border: 1px solid #e2e8f0; background: #f8fafc; color: #475569; font-size: 12.5px; cursor: pointer; transition: all 0.15s; }
.thinking-trigger:hover { background: #f1f5f9; border-color: #cbd5e1; color: #1e293b; }
.thinking-trigger.is-thinking .thinking-dot, .thinking-trigger.is-start .thinking-dot { background: #3b82f6; animation: pulse 1.2s infinite; }
.thinking-trigger.is-end .thinking-dot { background: #10b981; }
.thinking-trigger.is-error .thinking-dot { background: #ef4444; }
.thinking-dot { width: 7px; height: 7px; border-radius: 50%; flex-shrink: 0; background: #94a3b8; }
.thinking-chevron { transition: transform 0.2s ease; }
.thinking-trigger.is-expanded .thinking-chevron { transform: rotate(180deg); }
.thinking-drawer { margin-top: 8px; padding: 12px 14px; border-radius: 10px; background: #f8fafc; border: 1px solid #e2e8f0; }
.thinking-divider { height: 1px; background: #e2e8f0; margin: 10px 0; }
.thinking-text { font-size: 13px; color: #64748b; white-space: pre-wrap; word-break: break-word; line-height: 1.6; }
.citation-list { margin-top: 12px; padding-top: 10px; border-top: 1px dashed #e2e8f0; }
.citation-header { font-size: 12px; font-weight: 600; color: #64748b; margin-bottom: 8px; }
.citation-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(220px, 1fr)); gap: 8px; }
.citation-card { display: block; padding: 8px 10px; border-radius: 8px; border: 1px solid #e2e8f0; background: #f8fafc; text-decoration: none; color: inherit; transition: border-color 0.15s; }
.citation-card:hover { border-color: #93c5fd; background: #eff6ff; }
.citation-title { display: flex; align-items: center; gap: 6px; margin-bottom: 4px; }
.citation-tag { font-size: 10px; font-weight: 700; padding: 1px 5px; border-radius: 4px; flex-shrink: 0; }
.citation-tag.is-web { background: #dbeafe; color: #1d4ed8; }
.citation-tag.is-doc { background: #dcfce7; color: #15803d; }
.citation-name { font-size: 12.5px; font-weight: 600; color: #1e293b; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.citation-snippet { font-size: 12px; color: #64748b; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; line-height: 1.45; }
.chat-tools-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 8px; }
.tool-pill { display: inline-flex; align-items: center; gap: 4px; height: 28px; padding: 0 11px; border-radius: 999px; border: 1px solid #d1d5db; background: #ffffff; color: #374151; font-size: 12.5px; cursor: pointer; transition: all 0.15s; }
.tool-pill:hover { border-color: #93c5fd; color: #1d4ed8; }
.tool-pill.active { background: #eff6ff; border-color: #3b82f6; color: #1d4ed8; font-weight: 500; }
.attachment-chip { display: inline-flex; align-items: center; gap: 6px; height: 26px; padding: 0 10px; border-radius: 999px; background: #f1f5f9; color: #334155; font-size: 12px; }
.skill-chip { display: inline-flex; align-items: center; gap: 6px; height: 26px; padding: 0 10px; border-radius: 999px; background: #eef2ff; border: 1px solid #c7d2fe; color: #4338ca; font-size: 12px; font-weight: 500; }
.chip-close { cursor: pointer; font-weight: 700; color: #64748b; }
.chip-close:hover { color: #ef4444; }
.token-stats { margin-left: auto; display: inline-flex; align-items: center; gap: 6px; padding: 3px 10px; border-radius: 999px; background: #f8fafc; border: 1px solid #e2e8f0; font-size: 12px; color: #64748b; font-variant-numeric: tabular-nums; }
.token-item strong { color: #1e293b; font-weight: 600; }
.token-item.is-cached strong { color: #059669; }
.token-sep { color: #cbd5e1; }
.chat-footer { flex-shrink: 0; padding: 12px 20px 20px; border-top: 1px solid #e5e7eb; }
.status-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 8px 12px; margin-bottom: 10px; border-radius: 8px; font-size: 13px; background: #f3f4f6; color: #374151; border: 1px solid #e5e7eb; }
.status-left { display: flex; align-items: center; gap: 8px; min-width: 0; }
.status-text { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.status-dot { width: 8px; height: 8px; border-radius: 50%; flex-shrink: 0; background: #9ca3af; }
.status-sending { background: #fffbeb; border-color: #fde68a; color: #92400e; }
.status-sending .status-dot { background: #f59e0b; animation: pulse 1.2s infinite; }
.status-received, .status-streaming { background: #eff6ff; border-color: #bfdbfe; color: #1d4ed8; }
.status-received .status-dot, .status-streaming .status-dot { background: #3b82f6; animation: pulse 1.2s infinite; }
.status-done { background: #f0fdf4; border-color: #bbf7d0; color: #15803d; }
.status-done .status-dot { background: #22c55e; }
.status-error { background: #fef2f2; border-color: #fecaca; color: #b91c1c; }
.status-error .status-dot { background: #ef4444; }
.ack-badge { flex-shrink: 0; padding: 2px 8px; border-radius: 999px; font-size: 12px; font-weight: 500; background: #dcfce7; color: #166534; }
@keyframes pulse { 0%, 100% { opacity: 1; transform: scale(1); } 50% { opacity: 0.4; transform: scale(0.85); } }
</style>
