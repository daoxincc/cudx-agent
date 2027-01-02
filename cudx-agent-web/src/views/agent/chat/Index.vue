<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { chatApi, type ChatSession } from '@/api/chat'
import { fileApi } from '@/api/file'
import { showApiError } from '@/utils/http'
import { isUserCancelError, logWarn, withFallback } from '@/utils/errorLog'
import { kbApi, type KnowledgeBase } from '@/api/kb'
import { modelApi, type ModelDefinition } from '@/api/model'
import { skillsApi, type SkillSummary } from '@/api/skills'
import { agentAppApi, type AgentAppItem } from '@/api/agentApp'
import { useChatDrawerStore } from '@/stores/chatDrawer'
import MemoryDrawer from './MemoryDrawer.vue'
import ChatSessionSidebar from './ChatSessionSidebar.vue'
import ChatHeaderBar from './ChatHeaderBar.vue'
import ChatMessageFeed from './ChatMessageFeed.vue'
import ChatInputArea from './ChatInputArea.vue'
import { mapHistoryMessages } from './chatMessageMapper'
import { useChatStream } from './useChatStream'
import type { ChatMessageItem, PendingAttachmentItem, SessionTokenStats } from './types'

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
const messages = ref<ChatMessageItem[]>([])
const sessionTokens = reactive<SessionTokenStats>({ prompt: 0, completion: 0, cached: 0 })
const enableWebSearch = shallowRef(false)
const knowledgeBases = ref<KnowledgeBase[]>([])
const selectedKbIds = ref<string[]>([])
const authorizedSkills = ref<SkillSummary[]>([])
const selectedSkills = ref<string[]>([])
const pendingAttachments = ref<PendingAttachmentItem[]>([])
const uploadingAttachment = shallowRef(false)

const chatModels = computed(() =>
  models.value.filter((m) => m.enabled !== false && (!m.model_type || m.model_type === 'CHAT'))
)

function setSessionTokens(prompt = 0, completion = 0, cached = 0) {
  sessionTokens.prompt = Number(prompt) || 0
  sessionTokens.completion = Number(completion) || 0
  sessionTokens.cached = Number(cached) || 0
}

const { isStreaming, requestStatus, resetRequestStatus, sendMessage, stopStreaming } = useChatStream({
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
  onResyncSession: (sessionId) => {
    void selectSession(sessionId)
  }
})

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
  messages.value = mapHistoryMessages(list)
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
  await sendMessage(text)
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
        @stop="stopStreaming"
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
