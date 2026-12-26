<script setup lang="ts">
import { computed } from 'vue'
import { Check, CopyDocument } from '@element-plus/icons-vue'
import { useClipboard } from '@/composables/useClipboard'
import { i18n } from '@/locales'

defineOptions({ name: 'CudxCodeBlock' })

const props = withDefaults(
  defineProps<{
    /** 待展示的原始文本或对象（配合 formatJson 自动序列化） */
    content?: unknown
    /** 可选标题，为空时不渲染标题文字 */
    title?: string
    /** 是否尝试以缩进 JSON 格式化对象或 JSON 字符串 */
    formatJson?: boolean
    /** 空值占位文本 */
    emptyText?: string
    /** 是否展示右上角一键复制按钮 */
    copyable?: boolean
    /** 复制提示文案名称，默认使用 title */
    copyLabel?: string
    /** 内容区域最大高度 */
    maxHeight?: string
    /** 是否自动折行 */
    wrap?: boolean
  }>(),
  {
    title: '',
    formatJson: false,
    emptyText: '',
    copyable: true,
    copyLabel: '',
    maxHeight: '240px',
    wrap: true
  }
)

const { copied, copy } = useClipboard()
// （空）
const resolvedEmptyText = computed(() => props.emptyText || i18n.global.t('common.emptyParen'))

const formattedText = computed(() => {
  const val = props.content
  if (val === undefined || val === null || val === '') return ''

  if (typeof val === 'string') {
    if (!props.formatJson) return val
    const trimmed = val.trim()
    if (!trimmed) return ''
    try {
      return JSON.stringify(JSON.parse(trimmed), null, 2)
    } catch {
      return val
    }
  }

  try {
    return JSON.stringify(val, null, 2)
  } catch {
    return String(val)
  }
})

const hasContent = computed(() => formattedText.value.length > 0)

async function handleCopy() {
  if (!hasContent.value) return
  await copy(formattedText.value, props.copyLabel || props.title || '内容')
}
</script>

<template>
  <div class="cudx-code-block">
    <div v-if="title || $slots['header-extra'] || copyable" class="cudx-code-block__header">
      <div class="cudx-code-block__title-wrap">
        <span v-if="title" class="cudx-code-block__title">{{ title }}</span>
        <slot name="header-extra" />
      </div>
      <el-button
        v-if="copyable && hasContent"
        link
        size="small"
        :type="copied ? 'success' : 'primary'"
        :icon="copied ? Check : CopyDocument"
        @click="handleCopy"
      >
        <!-- 已复制 / 复制 -->
        {{ copied ? i18n.global.t('common.copied') : i18n.global.t('common.copy') }}
      </el-button>
    </div>

    <pre
      class="cudx-code-block__pre"
      :class="{ 'is-wrap': wrap, 'is-empty': !hasContent }"
      :style="{ maxHeight }"
    >{{ hasContent ? formattedText : resolvedEmptyText }}</pre>
  </div>
</template>

<style scoped>
.cudx-code-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.cudx-code-block__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.cudx-code-block__title-wrap {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.cudx-code-block__title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary, var(--cudx-text-heading));
}

.cudx-code-block__pre {
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  border: 1px solid var(--el-border-color-lighter, var(--cudx-border-color));
  background: var(--el-fill-color-light, var(--cudx-bg-subtle));
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  line-height: 1.55;
  color: var(--el-text-color-regular, var(--cudx-text-regular));
  overflow: auto;
  white-space: pre;
}

.cudx-code-block__pre.is-wrap {
  white-space: pre-wrap;
  word-break: break-all;
}

.cudx-code-block__pre.is-empty {
  color: var(--el-text-color-secondary, var(--cudx-text-placeholder));
}
</style>
