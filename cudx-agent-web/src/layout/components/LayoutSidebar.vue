<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'
import type { MenuTreeNode } from '@/api/auth'
import { useAuthStore } from '@/stores/auth'
import SidebarMenuItem from '@/components/SidebarMenuItem.vue'

defineProps<{
  collapsed: boolean
}>()

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()

function findMenuByPermCode(nodes: MenuTreeNode[], permCode: string): MenuTreeNode | null {
  for (const node of nodes) {
    if (node.permCode === permCode) return node
    if (node.children && node.children.length > 0) {
      const found = findMenuByPermCode(node.children, permCode)
      if (found) return found
    }
  }
  return null
}

function handleMenuSelect(index: string) {
  if (!index) return
  if (index.startsWith('external:')) {
    const permCode = index.slice('external:'.length)
    const target = findMenuByPermCode(authStore.menus, permCode)
    const url = target?.linkUrl?.trim() || ''
    if (/^https?:\/\//i.test(url)) {
      window.open(url, '_blank', 'noopener,noreferrer')
    }
    return
  }
  if (index !== route.path) {
    router.push(index)
  }
}
</script>

<template>
  <aside class="sidebar-container" :class="{ 'is-collapsed': collapsed }">
    <div class="sidebar-logo-container">
      <span class="sidebar-logo-badge">C</span>
      <span v-if="!collapsed" class="sidebar-logo-title">CUDX Agent</span>
    </div>
    <el-scrollbar class="sidebar-scrollbar" wrap-class="sidebar-scrollbar-wrap">
      <el-menu
        class="sidebar-menu"
        :default-active="route.path"
        :collapse="collapsed"
        :collapse-transition="false"
        background-color="#304156"
        text-color="#bfcbd9"
        active-text-color="#409EFF"
        @select="handleMenuSelect"
      >
        <SidebarMenuItem v-for="menu in authStore.menus" :key="menu.id" :item="menu" />
      </el-menu>
    </el-scrollbar>
  </aside>
</template>

<style scoped>
.sidebar-container {
  width: 210px;
  height: 100%;
  max-height: 100%;
  flex-shrink: 0;
  background-color: #304156;
  display: flex;
  flex-direction: column;
  transition: width 0.28s ease;
  overflow: hidden;
  user-select: none;
}

.sidebar-container.is-collapsed {
  width: 64px;
}

.sidebar-logo-container {
  height: 50px;
  background: #2b2f3a;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 0 12px;
  flex-shrink: 0;
  overflow: hidden;
}

.sidebar-logo-badge {
  width: 28px;
  height: 28px;
  border-radius: 6px;
  background: linear-gradient(135deg, #409eff, #3b82f6);
  color: #ffffff;
  font-weight: 800;
  font-size: 15px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.sidebar-logo-title {
  color: #ffffff;
  font-weight: 600;
  font-size: 15px;
  letter-spacing: 0.02em;
  white-space: nowrap;
}

.sidebar-scrollbar {
  flex: 1;
  min-height: 0;
}

.sidebar-scrollbar :deep(.sidebar-scrollbar-wrap) {
  overflow-x: hidden;
}

.sidebar-scrollbar :deep(.el-scrollbar__bar.is-horizontal) {
  display: none;
}

.sidebar-scrollbar :deep(.el-scrollbar__bar.is-vertical) {
  width: 5px;
  right: 2px;
}

.sidebar-scrollbar :deep(.el-scrollbar__thumb) {
  background-color: rgba(191, 203, 217, 0.28);
  border-radius: 999px;
  transition: background-color 0.2s ease;
}

.sidebar-scrollbar :deep(.el-scrollbar__thumb:hover) {
  background-color: rgba(191, 203, 217, 0.55);
}

.sidebar-menu {
  width: 100%;
  border-right: none !important;
}

.sidebar-menu :deep(.el-sub-menu .el-menu-item) {
  background-color: #1f2d3d !important;
  min-width: 0;
}

.sidebar-menu :deep(.el-sub-menu .el-menu-item:hover) {
  background-color: #001528 !important;
}
</style>
