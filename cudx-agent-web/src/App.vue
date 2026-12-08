<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { BubbleList, Sender, ThoughtChain } from 'vue-element-plus-x'
import {
  api,
  streamChat,
  type ChatSession,
  type CitationItem,
  type DocumentFile,
  type KnowledgeBase,
  type ModelDefinition,
  type ModelProvider
} from './api/client'

type NavTab = 'chat' | 'kb' | 'models'
const activeTab = ref<NavTab>('chat')

const LAST_MODEL_STORAGE_KEY = 'cudx_agent_last_model_id'

const sessions = ref<ChatSession[]>([])
const currentSessionId = ref<string | null>(null)
const models = ref<ModelDefinition[]>([])
const providers = ref<ModelProvider[]>([])
const selectedModelId = ref<string | null>(null)

// 对话下拉框仅展示已启用的 CHAT 模型，过滤掉 EMBEDDING / RERANK 等非对话模型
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
  return defaultModel ? defaultModel.id : list[0].id
}

async function handleModelChange(modelId: string) {
  if (!modelId) return
  localStorage.setItem(LAST_MODEL_STORAGE_KEY, modelId)
  if (currentSessionId.value) {
    const target = sessions.value.find((s) => s.id === currentSessionId.value)
    if (target) target.model_definition_id = modelId
    await api.updateSessionModel(currentSessionId.value, modelId).catch(() => {})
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
const pendingAttachments = ref<Array<{ id: string; fileName: string; chunkCount: number }>>([])
const uploadingAttachment = ref(false)
const chatFileInputRef = ref<HTMLInputElement | null>(null)

const activeKbId = ref<string | null>(null)
const kbDocs = ref<DocumentFile[]>([])
const kbForm = reactive({ name: '', description: '', chunkSize: 800 })
const kbUploading = ref(false)
const kbFileInputRef = ref<HTMLInputElement | null>(null)
const ragTestQuery = ref('')
const ragTestResults = ref<CitationItem[]>([])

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

const providerForm = reactive({
  name: '',
  providerType: 'OPENAI_COMPATIBLE',
  baseUrl: 'https://api.openai.com',
  apiKey: ''
})

const modelForm = reactive({
  providerId: '',
  modelName: '',
  displayName: '',
  modelType: 'CHAT',
  supportsToolCalling: true,
  supportsThinking: false,
  isDefault: false
})

async function loadInitialData() {
  try {
    const [mList, pList, sList] = await Promise.all([api.listModels(), api.listProviders(), api.listSessions()])
    models.value = mList
    providers.value = pList
    sessions.value = sList
    // 知识库服务未启动时不阻塞主对话加载
    api.listKbs().then((list) => {
      knowledgeBases.value = list
      if (!activeKbId.value && list.length > 0) {
        selectKb(list[0].id)
      }
    }).catch(() => {})
    const stillValid = selectedModelId.value && chatModels.value.some((m) => m.id === selectedModelId.value)
    if (!stillValid) {
      selectedModelId.value = resolvePreferredChatModelId()
    }
    if (!modelForm.providerId && pList.length > 0) {
      modelForm.providerId = pList[0].id
    }
  } catch (e: any) {
    ElMessage.warning(`后端暂未就绪: ${e.message}`)
  }
}

async function selectSession(id: string) {
  currentSessionId.value = id
  resetRequestStatus()
  // 切换会话时自动恢复该会话绑定的模型与累计 Token 统计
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
  const list = await api.listMessages(id)
  messages.value = list.map((m: any) => ({
    key: m.id,
    role: m.role === 'USER' ? 'user' : 'assistant',
    placement: m.role === 'USER' ? 'end' : 'start',
    content: m.content || '',
    isMarkdown: m.role !== 'USER',
    thinkingContent: m.thinking_content || '',
    thinkingStatus: 'end' as ThinkingUiStatus,
    thinkingExpanded: false
  }))
}

async function createNewSession() {
  currentSessionId.value = null
  messages.value = []
  resetRequestStatus()
  setSessionTokens(0, 0, 0)
  selectedModelId.value = resolvePreferredChatModelId()
}

async function refreshSessions() {
  sessions.value = await api.listSessions()
}

async function handleTogglePin(session: ChatSession) {
  const nextPinned = !session.is_pinned
  await api.updateSession(session.id, { pinned: nextPinned })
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
    await api.updateSession(session.id, { title: value.trim() })
    await refreshSessions()
    ElMessage.success('会话已重命名')
  } catch {
    // 用户取消重命名
  }
}

async function handleDeleteSession(session: ChatSession) {
  try {
    await ElMessageBox.confirm(`确定要删除会话「${session.title}」吗？删除后聊天记录不可恢复。`, '删除会话', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning'
    })
    await api.deleteSession(session.id)
    if (currentSessionId.value === session.id) {
      await createNewSession()
    }
    await refreshSessions()
    ElMessage.success('会话已删除')
  } catch {
    // 用户取消删除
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

  abortController = new AbortController()
  try {
    await streamChat(
      {
        sessionId: currentSessionId.value,
        message: text,
        modelId: selectedModelId.value,
        enableWebSearch: enableWebSearch.value,
        knowledgeBaseIds: selectedKbIds.value,
        attachmentDocIds: attachmentIds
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
            api.listSessions().then((s) => (sessions.value = s))
          }
        } else if (event === 'meta') {
          currentRunId.value = data.runId
          if (!requestStatus.runId && data.runId) {
            requestStatus.runId = data.runId
          }
          if (!currentSessionId.value && data.sessionId) {
            currentSessionId.value = data.sessionId
            api.listSessions().then((s) => (sessions.value = s))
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
          if (data.sessionPromptTokens !== undefined || data.sessionCompletionTokens !== undefined || data.sessionCachedTokens !== undefined) {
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
    if (e.name === 'AbortError') {
      requestStatus.phase = 'cancelled'
      requestStatus.label = '已手动中止生成'
    } else {
      requestStatus.phase = 'error'
      requestStatus.label = `请求异常: ${e.message}`
      ElMessage.error(e.message)
    }
  } finally {
    assistantMsg.loading = false
    isStreaming.value = false
    currentRunId.value = null
  }
}

async function handleStop() {
  if (currentRunId.value) {
    await api.cancelRun(currentRunId.value).catch(() => {})
  }
  abortController?.abort()
  isStreaming.value = false
  requestStatus.phase = 'cancelled'
  requestStatus.label = '已手动中止生成'
}

async function handleAddProvider() {
  if (!providerForm.name || !providerForm.baseUrl) return ElMessage.warning('请填写名称和 Base URL')
  await api.createProvider({ ...providerForm })
  ElMessage.success('模型供应商已添加')
  providerForm.name = ''
  providerForm.apiKey = ''
  await loadInitialData()
}

async function handleSyncOllama(id: string) {
  const synced = await api.syncOllama(id)
  ElMessage.success(`已同步 ${synced.length} 个本地 Ollama 模型`)
  await loadInitialData()
}

async function handleAddModel() {
  if (!modelForm.providerId || !modelForm.modelName) return ElMessage.warning('请选择供应商并填写模型名')
  await api.createModel({ ...modelForm })
  ElMessage.success('模型已添加')
  modelForm.modelName = ''
  modelForm.displayName = ''
  await loadInitialData()
}

async function refreshKbs() {
  knowledgeBases.value = await api.listKbs()
}

async function selectKb(id: string) {
  activeKbId.value = id
  kbDocs.value = await api.listKbDocs(id)
}

async function handleCreateKb() {
  if (!kbForm.name.trim()) return ElMessage.warning('请填写知识库名称')
  const created = await api.createKb({ name: kbForm.name.trim(), description: kbForm.description.trim(), chunkSize: kbForm.chunkSize })
  kbForm.name = ''
  kbForm.description = ''
  await refreshKbs()
  await selectKb(created.id)
  ElMessage.success('知识库已创建')
}

async function handleDeleteKb(id: string) {
  await api.deleteKb(id)
  if (activeKbId.value === id) {
    activeKbId.value = null
    kbDocs.value = []
  }
  selectedKbIds.value = selectedKbIds.value.filter((x) => x !== id)
  await refreshKbs()
  ElMessage.success('知识库已删除')
}

async function handleKbFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file || !activeKbId.value) return
  kbUploading.value = true
  try {
    const res = await api.uploadDoc(file, activeKbId.value, null)
    ElMessage.success(`已解析入库「${res.fileName}」，共 ${res.chunkCount} 个切片`)
    await Promise.all([refreshKbs(), selectKb(activeKbId.value)])
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    kbUploading.value = false
    input.value = ''
  }
}

async function handleDeleteDoc(docId: string) {
  await api.deleteDoc(docId)
  if (activeKbId.value) {
    await Promise.all([refreshKbs(), selectKb(activeKbId.value)])
  }
  ElMessage.success('文档已删除')
}

async function handleRagTest() {
  if (!ragTestQuery.value.trim()) return
  ragTestResults.value = await api.searchDocs(ragTestQuery.value.trim(), activeKbId.value ? [activeKbId.value] : undefined)
}

async function handleChatAttachmentChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  uploadingAttachment.value = true
  try {
    const res = await api.uploadDoc(file, null, currentSessionId.value)
    pendingAttachments.value.push({ id: res.id, fileName: res.fileName, chunkCount: res.chunkCount })
    ElMessage.success(`附件「${res.fileName}」已解析就绪（${res.chunkCount} 切片）`)
  } catch (err: any) {
    ElMessage.error(`附件上传失败（请确认 cudx-retrieval-service 已启动）: ${err.message}`)
  } finally {
    uploadingAttachment.value = false
    input.value = ''
  }
}

function removePendingAttachment(id: string) {
  pendingAttachments.value = pendingAttachments.value.filter((a) => a.id !== id)
}

onMounted(loadInitialData)
</script>

<template>
  <div class="layout">
    <aside class="nav-rail">
      <div class="brand">CUDX</div>
      <el-button :type="activeTab === 'chat' ? 'primary' : 'default'" text @click="activeTab = 'chat'">对话</el-button>
      <el-button :type="activeTab === 'kb' ? 'primary' : 'default'" text @click="activeTab = 'kb'; refreshKbs().catch(() => {})">知识库</el-button>
      <el-button :type="activeTab === 'models' ? 'primary' : 'default'" text @click="activeTab = 'models'">模型</el-button>
    </aside>

    <template v-if="activeTab === 'chat'">
      <aside class="session-panel">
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
          <span>通用自主 Agent 工作台</span>
          <el-select v-model="selectedModelId" placeholder="选择对话模型" style="width: 280px" @change="handleModelChange">
            <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name} [${m.provider_type}]`" :value="m.id" />
          </el-select>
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
              style="width: 220px"
            >
              <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="`${kb.name} (${kb.doc_count}文档)`" :value="kb.id" />
            </el-select>
            <input ref="chatFileInputRef" type="file" accept=".pdf,.md,.txt,.html,.json,.csv,.yaml,.yml" style="display: none" @change="handleChatAttachmentChange" />
            <button type="button" class="tool-pill" :disabled="uploadingAttachment" @click="chatFileInputRef?.click()">
              📎 {{ uploadingAttachment ? '解析中...' : '上传附件' }}
            </button>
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
          <Sender
            v-model="inputText"
            :loading="isStreaming"
            placeholder="输入你的任务，按 Enter 发送..."
            @submit="handleSend"
            @cancel="handleStop"
          />
        </footer>
      </main>
    </template>

    <main v-else-if="activeTab === 'kb'" class="models-main">
      <h2>私有化知识库（Hybrid RAG：pgvector + 全文混合检索）</h2>
      <el-form :inline="true" :model="kbForm" style="margin-bottom: 16px">
        <el-form-item label="知识库名称"><el-input v-model="kbForm.name" placeholder="如 产品文档 / 技术规范" /></el-form-item>
        <el-form-item label="描述"><el-input v-model="kbForm.description" placeholder="可选描述" style="width: 220px" /></el-form-item>
        <el-form-item label="切片大小"><el-input-number v-model="kbForm.chunkSize" :min="200" :max="4000" :step="100" /></el-form-item>
        <el-form-item><el-button type="primary" @click="handleCreateKb">新建知识库</el-button></el-form-item>
      </el-form>

      <div class="kb-grid">
        <div class="kb-sidebar">
          <div
            v-for="kb in knowledgeBases"
            :key="kb.id"
            class="kb-item"
            :class="{ active: kb.id === activeKbId }"
            @click="selectKb(kb.id)"
          >
            <div>
              <div class="kb-name">{{ kb.name }}</div>
              <div class="kb-meta">{{ kb.doc_count }} 篇文档 · {{ kb.total_chunks }} 个切片</div>
            </div>
            <el-button size="small" type="danger" text @click.stop="handleDeleteKb(kb.id)">删除</el-button>
          </div>
          <div v-if="knowledgeBases.length === 0" class="kb-empty">暂无知识库，请先新建或确认 cudx-retrieval-service (8093) 已启动</div>
        </div>

        <div class="kb-content">
          <div v-if="activeKbId" style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px">
            <strong>文档清单（支持 PDF / Markdown / TXT / HTML / 代码文件）</strong>
            <div>
              <input ref="kbFileInputRef" type="file" accept=".pdf,.md,.txt,.html,.json,.csv,.yaml,.yml,.java,.py,.ts" style="display: none" @change="handleKbFileChange" />
              <el-button type="primary" :loading="kbUploading" @click="kbFileInputRef?.click()">上传文档并索引</el-button>
            </div>
          </div>
          <el-table v-if="activeKbId" :data="kbDocs" border style="margin-bottom: 20px">
            <el-table-column prop="file_name" label="文件名" />
            <el-table-column prop="file_type" label="类型" width="90" />
            <el-table-column prop="parse_status" label="状态" width="100" />
            <el-table-column prop="chunk_count" label="切片数" width="90" />
            <el-table-column label="操作" width="100">
              <template #default="{ row }">
                <el-button size="small" type="danger" text @click="handleDeleteDoc(row.id)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>

          <div v-if="activeKbId" class="rag-test-box">
            <h4>Hybrid RAG 召回调试</h4>
            <div style="display: flex; gap: 8px; margin-bottom: 12px">
              <el-input v-model="ragTestQuery" placeholder="输入测试问题验证向量 + 关键词混合召回..." @keyup.enter="handleRagTest" />
              <el-button type="primary" @click="handleRagTest">检索测试</el-button>
            </div>
            <div v-for="r in ragTestResults" :key="r.id" class="rag-hit">
              <div class="rag-hit-head">
                <strong>{{ r.title }}</strong>
                <span>RRF Score: {{ r.score }}</span>
              </div>
              <div class="rag-hit-body">{{ r.snippet }}</div>
            </div>
          </div>
        </div>
      </div>
    </main>

    <main v-else class="models-main">
      <h2>模型供应商管理（OpenAI 兼容 / 本地 Ollama）</h2>
      <el-form :inline="true" :model="providerForm" style="margin-bottom: 16px">
        <el-form-item label="名称"><el-input v-model="providerForm.name" placeholder="如 DeepSeek / Local Ollama" /></el-form-item>
        <el-form-item label="类型">
          <el-select v-model="providerForm.providerType" style="width: 180px">
            <el-option label="OpenAI 兼容" value="OPENAI_COMPATIBLE" />
            <el-option label="本地 Ollama" value="OLLAMA" />
          </el-select>
        </el-form-item>
        <el-form-item label="Base URL"><el-input v-model="providerForm.baseUrl" style="width: 240px" /></el-form-item>
        <el-form-item label="API Key"><el-input v-model="providerForm.apiKey" type="password" show-password /></el-form-item>
        <el-form-item><el-button type="primary" @click="handleAddProvider">新增供应商</el-button></el-form-item>
      </el-form>

      <el-table :data="providers" border style="margin-bottom: 24px">
        <el-table-column prop="name" label="名称" />
        <el-table-column prop="provider_type" label="类型" width="180" />
        <el-table-column prop="base_url" label="Base URL" />
        <el-table-column label="操作" width="220">
          <template #default="{ row }">
            <el-button v-if="row.provider_type === 'OLLAMA'" size="small" type="success" @click="handleSyncOllama(row.id)">
              同步本地模型
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <h3>已配置模型清单</h3>
      <el-form :inline="true" :model="modelForm" style="margin-bottom: 16px">
        <el-form-item label="供应商">
          <el-select v-model="modelForm.providerId" style="width: 180px">
            <el-option v-for="p in providers" :key="p.id" :label="p.name" :value="p.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="Model ID"><el-input v-model="modelForm.modelName" placeholder="如 gpt-4o / qwen2.5:7b" /></el-form-item>
        <el-form-item label="显示名"><el-input v-model="modelForm.displayName" placeholder="展示名称" /></el-form-item>
        <el-form-item><el-button type="primary" @click="handleAddModel">添加模型</el-button></el-form-item>
      </el-form>

      <el-table :data="models" border>
        <el-table-column prop="display_name" label="显示名" />
        <el-table-column prop="model_name" label="Model ID" />
        <el-table-column prop="model_type" label="用途" width="120" />
        <el-table-column prop="provider_name" label="供应商" />
        <el-table-column prop="provider_type" label="协议类型" width="180" />
      </el-table>
    </main>
  </div>
</template>

<style scoped>
.layout { display: flex; height: 100vh; font-family: system-ui, -apple-system, sans-serif; }
.nav-rail { width: 72px; border-right: 1px solid #e5e7eb; display: flex; flex-direction: column; align-items: center; padding: 16px 8px; gap: 12px; background: #f9fafb; }
.brand { font-weight: 700; font-size: 15px; margin-bottom: 12px; color: #409eff; }
.session-panel { width: 256px; border-right: 1px solid #e5e7eb; padding: 12px; overflow-y: auto; }
.session-item { display: flex; align-items: center; justify-content: space-between; gap: 6px; padding: 9px 10px; border-radius: 8px; cursor: pointer; margin-bottom: 6px; font-size: 14px; }
.session-item:hover { background: #f3f4f6; }
.session-item.pinned { background: #f8fafc; }
.session-item.active { background: #ecf5ff; color: #409eff; font-weight: 500; }
.session-title { flex: 1; min-width: 0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.pin-mark { margin-right: 4px; font-size: 12px; }
.session-more { flex-shrink: 0; width: 22px; height: 22px; line-height: 20px; text-align: center; border-radius: 4px; color: #6b7280; opacity: 0.45; transition: opacity 0.15s, background 0.15s; }
.session-item:hover .session-more, .session-item.active .session-more { opacity: 1; }
.session-more:hover { background: rgba(0, 0, 0, 0.08); color: #111827; }
.chat-main { flex: 1; display: flex; flex-direction: column; min-width: 0; }
.chat-header { height: 56px; border-bottom: 1px solid #e5e7eb; padding: 0 20px; display: flex; align-items: center; justify-content: space-between; font-weight: 600; }
.chat-body { flex: 1; padding: 20px; overflow-y: auto; }
.thinking-wrapper { margin-bottom: 10px; max-width: 100%; }
.thinking-trigger { display: inline-flex; align-items: center; gap: 7px; height: 30px; padding: 0 12px; border-radius: 999px; border: 1px solid #e2e8f0; background: #f8fafc; color: #475569; font-size: 12.5px; font-weight: 500; cursor: pointer; transition: all 0.18s ease; user-select: none; }
.thinking-trigger:hover { background: #f1f5f9; border-color: #cbd5e1; color: #1e293b; }
.thinking-trigger.is-thinking, .thinking-trigger.is-start { background: #eff6ff; border-color: #bfdbfe; color: #1d4ed8; }
.thinking-trigger.is-error { background: #fef2f2; border-color: #fecaca; color: #b91c1c; }
.thinking-dot { width: 7px; height: 7px; border-radius: 50%; flex-shrink: 0; background: #22c55e; }
.thinking-trigger.is-thinking .thinking-dot, .thinking-trigger.is-start .thinking-dot { background: #3b82f6; animation: pulse 1.2s infinite; }
.thinking-trigger.is-error .thinking-dot { background: #ef4444; }
.thinking-chevron { color: currentColor; opacity: 0.75; transition: transform 0.2s ease; }
.thinking-trigger.is-expanded .thinking-chevron { transform: rotate(180deg); }
.thinking-drawer { margin-top: 8px; padding: 12px 14px; border-radius: 10px; background: #f8fafc; border: 1px solid #e2e8f0; border-left: 3px solid #94a3b8; }
.thinking-divider { height: 1px; background: #e2e8f0; margin: 10px 0; }
.thinking-text { white-space: pre-wrap; word-break: break-word; font-size: 13px; line-height: 1.65; color: #475569; }
.citation-list { margin-top: 10px; }
.citation-header { font-size: 12px; font-weight: 600; color: #64748b; margin-bottom: 6px; }
.citation-grid { display: flex; flex-wrap: wrap; gap: 8px; }
.citation-card { display: block; width: 240px; padding: 8px 10px; border-radius: 8px; border: 1px solid #e2e8f0; background: #ffffff; text-decoration: none; color: inherit; transition: border-color 0.15s, box-shadow 0.15s; }
.citation-card:hover { border-color: #93c5fd; box-shadow: 0 2px 6px rgba(59, 130, 246, 0.08); }
.citation-title { display: flex; align-items: center; gap: 6px; font-size: 12.5px; font-weight: 600; color: #1e293b; margin-bottom: 4px; }
.citation-name { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.citation-tag { flex-shrink: 0; font-size: 10px; padding: 1px 5px; border-radius: 4px; font-weight: 600; }
.citation-tag.is-web { background: #dbeafe; color: #1d4ed8; }
.citation-tag.is-doc { background: #dcfce7; color: #15803d; }
.citation-snippet { font-size: 12px; color: #64748b; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; line-height: 1.45; }
.chat-tools-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 8px; }
.tool-pill { display: inline-flex; align-items: center; gap: 4px; height: 28px; padding: 0 11px; border-radius: 999px; border: 1px solid #d1d5db; background: #ffffff; color: #374151; font-size: 12.5px; cursor: pointer; transition: all 0.15s; }
.tool-pill:hover { border-color: #93c5fd; color: #1d4ed8; }
.tool-pill.active { background: #eff6ff; border-color: #3b82f6; color: #1d4ed8; font-weight: 500; }
.attachment-chip { display: inline-flex; align-items: center; gap: 6px; height: 26px; padding: 0 10px; border-radius: 999px; background: #f1f5f9; color: #334155; font-size: 12px; }
.chip-close { cursor: pointer; font-weight: 700; color: #64748b; }
.chip-close:hover { color: #ef4444; }
.token-stats { margin-left: auto; display: inline-flex; align-items: center; gap: 6px; padding: 3px 10px; border-radius: 999px; background: #f8fafc; border: 1px solid #e2e8f0; font-size: 12px; color: #64748b; font-variant-numeric: tabular-nums; }
.token-item strong { color: #1e293b; font-weight: 600; }
.token-item.is-cached strong { color: #059669; }
.token-sep { color: #cbd5e1; }
.kb-grid { display: flex; gap: 20px; align-items: flex-start; }
.kb-sidebar { width: 260px; flex-shrink: 0; display: flex; flex-direction: column; gap: 8px; }
.kb-item { display: flex; align-items: center; justify-content: space-between; padding: 10px 12px; border-radius: 8px; border: 1px solid #e5e7eb; cursor: pointer; background: #fff; }
.kb-item.active { border-color: #409eff; background: #ecf5ff; }
.kb-name { font-weight: 600; font-size: 14px; color: #111827; }
.kb-meta { font-size: 12px; color: #6b7280; margin-top: 2px; }
.kb-empty { font-size: 13px; color: #9ca3af; padding: 16px 0; }
.kb-content { flex: 1; min-width: 0; }
.rag-test-box { padding: 14px; border-radius: 10px; background: #f8fafc; border: 1px solid #e2e8f0; }
.rag-hit { padding: 10px; border-radius: 8px; background: #fff; border: 1px solid #e5e7eb; margin-bottom: 8px; }
.rag-hit-head { display: flex; justify-content: space-between; font-size: 12.5px; color: #334155; margin-bottom: 4px; }
.rag-hit-body { font-size: 12.5px; color: #475569; white-space: pre-wrap; line-height: 1.5; }
.chat-footer { padding: 12px 20px 20px; border-top: 1px solid #e5e7eb; }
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
.models-main { flex: 1; padding: 24px; overflow-y: auto; }
</style>
