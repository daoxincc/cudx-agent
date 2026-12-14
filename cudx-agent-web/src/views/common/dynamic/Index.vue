<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import CudxPage from '../../../components/CudxPage.vue'

const route = useRoute()
const currentComponentKey = computed(() => String(route.meta?.componentKey || 'CustomDynamicView'))
const currentRouteButtons = computed<string[]>(() => {
  const list = route.meta?.buttons
  return Array.isArray(list) ? (list as string[]) : []
})
</script>

<template>
  <CudxPage scrollable :title="String(route.meta?.title || '动态路由页面')">
    <template #subtitle>
      该页面由后端菜单配置动态生成路由：<code>{{ route.path }}</code>（组件标识：<code>{{ currentComponentKey }}</code>）
    </template>
    <div v-if="currentRouteButtons.length > 0" style="margin-top: 4px">
      <div style="font-size: 13px; font-weight: 600; margin-bottom: 8px">当前菜单已授权按钮权限（由 AuthPermission 组件控制）：</div>
      <div style="display: flex; flex-wrap: wrap; gap: 8px">
        <AuthPermission v-for="btnCode in currentRouteButtons" :key="btnCode" :perm="btnCode">
          <el-tag type="success">{{ btnCode }}</el-tag>
        </AuthPermission>
      </div>
    </div>
  </CudxPage>
</template>
