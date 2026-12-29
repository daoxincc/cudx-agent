<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { MenuTreeNode } from '@/api/auth'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'
import SidebarMenuItem from '@/components/SidebarMenuItem.vue'
import brandLogoUrl from '@/assets/brand/cudx-logo.png'

defineProps<{
  collapsed: boolean
}>()

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const themeStore = useThemeStore()

const menuBgColor = computed(() => (themeStore.isDark ? '#091324' : '#0b192e'))
const menuTextColor = computed(() => (themeStore.isDark ? '#c2d4ea' : '#b9cde6'))
const menuActiveTextColor = computed(() => '#00d4fa')
const compactLogoUrl = '/favicon-32x32.png'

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
    <div class="sidebar-logo-container" :class="{ 'is-collapsed': collapsed }">
      <img
        :src="collapsed ? compactLogoUrl : brandLogoUrl"
        alt="CUDX"
        class="sidebar-logo-img"
        :class="{ 'is-collapsed': collapsed }"
      />
      <span v-if="!collapsed" class="sidebar-logo-subtitle">Agent</span>
    </div>
    <el-scrollbar class="sidebar-scrollbar" wrap-class="sidebar-scrollbar-wrap">
      <el-menu
        class="sidebar-menu"
        :default-active="route.path"
        :collapse="collapsed"
        :collapse-transition="false"
        :background-color="menuBgColor"
        :text-color="menuTextColor"
        :active-text-color="menuActiveTextColor"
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
  background-color: var(--cudx-sidebar-bg);
  border-right: 1px solid var(--cudx-sidebar-border);
  display: flex;
  flex-direction: column;
  transition: width 0.28s ease, background-color 0.2s ease, border-color 0.2s ease;
  overflow: hidden;
  user-select: none;
}

.sidebar-container.is-collapsed {
  width: 64px;
}

.sidebar-logo-container {
  height: 60px;
  background: var(--cudx-sidebar-header-bg);
  border-bottom: 1px solid rgba(255, 255, 255, 0.06);
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 14px;
  padding: 12px 20px;
  flex-shrink: 0;
  overflow: hidden;
  transition: background-color var(--cudx-transition-fast, 150ms) ease;
}

.sidebar-logo-container.is-collapsed {
  justify-content: center;
  padding: 12px 0;
}

.sidebar-logo-img {
  width: 92px;
  height: auto;
  display: block;
  object-fit: contain;
  flex-shrink: 0;
  transition: width var(--cudx-transition-fast, 150ms) ease;
}

.sidebar-logo-img.is-collapsed {
  width: 32px;
  height: 32px;
}

.sidebar-logo-subtitle {
  color: #e2f1ff;
  font-weight: 500;
  font-size: 14px;
  letter-spacing: 0.04em;
  white-space: nowrap;
  line-height: 1;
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

.sidebar-menu :deep(.el-menu-item) {
  position: relative;
  transition: background-color var(--cudx-transition-fast, 150ms) ease, color var(--cudx-transition-fast, 150ms) ease;
}

.sidebar-menu :deep(.el-menu-item.is-active) {
  background-color: var(--cudx-sidebar-active-bg) !important;
  font-weight: 500;
}

.sidebar-menu :deep(.el-menu-item.is-active::before) {
  content: '';
  position: absolute;
  left: 0;
  top: 8px;
  bottom: 8px;
  width: 3px;
  border-radius: 0 2px 2px 0;
  background-color: var(--cudx-sidebar-active);
}

.sidebar-menu :deep(.el-sub-menu .el-menu-item) {
  background-color: var(--cudx-sidebar-sub-bg) !important;
  min-width: 0;
}

.sidebar-menu :deep(.el-sub-menu .el-menu-item.is-active) {
  background-color: var(--cudx-sidebar-active-bg) !important;
}

.sidebar-menu :deep(.el-sub-menu .el-menu-item:hover) {
  background-color: var(--cudx-sidebar-sub-hover) !important;
}
</style>
