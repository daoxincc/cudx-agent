<script setup lang="ts">
import { reactive } from 'vue'
import { useI18n } from 'vue-i18n'
import { Check, Close, Loading } from '@element-plus/icons-vue'
import { BubbleList, ThoughtChain } from 'vue-element-plus-x'
import type { ChatMessageItem } from './types'

defineProps<{
  messages: ChatMessageItem[]
}>()

const emit = defineEmits<{
  'toggle-thinking': [item: ChatMessageItem]
}>()

const { t } = useI18n()

/** 记录各消息参考来源是否展开明细卡片（默认紧凑胶囊态） */
const expandedCitationsMap = reactive<Record<string, boolean>>({})

function toggleCitationsExpand(messageKey: string) {
  expandedCitationsMap[messageKey] = !expandedCitationsMap[messageKey]
}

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
              class="compact-thought-chain"
              :thinking-items="item.thoughtSteps"
              dot-size="small"
            >
              <template #icon="{ item: step }">
                <span class="thought-step-dot" :class="`is-${step.status || 'success'}`">
                  <el-icon v-if="step.status === 'loading'" class="is-spin"><Loading /></el-icon>
                  <el-icon v-else-if="step.status === 'error'"><Close /></el-icon>
                  <el-icon v-else><Check /></el-icon>
                </span>
              </template>
            </ThoughtChain>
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
          <div class="citation-bar">
            <!-- 参考来源（{count}） -->
            <span class="citation-header">{{
              t('agent.chat.citationsHeader', { count: item.citations.length })
            }}</span>

            <div class="citation-pills">
              <el-popover
                v-for="(c, idx) in item.citations"
                :key="`${c.id}-${idx}`"
                trigger="hover"
                placement="top"
                :width="320"
                :show-after="160"
                :disabled="Boolean(expandedCitationsMap[item.key])"
              >
                <template #reference>
                  <component
                    :is="c.sourceType === 'WEB' ? 'a' : 'span'"
                    class="citation-pill"
                    :class="{ 'is-link': c.sourceType === 'WEB' }"
                    :href="c.sourceType === 'WEB' ? c.urlOrFileName : undefined"
                    :target="c.sourceType === 'WEB' ? '_blank' : undefined"
                    :rel="c.sourceType === 'WEB' ? 'noopener noreferrer' : undefined"
                  >
                    <span class="citation-tag" :class="c.sourceType === 'WEB' ? 'is-web' : 'is-doc'">
                      {{ c.sourceType === 'WEB' ? 'WEB' : 'DOC' }}
                    </span>
                    <span class="citation-pill-name">{{ c.title }}</span>
                  </component>
                </template>
                <div class="citation-popover">
                  <div class="citation-popover-title">
                    <span class="citation-tag" :class="c.sourceType === 'WEB' ? 'is-web' : 'is-doc'">
                      {{ c.sourceType === 'WEB' ? 'WEB' : 'DOC' }}
                    </span>
                    <span>{{ c.title }}</span>
                  </div>
                  <div v-if="c.snippet" class="citation-popover-snippet">{{ c.snippet }}</div>
                </div>
              </el-popover>
            </div>

            <!-- 收起 / 展开详情 -->
            <button
              type="button"
              class="citation-toggle-btn"
              @click="toggleCitationsExpand(item.key)"
            >
              {{
                expandedCitationsMap[item.key]
                  ? t('agent.chat.citationsCollapse')
                  : t('agent.chat.citationsExpand')
              }}
            </button>
          </div>

          <div v-if="expandedCitationsMap[item.key]" class="citation-detail-list">
            <component
              :is="c.sourceType === 'WEB' ? 'a' : 'div'"
              v-for="(c, idx) in item.citations"
              :key="`detail-${c.id}-${idx}`"
              class="citation-detail-row"
              :href="c.sourceType === 'WEB' ? c.urlOrFileName : undefined"
              :target="c.sourceType === 'WEB' ? '_blank' : undefined"
              :rel="c.sourceType === 'WEB' ? 'noopener noreferrer' : undefined"
            >
              <div class="citation-title">
                <span class="citation-tag" :class="c.sourceType === 'WEB' ? 'is-web' : 'is-doc'">
                  {{ c.sourceType === 'WEB' ? 'WEB' : 'DOC' }}
                </span>
                <span class="citation-name" :title="c.title">{{ c.title }}</span>
              </div>
              <div v-if="c.snippet" class="citation-snippet">{{ c.snippet }}</div>
            </component>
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
  margin-bottom: 8px;
}

.thinking-trigger {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  color: var(--cudx-text-secondary);
  font-size: 12px;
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
  background: var(--el-color-primary);
  animation: pulse 1.2s infinite;
}

.thinking-trigger.is-end .thinking-dot {
  background: var(--cudx-success-text);
}

.thinking-trigger.is-error .thinking-dot {
  background: var(--cudx-danger-text);
}

.thinking-dot {
  width: 6px;
  height: 6px;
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
  margin-top: 6px;
  padding: 8px 12px;
  border-radius: 8px;
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
}

.compact-thought-chain :deep(.el-timeline) {
  padding: 2px 0 0 2px;
  margin: 0;
}

.compact-thought-chain :deep(.el-timeline-item) {
  padding-bottom: 8px;
}

.compact-thought-chain :deep(.el-timeline-item:last-child) {
  padding-bottom: 0;
}

.compact-thought-chain :deep(.el-timeline-item__tail) {
  left: 6px;
  top: 16px;
  height: calc(100% - 14px);
  border-left: 1.5px solid var(--cudx-border-strong);
}

.compact-thought-chain :deep(.el-timeline-item__dot) {
  left: 0;
  top: 2px;
  width: 14px;
  height: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.compact-thought-chain :deep(.el-timeline-item__dot > div) {
  display: flex;
  align-items: center;
  justify-content: center;
  line-height: 1;
}

.compact-thought-chain :deep(.el-timeline-item__wrapper) {
  padding-left: 22px;
  top: 0;
}

.compact-thought-chain :deep(.el-timeline-item__timestamp.is-top) {
  margin-bottom: 0;
  padding-top: 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--cudx-text-secondary);
}

.compact-thought-chain :deep(.el-timeline-item__content) {
  display: none;
}

.thought-step-dot {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 14px;
  height: 14px;
  border-radius: 50%;
  color: #ffffff;
  font-size: 9px;
  line-height: 1;
  box-sizing: border-box;
}

.thought-step-dot.is-success {
  background: #10b981;
}

.thought-step-dot.is-error {
  background: #ef4444;
}

.thought-step-dot.is-loading {
  background: #3b82f6;
}

.thought-step-dot .is-spin {
  animation: spin 1.2s linear infinite;
}

.thinking-divider {
  height: 1px;
  background: var(--cudx-border-color);
  margin: 8px 0;
}

.thinking-text {
  font-size: 12.5px;
  color: var(--cudx-text-muted);
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.55;
}

.citation-list {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed var(--cudx-border-color);
}

.citation-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.citation-header {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--cudx-text-muted);
  flex-shrink: 0;
}

.citation-pills {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  min-width: 0;
  flex: 1;
}

.citation-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 190px;
  height: 22px;
  padding: 0 7px;
  border-radius: 999px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  color: var(--cudx-text-secondary);
  font-size: 11.5px;
  text-decoration: none;
  cursor: default;
  transition: border-color 0.15s, background-color 0.15s;
}

.citation-pill.is-link {
  cursor: pointer;
}

.citation-pill:hover {
  border-color: var(--cudx-accent-border);
  background: var(--cudx-accent-bg);
  color: var(--cudx-text-heading);
}

.citation-pill-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.citation-toggle-btn {
  border: none;
  background: transparent;
  padding: 2px 4px;
  font-size: 11.5px;
  color: var(--cudx-accent-text);
  cursor: pointer;
  flex-shrink: 0;
}

.citation-toggle-btn:hover {
  text-decoration: underline;
}

.citation-popover-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--cudx-text-heading);
  margin-bottom: 6px;
  word-break: break-word;
}

.citation-popover-snippet {
  font-size: 12px;
  line-height: 1.5;
  color: var(--cudx-text-secondary);
  max-height: 160px;
  overflow-y: auto;
  white-space: pre-wrap;
  word-break: break-word;
}

.citation-detail-list {
  margin-top: 6px;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.citation-detail-row {
  display: block;
  padding: 6px 8px;
  border-radius: 6px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  text-decoration: none;
  color: inherit;
  transition: border-color 0.15s;
}

.citation-detail-row:hover {
  border-color: var(--cudx-accent-border);
  background: var(--cudx-accent-bg);
}

.citation-title {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-bottom: 2px;
}

.citation-tag {
  font-size: 9.5px;
  font-weight: 700;
  padding: 0 4px;
  line-height: 15px;
  border-radius: 3px;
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
  font-size: 12px;
  font-weight: 600;
  color: var(--cudx-text-heading);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.citation-snippet {
  font-size: 11.5px;
  color: var(--cudx-text-muted);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  line-height: 1.4;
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

@keyframes spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}
</style>
