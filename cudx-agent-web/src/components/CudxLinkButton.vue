<script setup lang="ts">
import { computed, type Component } from 'vue'
import { Delete, Download, Edit, Plus, View } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'

defineOptions({
  name: 'CudxLinkButton',
  inheritAttrs: false
})

export type CudxLinkButtonPreset = 'view' | 'edit' | 'delete' | 'download' | 'create'
export type CudxLinkButtonType = 'primary' | 'success' | 'warning' | 'danger' | 'info' | 'default'

interface PresetConfig {
  icon: Component
  type: CudxLinkButtonType
}

const PRESET_MAP: Record<CudxLinkButtonPreset, PresetConfig> = {
  view: { icon: View, type: 'primary' },
  edit: { icon: Edit, type: 'primary' },
  delete: { icon: Delete, type: 'danger' },
  download: { icon: Download, type: 'primary' },
  create: { icon: Plus, type: 'primary' }
}

const props = withDefaults(
  defineProps<{
    /** 高频语义预设：自动匹配默认图标与语义色，显式传入 icon/type 时以显式为准 */
    preset?: CudxLinkButtonPreset
    /** 按钮类型（默认按 preset 推断，否则 primary） */
    type?: CudxLinkButtonType
    /** 图标组件（显式传入时覆盖 preset 默认图标） */
    icon?: Component | string
    /** 按钮尺寸（表格操作列默认 small） */
    size?: 'large' | 'default' | 'small'
    /** 可选权限编码：传入后自动走 authStore.hasPermission 控制显隐 */
    perm?: string | string[]
    /** 多权限匹配模式（默认 any） */
    permMode?: 'any' | 'all'
    /** 是否禁用 */
    disabled?: boolean
    /** 是否加载中 */
    loading?: boolean
  }>(),
  {
    size: 'small',
    permMode: 'any',
    disabled: false,
    loading: false
  }
)

const authStore = useAuthStore()

const allowed = computed(() => {
  if (!props.perm) return true
  return authStore.hasPermission(props.perm, props.permMode)
})

const resolvedType = computed<CudxLinkButtonType>(() => {
  if (props.type) return props.type
  if (props.preset) return PRESET_MAP[props.preset].type
  return 'primary'
})

const resolvedIcon = computed<Component | string | undefined>(() => {
  if (props.icon !== undefined) return props.icon
  if (props.preset) return PRESET_MAP[props.preset].icon
  return undefined
})
</script>

<template>
  <el-button
    v-if="allowed"
    v-bind="$attrs"
    link
    :size="size"
    :type="resolvedType"
    :icon="resolvedIcon"
    :disabled="disabled"
    :loading="loading"
    class="cudx-link-button"
  >
    <slot />
  </el-button>
</template>
