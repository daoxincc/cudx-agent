<script setup lang="ts">
import { useSlots } from 'vue'

defineOptions({
  name: 'CudxPage'
})

withDefaults(
  defineProps<{
    /** 页面主标题 */
    title?: string
    /** 页面副标题说明 */
    subtitle?: string
    /** 主体区域是否允许在页面容器内滚动（看板/卡片类页面开启，CudxTable 页面保持默认 false） */
    scrollable?: boolean
    /** 是否使用无卡片透明背景（适用于内部自带多张卡片的看板页） */
    plain?: boolean
  }>(),
  {
    title: '',
    subtitle: '',
    scrollable: false,
    plain: false
  }
)

const slots = useSlots()
</script>

<template>
  <main class="cudx-page" :class="{ 'is-scrollable': scrollable, 'is-plain': plain }">
    <header v-if="title || subtitle || slots.title || slots.subtitle || slots.actions" class="cudx-page__header">
      <div class="cudx-page__heading">
        <h2 v-if="title || slots.title" class="cudx-page__title">
          <slot name="title">{{ title }}</slot>
        </h2>
        <div v-if="subtitle || slots.subtitle" class="cudx-page__subtitle">
          <slot name="subtitle">{{ subtitle }}</slot>
        </div>
      </div>
      <div v-if="slots.actions" class="cudx-page__actions">
        <slot name="actions" />
      </div>
    </header>

    <slot />
  </main>
</template>

<style scoped>
.cudx-page {
  flex: 1;
  min-height: 0;
  height: calc(100% - 32px);
  max-height: calc(100% - 32px);
  margin: 16px;
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  overflow: hidden;
  background: var(--cudx-bg-surface);
  border-radius: 6px;
  box-shadow: var(--cudx-shadow-sm);
  border: 1px solid var(--cudx-border-lighter);
  box-sizing: border-box;
  transition: background-color 0.2s ease, border-color 0.2s ease;
}

.cudx-page.is-plain {
  margin: 0;
  height: 100%;
  max-height: 100%;
  background: transparent;
  border: none;
  border-radius: 0;
  box-shadow: none;
}

.cudx-page.is-scrollable {
  overflow-y: auto;
}

.cudx-page__header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-shrink: 0;
  flex-wrap: wrap;
}

.cudx-page__heading {
  min-width: 0;
}

.cudx-page__title {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  line-height: 1.35;
  color: var(--cudx-text-primary);
}

.cudx-page__subtitle {
  margin-top: 4px;
  font-size: 13px;
  line-height: 1.5;
  color: var(--cudx-text-muted);
}

.cudx-page__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  flex-shrink: 0;
}
</style>
