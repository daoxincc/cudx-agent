<script setup lang="ts">
import { computed, nextTick, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { onClickOutside, useEventListener } from '@vueuse/core'
import {
  ArrowDown,
  Back,
  CircleClose,
  Close,
  RefreshRight,
  Right
} from '@element-plus/icons-vue'
import { useTabsStore, type TabItem } from '@/stores/tabs'
import { useAuthStore } from '@/stores/auth'
import { resolveMenuIcon } from '@/utils/menuIcons'

defineOptions({ name: 'LayoutTabsBar' })

const route = useRoute()
const router = useRouter()
const { t } = useI18n()
const tabsStore = useTabsStore()
const authStore = useAuthStore()

const scrollContainerRef = ref<HTMLElement | null>(null)
const contextMenuRef = ref<HTMLElement | null>(null)

const contextMenu = reactive<{
  visible: boolean
  x: number
  y: number
  targetPath: string
}>({
  visible: false,
  x: 0,
  y: 0,
  targetPath: ''
})

/** 收集当前用户有权限访问的所有菜单路径集合 */
const allowedPaths = computed(() => {
  const set = new Set<string>()
  const walk = (nodes: typeof authStore.menus) => {
    for (const node of nodes) {
      if (node.routePath) {
        const normalized = node.routePath.startsWith('/') ? node.routePath : `/${node.routePath}`
        set.add(normalized)
      }
      if (node.children?.length) walk(node.children)
    }
  }
  walk(authStore.menus)
  return set
})

const activePath = computed(() => route.path)
const tabs = computed(() => tabsStore.tabs)

// 绑定当前用户与激活组织作用域，切换组织时自动清空旧组织页签缓存
watch(
  () => `${authStore.currentUser?.id || ''}:${authStore.activeOrgId || ''}`,
  (scope) => {
    if (!authStore.currentUser) {
      tabsStore.reset()
      return
    }
    tabsStore.syncScope(scope, allowedPaths.value.size > 0 ? allowedPaths.value : undefined)
    tabsStore.visitRoute(route)
  },
  { immediate: true }
)

// 路由变化时自动登记/激活页签，并滚动至可见区域
watch(
  () => route.fullPath,
  () => {
    tabsStore.visitRoute(route)
    void nextTick(scrollActiveTabIntoView)
  },
  { immediate: true }
)

function scrollActiveTabIntoView() {
  const container = scrollContainerRef.value
  if (!container) return
  const activeEl = container.querySelector<HTMLElement>('.tab-item.is-active')
  if (activeEl) {
    activeEl.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'nearest' })
  }
}

function handleWheelScroll(e: WheelEvent) {
  const container = scrollContainerRef.value
  if (!container) return
  if (Math.abs(e.deltaY) > Math.abs(e.deltaX)) {
    container.scrollLeft += e.deltaY
  }
}

function handleSelectTab(tab: TabItem) {
  if (tab.fullPath === route.fullPath) return
  void router.push(tab.fullPath)
}

function handleCloseTab(targetPath: string) {
  if (tabs.value.length <= 1) return
  const nextPath = tabsStore.closeTab(targetPath, activePath.value)
  if (nextPath) {
    void router.push(nextPath)
  }
}

function handleMiddleClick(e: MouseEvent, tab: TabItem) {
  if (e.button === 1 && !tab.affix && tabs.value.length > 1) {
    e.preventDefault()
    handleCloseTab(tab.path)
  }
}

function openContextMenu(e: MouseEvent, tab: TabItem) {
  e.preventDefault()
  contextMenu.targetPath = tab.path
  contextMenu.x = Math.min(e.clientX, window.innerWidth - 160)
  contextMenu.y = Math.min(e.clientY, window.innerHeight - 230)
  contextMenu.visible = true
}

function closeContextMenu() {
  contextMenu.visible = false
}

onClickOutside(contextMenuRef, closeContextMenu)
useEventListener(window, 'keydown', (e: KeyboardEvent) => {
  if (e.key === 'Escape' && contextMenu.visible) {
    closeContextMenu()
  }
})

function canCloseLeft(targetPath: string): boolean {
  const idx = tabs.value.findIndex((item) => item.path === targetPath)
  return idx > 0
}

function canCloseRight(targetPath: string): boolean {
  const idx = tabs.value.findIndex((item) => item.path === targetPath)
  return idx !== -1 && idx < tabs.value.length - 1
}

function canCloseOthers(targetPath: string): boolean {
  return tabs.value.some((item) => item.path !== targetPath && !item.affix)
}

async function handleRefresh(targetPath: string) {
  closeContextMenu()
  if (targetPath !== activePath.value) {
    const target = tabs.value.find((item) => item.path === targetPath)
    if (target) {
      await router.push(target.fullPath)
    }
  }
  await tabsStore.refreshTab(targetPath)
}

function handleCloseOthers(targetPath: string) {
  closeContextMenu()
  tabsStore.closeOthers(targetPath)
  if (targetPath !== activePath.value) {
    const target = tabs.value.find((item) => item.path === targetPath)
    if (target) void router.push(target.fullPath)
  }
}

function handleCloseLeft(targetPath: string) {
  closeContextMenu()
  tabsStore.closeLeft(targetPath)
  if (!tabs.value.some((item) => item.path === activePath.value)) {
    const target = tabs.value.find((item) => item.path === targetPath)
    if (target) void router.push(target.fullPath)
  }
}

function handleCloseRight(targetPath: string) {
  closeContextMenu()
  tabsStore.closeRight(targetPath)
  if (!tabs.value.some((item) => item.path === activePath.value)) {
    const target = tabs.value.find((item) => item.path === targetPath)
    if (target) void router.push(target.fullPath)
  }
}

function handleCloseAll() {
  closeContextMenu()
  if (tabs.value.length <= 1) return
  const nextPath = tabsStore.closeAll()
  if (nextPath) {
    void router.push(nextPath)
  } else {
    void router.push('/')
  }
}

function handleDropdownCommand(cmd: string) {
  const current = activePath.value
  if (cmd === 'refresh') void handleRefresh(current)
  else if (cmd === 'closeCurrent') handleCloseTab(current)
  else if (cmd === 'closeOthers') handleCloseOthers(current)
  else if (cmd === 'closeLeft') handleCloseLeft(current)
  else if (cmd === 'closeRight') handleCloseRight(current)
  else if (cmd === 'closeAll') handleCloseAll()
}
</script>

<template>
  <div v-if="tabs.length > 0" class="tabs-bar">
    <div
      ref="scrollContainerRef"
      class="tabs-scroll"
      @wheel.passive="handleWheelScroll"
    >
      <div
        v-for="tab in tabs"
        :key="tab.path"
        class="tab-item"
        :class="{ 'is-active': tab.path === activePath }"
        @click="handleSelectTab(tab)"
        @auxclick="handleMiddleClick($event, tab)"
        @contextmenu="openContextMenu($event, tab)"
      >
        <el-icon v-if="tab.icon" class="tab-icon" :size="13">
          <component :is="resolveMenuIcon(tab.icon)" />
        </el-icon>
        <span class="tab-title">{{ tab.title }}</span>
        <button
          v-if="!tab.affix && tabs.length > 1"
          type="button"
          class="tab-close"
          :aria-label="t('layout.tabs.closeCurrent')"
          @click.stop="handleCloseTab(tab.path)"
        >
          <el-icon :size="11"><Close /></el-icon>
        </button>
      </div>
    </div>

    <div class="tabs-actions">
      <!-- 刷新当前页 -->
      <el-tooltip :content="t('layout.tabs.refreshCurrent')" placement="bottom">
        <button
          type="button"
          class="tabs-action-btn"
          @click="handleRefresh(activePath)"
        >
          <el-icon :size="14"><RefreshRight /></el-icon>
        </button>
      </el-tooltip>

      <el-dropdown trigger="click" placement="bottom-end" @command="handleDropdownCommand">
        <!-- 页签操作 -->
        <button type="button" class="tabs-action-btn" :title="t('layout.tabs.moreActions')">
          <el-icon :size="14"><ArrowDown /></el-icon>
        </button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="refresh" :icon="RefreshRight">
              <!-- 刷新当前页 -->
              {{ t('layout.tabs.refreshCurrent') }}
            </el-dropdown-item>
            <el-dropdown-item command="closeCurrent" :icon="Close" :disabled="tabs.length <= 1">
              <!-- 关闭当前 -->
              {{ t('layout.tabs.closeCurrent') }}
            </el-dropdown-item>
            <el-dropdown-item command="closeOthers" :icon="CircleClose" :disabled="!canCloseOthers(activePath)" divided>
              <!-- 关闭其他 -->
              {{ t('layout.tabs.closeOthers') }}
            </el-dropdown-item>
            <el-dropdown-item command="closeLeft" :icon="Back" :disabled="!canCloseLeft(activePath)">
              <!-- 关闭左侧 -->
              {{ t('layout.tabs.closeLeft') }}
            </el-dropdown-item>
            <el-dropdown-item command="closeRight" :icon="Right" :disabled="!canCloseRight(activePath)">
              <!-- 关闭右侧 -->
              {{ t('layout.tabs.closeRight') }}
            </el-dropdown-item>
            <el-dropdown-item command="closeAll" :icon="CircleClose" :disabled="tabs.length <= 1" divided>
              <!-- 关闭全部 -->
              {{ t('layout.tabs.closeAll') }}
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>

    <!-- 右键上下文菜单 -->
    <Teleport to="body">
      <div
        v-if="contextMenu.visible"
        ref="contextMenuRef"
        class="tabs-context-menu"
        :style="{ left: `${contextMenu.x}px`, top: `${contextMenu.y}px` }"
      >
        <button type="button" class="context-item" @click="handleRefresh(contextMenu.targetPath)">
          <el-icon :size="13"><RefreshRight /></el-icon>
          <!-- 刷新当前页 -->
          <span>{{ t('layout.tabs.refreshCurrent') }}</span>
        </button>
        <button
          type="button"
          class="context-item"
          :disabled="tabs.length <= 1"
          @click="() => { closeContextMenu(); handleCloseTab(contextMenu.targetPath) }"
        >
          <el-icon :size="13"><Close /></el-icon>
          <!-- 关闭当前 -->
          <span>{{ t('layout.tabs.closeCurrent') }}</span>
        </button>
        <div class="context-divider" />
        <button
          type="button"
          class="context-item"
          :disabled="!canCloseOthers(contextMenu.targetPath)"
          @click="handleCloseOthers(contextMenu.targetPath)"
        >
          <el-icon :size="13"><CircleClose /></el-icon>
          <!-- 关闭其他 -->
          <span>{{ t('layout.tabs.closeOthers') }}</span>
        </button>
        <button
          type="button"
          class="context-item"
          :disabled="!canCloseLeft(contextMenu.targetPath)"
          @click="handleCloseLeft(contextMenu.targetPath)"
        >
          <el-icon :size="13"><Back /></el-icon>
          <!-- 关闭左侧 -->
          <span>{{ t('layout.tabs.closeLeft') }}</span>
        </button>
        <button
          type="button"
          class="context-item"
          :disabled="!canCloseRight(contextMenu.targetPath)"
          @click="handleCloseRight(contextMenu.targetPath)"
        >
          <el-icon :size="13"><Right /></el-icon>
          <!-- 关闭右侧 -->
          <span>{{ t('layout.tabs.closeRight') }}</span>
        </button>
        <div class="context-divider" />
        <button
          type="button"
          class="context-item"
          :disabled="tabs.length <= 1"
          @click="handleCloseAll"
        >
          <el-icon :size="13"><CircleClose /></el-icon>
          <!-- 关闭全部 -->
          <span>{{ t('layout.tabs.closeAll') }}</span>
        </button>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.tabs-bar {
  height: 38px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  background-color: var(--cudx-bg-surface);
  border-bottom: 1px solid var(--cudx-border-lighter);
  padding: 0 8px;
  gap: 6px;
  user-select: none;
  transition: background-color 0.2s ease, border-color 0.2s ease;
}

.tabs-scroll {
  flex: 1;
  min-width: 0;
  height: 100%;
  display: flex;
  align-items: center;
  gap: 4px;
  overflow-x: auto;
  overflow-y: hidden;
  scrollbar-width: none;
}

.tabs-scroll::-webkit-scrollbar {
  display: none;
}

.tab-item {
  position: relative;
  height: 28px;
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 10px;
  border-radius: 6px;
  border: 1px solid transparent;
  font-size: 12.5px;
  color: var(--cudx-text-secondary);
  background: transparent;
  cursor: pointer;
  transition: background-color 0.16s ease, color 0.16s ease, border-color 0.16s ease;
}

.tab-item:hover {
  background-color: var(--cudx-bg-hover);
  color: var(--cudx-text-primary);
}

.tab-item.is-active {
  background-color: var(--cudx-accent-bg);
  border-color: var(--cudx-accent-border);
  color: var(--cudx-accent-text);
  font-weight: 500;
}

.tab-icon {
  flex-shrink: 0;
}

.tab-title {
  max-width: 140px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tab-close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  margin-left: 2px;
  padding: 0;
  border: none;
  border-radius: 50%;
  background: transparent;
  color: inherit;
  opacity: 0.65;
  cursor: pointer;
  transition: background-color 0.15s ease, opacity 0.15s ease;
}

.tab-close:hover {
  opacity: 1;
  background-color: var(--cudx-bg-muted);
}

.tabs-actions {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 2px;
  padding-left: 6px;
  border-left: 1px solid var(--cudx-border-lighter);
}

.tabs-action-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  padding: 0;
  border: none;
  border-radius: 5px;
  background: transparent;
  color: var(--cudx-text-secondary);
  cursor: pointer;
  transition: background-color 0.15s ease, color 0.15s ease;
}

.tabs-action-btn:hover {
  background-color: var(--cudx-bg-hover);
  color: var(--cudx-text-primary);
}
</style>

<style>
.tabs-context-menu {
  position: fixed;
  z-index: 3000;
  min-width: 144px;
  padding: 4px;
  border-radius: 8px;
  background-color: var(--cudx-bg-elevated);
  border: 1px solid var(--cudx-border-color);
  box-shadow: var(--cudx-shadow-card);
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.tabs-context-menu .context-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 6px 10px;
  border: none;
  border-radius: 5px;
  background: transparent;
  color: var(--cudx-text-regular);
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.15s ease, color 0.15s ease;
}

.tabs-context-menu .context-item:hover:not(:disabled) {
  background-color: var(--cudx-bg-hover);
  color: var(--cudx-accent-text);
}

.tabs-context-menu .context-item:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.tabs-context-menu .context-divider {
  height: 1px;
  margin: 3px 6px;
  background-color: var(--cudx-border-lighter);
}
</style>
