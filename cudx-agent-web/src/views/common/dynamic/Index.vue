<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const route = useRoute()
const currentComponentKey = computed(() => String(route.meta?.componentKey || 'CustomDynamicView'))
const currentRouteButtons = computed<string[]>(() => {
  const list = route.meta?.buttons
  return Array.isArray(list) ? (list as string[]) : []
})
</script>

<template>
  <main class="page-card-main">
    <div class="page-header-bar">
      <div>
        <h2 style="margin: 0">{{ route.meta?.title || '动态路由页面' }}</h2>
        <div style="font-size: 13px; color: #64748b; margin-top: 4px">
          该页面由后端菜单配置动态生成路由：<code>{{ route.path }}</code>（组件标识：<code>{{ currentComponentKey }}</code>）
        </div>
      </div>
    </div>
    <div v-if="currentRouteButtons.length > 0" style="margin-top: 12px">
      <div style="font-size: 13px; font-weight: 600; margin-bottom: 8px">当前菜单已授权按钮权限（由 AuthPermission 组件控制）：</div>
      <div style="display: flex; flex-wrap: wrap; gap: 8px">
        <AuthPermission v-for="btnCode in currentRouteButtons" :key="btnCode" :perm="btnCode">
          <el-tag type="success">{{ btnCode }}</el-tag>
        </AuthPermission>
      </div>
    </div>
  </main>
</template>

<style scoped>
.page-card-main { flex: 1; min-height: 0; max-height: calc(100% - 32px); margin: 16px; padding: 20px 24px; background: #ffffff; border-radius: 4px; box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06); display: flex; flex-direction: column; overflow-y: auto; overflow-x: hidden; }
.page-header-bar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; flex-shrink: 0; }
</style>
