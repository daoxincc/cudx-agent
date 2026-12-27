<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { MentionSender } from 'vue-element-plus-x'
import type { KnowledgeBase } from '@/api/kb'
import type { SkillSummary } from '@/api/skills'
import type { PendingAttachmentItem, RequestStatusState, SessionTokenStats } from './types'

const props = defineProps<{
  isStreaming: boolean
  requestStatus: RequestStatusState
  knowledgeBases: KnowledgeBase[]
  authorizedSkills: SkillSummary[]
  selectedSkills: string[]
  pendingAttachments: PendingAttachmentItem[]
  uploadingAttachment: boolean
  sessionTokens: SessionTokenStats
}>()

const inputText = defineModel<string>('inputText', { required: true })
const enableWebSearch = defineModel<boolean>('enableWebSearch', { required: true })
const selectedKbIds = defineModel<string[]>('selectedKbIds', { required: true })

const emit = defineEmits<{
  send: []
  stop: []
  'upload-file': [file: File]
  'add-skill': [skillName: string]
  'remove-skill': [skillName: string]
  'sync-skills': [skills: string[]]
  'remove-attachment': [attachmentId: string]
  'refresh-skills': []
}>()

const chatFileInputRef = ref<HTMLInputElement | null>(null)
const mentionSenderRef = ref<InstanceType<typeof MentionSender> | null>(null)
const { t } = useI18n()
let suppressNextSubmit = false

const skillMentionOptions = computed(() =>
  props.authorizedSkills.map((sk) => ({
    value: sk.name,
    label: `/${sk.name}`,
    description: sk.description || ''
  }))
)

function handleMentionSearch() {
  if (props.authorizedSkills.length === 0) {
    emit('refresh-skills')
  }
}

function handleToggleSkillFromMenu(skillName: string) {
  if (props.selectedSkills.includes(skillName)) {
    handleRemoveSkill(skillName)
  } else {
    emit('add-skill', skillName)
  }
}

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
  if (option?.value) {
    emit('add-skill', option.value)
  }
}

function handleRemoveSkill(name: string) {
  emit('remove-skill', name)
  if (hasSkillMentionInText(inputText.value, name)) {
    const re = new RegExp(`(^|\\s)/${escapeRegExp(name)}(?=\\s|$)\\s?`, 'g')
    inputText.value = inputText.value.replace(re, '$1').replace(/^\s+/, '')
  }
}

watch(inputText, (newVal, oldVal) => {
  if (!oldVal || props.selectedSkills.length === 0) return
  const nextSkills = props.selectedSkills.filter((name) => {
    const wasInInput = hasSkillMentionInText(oldVal, name)
    const stillInInput = hasSkillMentionInText(newVal, name)
    return !(wasInInput && !stillInInput)
  })
  if (nextSkills.length !== props.selectedSkills.length) {
    emit('sync-skills', nextSkills)
  }
})

function handleFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (file) {
    emit('upload-file', file)
  }
  input.value = ''
}

function handleSubmit() {
  if (mentionSenderRef.value?.popoverVisible || suppressNextSubmit) return
  emit('send')
}

function formatTokenCount(n: number): string {
  return (Number(n) || 0).toLocaleString('en-US')
}
</script>

<template>
  <footer class="chat-footer">
    <div
      v-if="requestStatus.phase !== 'idle'"
      class="status-bar"
      :class="`status-${requestStatus.phase}`"
    >
      <div class="status-left">
        <span class="status-dot" />
        <span class="status-text">{{ requestStatus.label }}</span>
      </div>
      <span v-if="requestStatus.runId" class="ack-badge">
        <!-- ✓ 服务端已签收 · Run #{runId} -->
        {{ t('agent.chat.serverAck', { runId: requestStatus.runId.slice(0, 8) }) }}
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
        <!-- 联网搜索 / （已开） -->
        🌐 {{ t('agent.chat.webSearch') }}{{ enableWebSearch ? t('agent.chat.webSearchOn') : '' }}
      </button>

      <!-- 挂载知识库（可选） -->
      <el-select
        v-model="selectedKbIds"
        multiple
        collapse-tags
        collapse-tags-tooltip
        clearable
        size="small"
        :placeholder="t('agent.chat.mountKbPlaceholder')"
        style="width: 190px"
      >
        <!-- {name} ({count}文档) -->
        <el-option
          v-for="kb in knowledgeBases"
          :key="kb.id"
          :label="t('agent.chat.kbDocCount', { name: kb.name, count: kb.doc_count })"
          :value="kb.id"
        />
      </el-select>

      <input
        ref="chatFileInputRef"
        type="file"
        accept=".pdf,.md,.txt,.html,.json,.csv,.yaml,.yml"
        style="display: none"
        @change="handleFileChange"
      />
      <button
        type="button"
        class="tool-pill"
        :disabled="uploadingAttachment"
        @click="chatFileInputRef?.click()"
      >
        <!-- 解析中... / 上传附件 -->
        📎 {{ uploadingAttachment ? t('agent.chat.parsingAttachment') : t('agent.chat.uploadAttachment') }}
      </button>

      <el-dropdown
        v-if="authorizedSkills.length > 0"
        trigger="click"
        placement="top-start"
        @command="handleToggleSkillFromMenu"
      >
        <button type="button" class="tool-pill" :class="{ active: selectedSkills.length > 0 }">
          <!-- 技能 -->
          ⚡ {{ t('agent.chat.skillsLabel') }}{{ selectedSkills.length > 0 ? ` (${selectedSkills.length})` : '' }}
        </button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item
              v-for="sk in authorizedSkills"
              :key="sk.name"
              :command="sk.name"
            >
              <div class="skill-dropdown-item">
                <span class="skill-dropdown-name">
                  {{ selectedSkills.includes(sk.name) ? '✓ ' : '' }}/{{ sk.name }}
                </span>
                <span v-if="sk.description" class="skill-dropdown-desc">{{ sk.description }}</span>
              </div>
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>

      <span v-for="sk in selectedSkills" :key="sk" class="skill-chip">
        ⚡ /{{ sk }}
        <span class="chip-close" @click="handleRemoveSkill(sk)">×</span>
      </span>

      <span v-for="att in pendingAttachments" :key="att.id" class="attachment-chip">
        📄 {{ att.fileName }}
        <span class="chip-close" @click="emit('remove-attachment', att.id)">×</span>
      </span>

      <!-- 当前会话累计 Token：总计 {total} -->
      <div
        class="token-stats"
        :title="t('agent.chat.sessionTokenTitle', { total: formatTokenCount(sessionTokens.prompt + sessionTokens.completion) })"
      >
        <!-- 输入 -->
        <span class="token-item">{{ t('agent.chat.tokenInput') }} <strong>{{ formatTokenCount(sessionTokens.prompt) }}</strong></span>
        <span class="token-sep">·</span>
        <!-- 输出 -->
        <span class="token-item">{{ t('agent.chat.tokenOutput') }} <strong>{{ formatTokenCount(sessionTokens.completion) }}</strong></span>
        <span class="token-sep">·</span>
        <!-- 缓存 -->
        <span class="token-item is-cached">{{ t('agent.chat.tokenCached') }} <strong>{{ formatTokenCount(sessionTokens.cached) }}</strong></span>
      </div>
    </div>

    <!-- 输入你的任务（输入 / 选择已授权技能），按 Enter 发送... -->
    <MentionSender
      ref="mentionSenderRef"
      v-model="inputText"
      :loading="isStreaming"
      :options="skillMentionOptions"
      :filter-option="filterSkillOption"
      :trigger-strings="['/']"
      trigger-popover-placement="top"
      whole
      :placeholder="t('agent.chat.inputPlaceholder')"
      @search="handleMentionSearch"
      @select="handleMentionSelect"
      @submit="handleSubmit"
      @cancel="emit('stop')"
    >
      <template #trigger-label="{ item }">
        <div class="mention-skill-option">
          <span class="mention-skill-name">/{{ item.value }}</span>
          <span v-if="item.description" class="mention-skill-desc">{{ item.description }}</span>
        </div>
      </template>
    </MentionSender>
  </footer>
</template>

<style scoped>
.chat-footer {
  flex-shrink: 0;
  padding: 12px 20px 20px;
  border-top: 1px solid var(--cudx-border-light);
}

.chat-tools-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
}

.tool-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 11px;
  border-radius: 999px;
  border: 1px solid var(--cudx-border-strong);
  background: var(--cudx-bg-surface);
  color: var(--cudx-text-regular);
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.15s;
}

.tool-pill:hover {
  border-color: var(--cudx-accent-border);
  color: var(--cudx-accent-text);
}

.tool-pill.active {
  background: var(--cudx-accent-bg);
  border-color: var(--el-color-primary);
  color: var(--cudx-accent-text);
  font-weight: 500;
}

.attachment-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 26px;
  padding: 0 10px;
  border-radius: 999px;
  background: var(--cudx-bg-muted);
  color: var(--cudx-text-regular);
  font-size: 12px;
}

.skill-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 26px;
  padding: 0 10px;
  border-radius: 999px;
  background: var(--cudx-indigo-bg);
  border: 1px solid var(--cudx-indigo-border);
  color: var(--cudx-indigo-text);
  font-size: 12px;
  font-weight: 500;
}

.chip-close {
  cursor: pointer;
  font-weight: 700;
  color: var(--cudx-text-muted);
}

.chip-close:hover {
  color: var(--cudx-danger-text);
}

.token-stats {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  font-size: 12px;
  color: var(--cudx-text-muted);
  font-variant-numeric: tabular-nums;
}

.token-item strong {
  color: var(--cudx-text-heading);
  font-weight: 600;
}

.token-item.is-cached strong {
  color: var(--cudx-success-text);
}

.token-sep {
  color: var(--cudx-border-strong);
}

.status-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 12px;
  margin-bottom: 10px;
  border-radius: 8px;
  font-size: 13px;
  background: var(--cudx-bg-muted);
  color: var(--cudx-text-regular);
  border: 1px solid var(--cudx-border-light);
}

.status-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.status-text {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
  background: var(--cudx-text-placeholder);
}

.status-sending {
  background: var(--cudx-warning-bg);
  border-color: var(--cudx-warning-border);
  color: var(--cudx-warning-text);
}

.status-sending .status-dot {
  background: var(--el-color-warning);
  animation: pulse 1.2s infinite;
}

.status-received,
.status-streaming {
  background: var(--cudx-accent-bg);
  border-color: var(--cudx-accent-border);
  color: var(--cudx-accent-text);
}

.status-received .status-dot,
.status-streaming .status-dot {
  background: var(--el-color-primary);
  animation: pulse 1.2s infinite;
}

.status-done {
  background: var(--cudx-success-bg);
  border-color: var(--cudx-success-border);
  color: var(--cudx-success-text);
}

.status-done .status-dot {
  background: var(--el-color-success);
}

.status-error {
  background: var(--cudx-danger-bg);
  border-color: var(--cudx-danger-border);
  color: var(--cudx-danger-text);
}

.status-error .status-dot {
  background: var(--el-color-danger);
}

.ack-badge {
  flex-shrink: 0;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 500;
  background: var(--cudx-success-bg);
  color: var(--cudx-success-text);
}

@keyframes pulse {
  0%,
  100% {
    opacity: 1;
    transform: scale(1);
  }
  50% {
    opacity: 0.4;
    transform: scale(0.85);
  }
}

.skill-dropdown-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  max-width: 280px;
  line-height: 1.35;
}

.skill-dropdown-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.skill-dropdown-desc {
  font-size: 11.5px;
  color: var(--cudx-text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
</style>

<style>
/* 修复 vue-element-plus-x 内置独立 ElTooltip z-index 低于宿主 el-drawer 导致 / 技能面板被遮挡的问题 */
.el-mention__popper.el-popper {
  z-index: 9999 !important;
}

.mention-skill-option {
  display: flex;
  align-items: center;
  gap: 10px;
  max-width: 360px;
}

.mention-skill-name {
  font-weight: 600;
  color: var(--cudx-text-heading);
  flex-shrink: 0;
}

.mention-skill-desc {
  font-size: 12px;
  color: var(--cudx-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
