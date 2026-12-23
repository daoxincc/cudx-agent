<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { MentionSender } from 'vue-element-plus-x'
import type { KnowledgeBase } from '../../../api/kb'
import type { SkillSummary } from '../../../api/skills'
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
}>()

const chatFileInputRef = ref<HTMLInputElement | null>(null)
const mentionSenderRef = ref<InstanceType<typeof MentionSender> | null>(null)
let suppressNextSubmit = false

const skillMentionOptions = computed(() =>
  props.authorizedSkills.map((sk) => ({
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
        <el-option
          v-for="kb in knowledgeBases"
          :key="kb.id"
          :label="`${kb.name} (${kb.doc_count}文档)`"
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
        📎 {{ uploadingAttachment ? '解析中...' : '上传附件' }}
      </button>

      <span v-for="sk in selectedSkills" :key="sk" class="skill-chip">
        ⚡ /{{ sk }}
        <span class="chip-close" @click="handleRemoveSkill(sk)">×</span>
      </span>

      <span v-for="att in pendingAttachments" :key="att.id" class="attachment-chip">
        📄 {{ att.fileName }}
        <span class="chip-close" @click="emit('remove-attachment', att.id)">×</span>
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
      @submit="handleSubmit"
      @cancel="emit('stop')"
    />
  </footer>
</template>

<style scoped>
.chat-footer {
  flex-shrink: 0;
  padding: 12px 20px 20px;
  border-top: 1px solid #e5e7eb;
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
  border: 1px solid #d1d5db;
  background: #ffffff;
  color: #374151;
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.15s;
}

.tool-pill:hover {
  border-color: #93c5fd;
  color: #1d4ed8;
}

.tool-pill.active {
  background: #eff6ff;
  border-color: #3b82f6;
  color: #1d4ed8;
  font-weight: 500;
}

.attachment-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 26px;
  padding: 0 10px;
  border-radius: 999px;
  background: #f1f5f9;
  color: #334155;
  font-size: 12px;
}

.skill-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 26px;
  padding: 0 10px;
  border-radius: 999px;
  background: #eef2ff;
  border: 1px solid #c7d2fe;
  color: #4338ca;
  font-size: 12px;
  font-weight: 500;
}

.chip-close {
  cursor: pointer;
  font-weight: 700;
  color: #64748b;
}

.chip-close:hover {
  color: #ef4444;
}

.token-stats {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border-radius: 999px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  font-size: 12px;
  color: #64748b;
  font-variant-numeric: tabular-nums;
}

.token-item strong {
  color: #1e293b;
  font-weight: 600;
}

.token-item.is-cached strong {
  color: #059669;
}

.token-sep {
  color: #cbd5e1;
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
  background: #f3f4f6;
  color: #374151;
  border: 1px solid #e5e7eb;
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
  background: #9ca3af;
}

.status-sending {
  background: #fffbeb;
  border-color: #fde68a;
  color: #92400e;
}

.status-sending .status-dot {
  background: #f59e0b;
  animation: pulse 1.2s infinite;
}

.status-received,
.status-streaming {
  background: #eff6ff;
  border-color: #bfdbfe;
  color: #1d4ed8;
}

.status-received .status-dot,
.status-streaming .status-dot {
  background: #3b82f6;
  animation: pulse 1.2s infinite;
}

.status-done {
  background: #f0fdf4;
  border-color: #bbf7d0;
  color: #15803d;
}

.status-done .status-dot {
  background: #22c55e;
}

.status-error {
  background: #fef2f2;
  border-color: #fecaca;
  color: #b91c1c;
}

.status-error .status-dot {
  background: #ef4444;
}

.ack-badge {
  flex-shrink: 0;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 500;
  background: #dcfce7;
  color: #166534;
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
</style>
