<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { BubbleList, ThoughtChain } from 'vue-element-plus-x'
import type { ChatMessageItem } from './types'

defineProps<{
  messages: ChatMessageItem[]
}>()

const emit = defineEmits<{
  'toggle-thinking': [item: ChatMessageItem]
}>()

const { t } = useI18n()

function getThinkingTriggerLabel(item: ChatMessageItem): string {
  const hasThinking = Boolean(item.thinkingContent && item.thinkingContent.trim())
  const stepCount = item.thoughtSteps?.length || 0
  if (item.thinkingStatus === 'error') {
    // 处理出现异常
    return t('agent.chat.thinkingError')
  }
  if (item.thinkingStatus === 'thinking' || item.thinkingStatus === 'start') {
    // 深度思考中... / 正在调度与处理...
    return hasThinking ? t('agent.chat.thinkingDeep') : t('agent.chat.thinkingDispatching')
  }
  if (hasThinking && stepCount > 0) {
    // 已深度思考 · {count} 个执行步骤
    return t('agent.chat.thoughtWithSteps', { count: stepCount })
  }
  if (hasThinking) {
    // 已深度思考
    return t('agent.chat.thoughtDone')
  }
  // 执行过程 · {count} 步
  return t('agent.chat.execSteps', { count: stepCount })
}
</script>

<template>
  <section class="chat-body">
    <BubbleList :list="messages">
      <template #header="{ item }">
        <div
          v-if="
            item.role === 'assistant' &&
            ((item.thinkingContent && item.thinkingContent.trim()) ||
              (item.thoughtSteps && item.thoughtSteps.length > 0))
          "
          class="thinking-wrapper"
        >
          <button
            type="button"
            class="thinking-trigger"
            :class="[`is-${item.thinkingStatus || 'end'}`, { 'is-expanded': item.thinkingExpanded }]"
            @click="emit('toggle-thinking', item)"
          >
            <span class="thinking-dot" />
            <span class="thinking-label">{{ getThinkingTriggerLabel(item) }}</span>
            <svg class="thinking-chevron" viewBox="0 0 16 16" width="14" height="14" fill="none">
              <path
                d="M4.5 6.25L8 9.75L11.5 6.25"
                stroke="currentColor"
                stroke-width="1.6"
                stroke-linecap="round"
                stroke-linejoin="round"
              />
            </svg>
          </button>
          <div v-if="item.thinkingExpanded" class="thinking-drawer">
            <ThoughtChain
              v-if="item.thoughtSteps && item.thoughtSteps.length > 0"
              :thinking-items="item.thoughtSteps"
              dot-size="small"
            />
            <div
              v-if="
                item.thoughtSteps &&
                item.thoughtSteps.length > 0 &&
                item.thinkingContent &&
                item.thinkingContent.trim()
              "
              class="thinking-divider"
            />
            <div v-if="item.thinkingContent && item.thinkingContent.trim()" class="thinking-text">
              {{ item.thinkingContent }}
            </div>
          </div>
        </div>
      </template>

      <template #footer="{ item }">
        <div
          v-if="item.role === 'assistant' && item.citations && item.citations.length > 0"
          class="citation-list"
        >
          <!-- 参考来源（{count}） -->
          <div class="citation-header">{{ t('agent.chat.citationsHeader', { count: item.citations.length }) }}</div>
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
</template>

<style scoped>
.chat-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 20px;
}

.thinking-wrapper {
  margin-bottom: 10px;
}

.thinking-trigger {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  color: var(--cudx-text-secondary);
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.15s;
}

.thinking-trigger:hover {
  background: var(--cudx-bg-muted);
  border-color: var(--cudx-border-strong);
  color: var(--cudx-text-heading);
}

.thinking-trigger.is-thinking .thinking-dot,
.thinking-trigger.is-start .thinking-dot {
  background: #3b82f6;
  animation: pulse 1.2s infinite;
}

.thinking-trigger.is-end .thinking-dot {
  background: #10b981;
}

.thinking-trigger.is-error .thinking-dot {
  background: #ef4444;
}

.thinking-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
  background: #94a3b8;
}

.thinking-chevron {
  transition: transform 0.2s ease;
}

.thinking-trigger.is-expanded .thinking-chevron {
  transform: rotate(180deg);
}

.thinking-drawer {
  margin-top: 8px;
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
}

.thinking-divider {
  height: 1px;
  background: var(--cudx-border-color);
  margin: 10px 0;
}

.thinking-text {
  font-size: 13px;
  color: var(--cudx-text-muted);
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.6;
}

.citation-list {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px dashed var(--cudx-border-color);
}

.citation-header {
  font-size: 12px;
  font-weight: 600;
  color: var(--cudx-text-muted);
  margin-bottom: 8px;
}

.citation-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 8px;
}

.citation-card {
  display: block;
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  text-decoration: none;
  color: inherit;
  transition: border-color 0.15s;
}

.citation-card:hover {
  border-color: var(--cudx-accent-border);
  background: var(--cudx-accent-bg);
}

.citation-title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 4px;
}

.citation-tag {
  font-size: 10px;
  font-weight: 700;
  padding: 1px 5px;
  border-radius: 4px;
  flex-shrink: 0;
}

.citation-tag.is-web {
  background: var(--cudx-accent-bg);
  color: var(--cudx-accent-text);
}

.citation-tag.is-doc {
  background: var(--cudx-success-bg);
  color: var(--cudx-success-text);
}

.citation-name {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--cudx-text-heading);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.citation-snippet {
  font-size: 12px;
  color: var(--cudx-text-muted);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  line-height: 1.45;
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
