<script setup lang="ts">
import { computed } from 'vue'

defineOptions({ name: 'CudxSplitLayout' })

const props = withDefaults(
  defineProps<{
    /** 左右分栏间距 */
    gap?: string
    /** 可选左侧栏固定宽度（左侧子组件自带宽度时无需传入） */
    asideWidth?: string
    /** 右侧主区是否渲染白色圆角卡片外框 */
    mainCard?: boolean
    /** 右侧主区是否允许自身纵向滚动（表格/Tab 页保持 false，表单/编辑器页可设 true） */
    mainScrollable?: boolean
    /** 右侧主区是否居中展示空状态 */
    mainEmpty?: boolean
    /** 小屏（<= 1024px）是否自动切换为上下排列 */
    responsive?: boolean
  }>(),
  {
    gap: '14px',
    asideWidth: '',
    mainCard: false,
    mainScrollable: false,
    mainEmpty: false,
    responsive: true
  }
)

const asideStyle = computed(() => {
  if (!props.asideWidth) return undefined
  return { width: props.asideWidth, flexShrink: 0 }
})
</script>

<template>
  <div
    class="cudx-split-layout"
    :class="{ 'is-responsive': responsive }"
    :style="{ gap }"
  >
    <div v-if="$slots.aside" class="cudx-split-layout__aside" :style="asideStyle">
      <slot name="aside" />
    </div>

    <section
      class="cudx-split-layout__main"
      :class="{
        'is-card': mainCard,
        'is-scrollable': mainScrollable,
        'is-empty': mainEmpty
      }"
    >
      <slot />
    </section>
  </div>
</template>

<style scoped>
.cudx-split-layout {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  overflow: hidden;
}

.cudx-split-layout__aside {
  min-height: 0;
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  overflow: hidden;
}

.cudx-split-layout__main {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.cudx-split-layout__main.is-card {
  border: 1px solid var(--el-border-color-lighter, var(--cudx-border-color));
  border-radius: 10px;
  background: var(--el-bg-color, var(--cudx-bg-surface));
  padding: 14px 16px;
}

.cudx-split-layout__main.is-scrollable {
  overflow-y: auto;
  padding-right: 4px;
}

.cudx-split-layout__main.is-empty {
  align-items: center;
  justify-content: center;
}

@media (max-width: 1024px) {
  .cudx-split-layout.is-responsive {
    flex-direction: column;
  }

  .cudx-split-layout.is-responsive > .cudx-split-layout__aside {
    width: 100% !important;
  }
}
</style>
