<script setup lang="ts">
import { computed } from 'vue'
import { Check, CopyDocument } from '@element-plus/icons-vue'
import { useClipboard } from '@/composables/useClipboard'
import { i18n } from '@/locales'

defineOptions({ name: 'CudxCopyText' })

const props = withDefaults(
  defineProps<{
    /** 待展示与复制的文本 */
    text?: string | null
    /** 复制提示与按钮文案名称，例如 TraceId、技能标识 */
    label?: string
    /** 空值或 N/A 时的占位文案 */
    emptyText?: string
    /** 是否使用等宽字体 */
    mono?: boolean
    /** 是否单行省略显示 */
    ellipsis?: boolean
    /** 单行省略时的最大宽度（例如 145px） */
    maxWidth?: string
    /** 是否渲染为可点击链接 */
    clickable?: boolean
    /** 可点击链接的悬停提示 */
    clickTooltip?: string
    /** 是否以浅色代码徽章样式渲染 */
    codeBadge?: boolean
    /** 是否展示复制按钮文字（如「复制」） */
    showButtonText?: boolean
  }>(),
  {
    text: '',
    label: '内容',
    emptyText: '-',
    mono: true,
    ellipsis: false,
    maxWidth: '',
    clickable: false,
    clickTooltip: '',
    codeBadge: false,
    showButtonText: false
  }
)

const emit = defineEmits<{
  click: [text: string]
  copied: [text: string]
}>()

const { copied, copy } = useClipboard()

const hasValue = computed(() => Boolean(props.text && props.text !== 'N/A'))

const textStyle = computed(() => {
  if (!props.maxWidth) return undefined
  return { maxWidth: props.maxWidth }
})

async function handleCopy() {
  if (!props.text) return
  const ok = await copy(props.text, props.label)
  if (ok) {
    emit('copied', props.text)
  }
}

function handleClick() {
  if (props.text) {
    emit('click', props.text)
  }
}
</script>

<template>
  <span v-if="hasValue" class="cudx-copy-text">
    <el-tooltip
      v-if="clickable && clickTooltip"
      :content="clickTooltip"
      placement="top"
    >
      <el-link
        type="primary"
        class="cudx-copy-text__value"
        :class="{ 'is-mono': mono, 'is-ellipsis': ellipsis }"
        :style="textStyle"
        @click="handleClick"
      >
        {{ text }}
      </el-link>
    </el-tooltip>

    <el-link
      v-else-if="clickable"
      type="primary"
      class="cudx-copy-text__value"
      :class="{ 'is-mono': mono, 'is-ellipsis': ellipsis }"
      :style="textStyle"
      @click="handleClick"
    >
      {{ text }}
    </el-link>

    <code
      v-else-if="codeBadge"
      class="cudx-copy-text__value is-badge"
      :class="{ 'is-mono': mono, 'is-ellipsis': ellipsis }"
      :style="textStyle"
      :title="ellipsis ? text || undefined : undefined"
    >
      {{ text }}
    </code>

    <span
      v-else
      class="cudx-copy-text__value"
      :class="{ 'is-mono': mono, 'is-ellipsis': ellipsis }"
      :style="textStyle"
      :title="ellipsis ? text || undefined : undefined"
    >
      {{ text }}
    </span>

    <!-- 已复制 / 复制{label} -->
    <el-tooltip
      :content="copied ? i18n.global.t('common.copied') : i18n.global.t('common.copyWithLabel', { label })"
      placement="top"
    >
      <el-button
        link
        size="small"
        :type="copied ? 'success' : showButtonText ? 'primary' : undefined"
        :icon="copied ? Check : CopyDocument"
        class="cudx-copy-text__btn"
        @click.stop="handleCopy"
      >
        <!-- 已复制 / 复制 -->
        <template v-if="showButtonText">{{ copied ? i18n.global.t('common.copied') : i18n.global.t('common.copy') }}</template>
      </el-button>
    </el-tooltip>
  </span>
  <span v-else class="cudx-copy-text__empty">{{ emptyText }}</span>
</template>

<style scoped>
.cudx-copy-text {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
  vertical-align: middle;
}

.cudx-copy-text__value {
  font-size: 12.5px;
  line-height: 1.4;
  word-break: break-all;
}

.cudx-copy-text__value.is-mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
}

.cudx-copy-text__value.is-ellipsis {
  display: inline-block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  word-break: normal;
}

.cudx-copy-text__value.is-badge {
  padding: 2px 8px;
  border-radius: 4px;
  background: var(--el-color-primary-light-9, var(--cudx-accent-bg));
  color: var(--el-color-primary, #1d4ed8);
}

.cudx-copy-text__btn {
  padding: 0 2px;
  flex-shrink: 0;
}

.cudx-copy-text__empty {
  color: var(--el-text-color-secondary);
}
</style>
