<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'
import CudxPage from '@/components/CudxPage.vue'

defineOptions({ name: 'CustomDynamicView' })

const { t } = useI18n()
const route = useRoute()
const currentComponentKey = computed(() => String(route.meta?.componentKey || 'CustomDynamicView'))
const currentRouteButtons = computed<string[]>(() => {
  const list = route.meta?.buttons
  return Array.isArray(list) ? (list as string[]) : []
})
</script>

<template>
  <!-- 动态路由页面 -->
  <CudxPage scrollable :title="String(route.meta?.title || t('ops.commonPages.dynamic.defaultTitle'))">
    <template #subtitle>
      <!-- 该页面由后端菜单配置动态生成路由： / 组件标识： -->
      {{ t('ops.commonPages.dynamic.subtitlePrefix') }}<code>{{ route.path }}</code> ({{ t('ops.commonPages.dynamic.componentKeyLabel') }}<code>{{ currentComponentKey }}</code>)
    </template>
    <div v-if="currentRouteButtons.length > 0" style="margin-top: 4px">
      <!-- 当前菜单已授权按钮权限（由 AuthPermission 组件控制）： -->
      <div style="font-size: 13px; font-weight: 600; margin-bottom: 8px">{{ t('ops.commonPages.dynamic.authorizedButtonsTitle') }}</div>
      <div style="display: flex; flex-wrap: wrap; gap: 8px">
        <AuthPermission v-for="btnCode in currentRouteButtons" :key="btnCode" :perm="btnCode">
          <el-tag type="success">{{ btnCode }}</el-tag>
        </AuthPermission>
      </div>
    </div>
  </CudxPage>
</template>
