<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref, watch, type CSSProperties } from 'vue'
import { ChatDotRound, Close, FullScreen, ScaleToOriginal } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { useChatDrawerStore } from '@/stores/chatDrawer'
import { logWarn } from '@/utils/errorLog'
import CudxDrawer from './CudxDrawer.vue'

defineOptions({ name: 'BizChatFloat' })

const ChatWorkspace = defineAsyncComponent(() => import('@/views/agent/chat/Index.vue'))

const FAB_POS_STORAGE_KEY = 'cudx_chat_fab_pos'
const EDGE_MARGIN = 12
const DRAG_THRESHOLD = 5

const authStore = useAuthStore()
const chatDrawerStore = useChatDrawerStore()

const canUseChat = computed(() => authStore.hasPermission('menu:chat'))
// 首次打开后再懒挂载对话工作台；后续关闭抽屉仅隐藏，保留会话记录与流式状态
const hasMountedWorkspace = ref(false)

const fabRef = ref<{ $el?: HTMLElement } | null>(null)
const fabPos = ref<{ x: number; y: number } | null>(null)
const isDragging = ref(false)

let pointerId: number | null = null
let dragStartX = 0
let dragStartY = 0
let originX = 0
let originY = 0
let fabWidth = 116
let fabHeight = 46
let movedOverThreshold = false
let suppressNextClick = false

function clampPos(x: number, y: number, width = fabWidth, height = fabHeight) {
  const maxX = Math.max(EDGE_MARGIN, window.innerWidth - width - EDGE_MARGIN)
  const maxY = Math.max(EDGE_MARGIN, window.innerHeight - height - EDGE_MARGIN)
  return {
    x: Math.min(Math.max(EDGE_MARGIN, Math.round(x)), maxX),
    y: Math.min(Math.max(EDGE_MARGIN, Math.round(y)), maxY)
  }
}

function loadSavedPos() {
  try {
    const raw = localStorage.getItem(FAB_POS_STORAGE_KEY)
    if (!raw) return
    const parsed = JSON.parse(raw)
    if (typeof parsed?.x === 'number' && typeof parsed?.y === 'number') {
      const rect = fabRef.value?.$el?.getBoundingClientRect()
      if (rect && rect.width > 0 && rect.height > 0) {
        fabWidth = rect.width
        fabHeight = rect.height
      }
      fabPos.value = clampPos(parsed.x, parsed.y)
    }
  } catch (err: unknown) {
    logWarn('BizChatFloat', '读取悬浮按钮位置缓存失败，已清理损坏缓存', err)
    localStorage.removeItem(FAB_POS_STORAGE_KEY)
  }
}

function savePos(pos: { x: number; y: number }) {
  try {
    localStorage.setItem(FAB_POS_STORAGE_KEY, JSON.stringify(pos))
  } catch (err: unknown) {
    logWarn('BizChatFloat', '保存悬浮按钮位置到 localStorage 失败', err)
  }
}

function handlePointerDown(event: PointerEvent) {
  if (event.button !== 0) return
  const el = event.currentTarget as HTMLElement | null
  if (!el) return
  const rect = el.getBoundingClientRect()
  fabWidth = rect.width || fabWidth
  fabHeight = rect.height || fabHeight

  pointerId = event.pointerId
  dragStartX = event.clientX
  dragStartY = event.clientY
  originX = rect.left
  originY = rect.top
  movedOverThreshold = false

  window.addEventListener('pointermove', handlePointerMove)
  window.addEventListener('pointerup', handlePointerUp)
  window.addEventListener('pointercancel', handlePointerUp)
}

function handlePointerMove(event: PointerEvent) {
  if (pointerId !== null && event.pointerId !== pointerId) return
  const dx = event.clientX - dragStartX
  const dy = event.clientY - dragStartY
  if (!movedOverThreshold && Math.hypot(dx, dy) < DRAG_THRESHOLD) {
    return
  }
  movedOverThreshold = true
  isDragging.value = true
  fabPos.value = clampPos(originX + dx, originY + dy)
}

function handlePointerUp(event: PointerEvent) {
  if (pointerId !== null && event.pointerId !== pointerId) return
  cleanupDragListeners()
  if (movedOverThreshold && fabPos.value) {
    savePos(fabPos.value)
    suppressNextClick = true
    window.setTimeout(() => {
      suppressNextClick = false
    }, 0)
  }
  isDragging.value = false
  pointerId = null
}

function cleanupDragListeners() {
  window.removeEventListener('pointermove', handlePointerMove)
  window.removeEventListener('pointerup', handlePointerUp)
  window.removeEventListener('pointercancel', handlePointerUp)
}

function handleWindowResize() {
  if (!fabPos.value) return
  const rect = fabRef.value?.$el?.getBoundingClientRect()
  if (rect && rect.width > 0 && rect.height > 0) {
    fabWidth = rect.width
    fabHeight = rect.height
  }
  fabPos.value = clampPos(fabPos.value.x, fabPos.value.y)
}

function handleFabClick() {
  if (suppressNextClick) {
    suppressNextClick = false
    return
  }
  chatDrawerStore.open()
}

const fabStyle = computed<CSSProperties>(() => {
  if (!fabPos.value) return {}
  return {
    left: `${fabPos.value.x}px`,
    top: `${fabPos.value.y}px`,
    right: 'auto',
    bottom: 'auto'
  }
})

const tooltipPlacement = computed<'left' | 'right'>(() => {
  if (!fabPos.value) return 'left'
  return fabPos.value.x + fabWidth / 2 < window.innerWidth / 2 ? 'right' : 'left'
})

onMounted(() => {
  loadSavedPos()
  window.addEventListener('resize', handleWindowResize)
})

onBeforeUnmount(() => {
  cleanupDragListeners()
  window.removeEventListener('resize', handleWindowResize)
})

watch(
  () => chatDrawerStore.visible,
  (open) => {
    if (open && !hasMountedWorkspace.value) {
      hasMountedWorkspace.value = true
    }
  },
  { immediate: true }
)

// 切换组织或退出登录时，重置抽屉挂载态以便重新按当前身份加载会话
watch(
  () => [authStore.currentUser?.id, authStore.activeOrgId],
  ([userId, orgId], [prevUserId, prevOrgId]) => {
    if (userId !== prevUserId || orgId !== prevOrgId) {
      chatDrawerStore.reset()
      hasMountedWorkspace.value = false
    }
  }
)

const drawerSize = computed(() => (chatDrawerStore.expanded ? '100%' : 'min(1080px, 92vw)'))
const { t } = useI18n()
</script>

<template>
  <template v-if="canUseChat">
    <transition name="chat-fab-fade">
      <div v-show="!chatDrawerStore.visible" class="biz-chat-fab-wrap" :style="fabStyle">
        <!-- AI 正在生成回复，点击查看（可拖拽移动） / 打开 AI 对话工作台（可拖拽移动） -->
        <el-tooltip
          :disabled="isDragging || chatDrawerStore.visible"
          :content="chatDrawerStore.isStreaming ? t('common.chatFloatTipStreaming') : t('common.chatFloatTipIdle')"
          :placement="tooltipPlacement"
        >
          <!-- AI 对话工作台 -->
          <el-button
            ref="fabRef"
            type="primary"
            round
            size="large"
            :icon="ChatDotRound"
            class="biz-chat-fab"
            :class="{ 'is-streaming': chatDrawerStore.isStreaming, 'is-dragging': isDragging }"
            :aria-label="t('common.chatWorkspace')"
            @pointerdown="handlePointerDown"
            @click="handleFabClick"
          >
            <!-- AI 助手 -->
            <span>{{ t('common.chatAssistant') }}</span>
            <span v-if="chatDrawerStore.isStreaming" class="biz-chat-fab__pulse" />
          </el-button>
        </el-tooltip>
      </div>
    </transition>

    <CudxDrawer
      v-model="chatDrawerStore.visible"
      class="biz-chat-drawer"
      :size="drawerSize"
      :destroy-on-close="false"
      :close-on-click-modal="true"
      :show-close="false"
    >
      <template #header>
        <div class="biz-chat-drawer__header">
          <div class="biz-chat-drawer__title">
            <span class="biz-chat-drawer__badge">
              <el-icon :size="16"><ChatDotRound /></el-icon>
            </span>
            <!-- AI 对话工作台 -->
            <span>{{ t('common.chatWorkspace') }}</span>
            <span v-if="chatDrawerStore.isStreaming" class="biz-chat-drawer__streaming-tag">
              <span class="biz-chat-drawer__streaming-dot" />
              <!-- 生成中 -->
              {{ t('common.chatGenerating') }}
            </span>
          </div>
          <div class="biz-chat-drawer__actions">
            <!-- 还原窗口大小 / 全屏展开 -->
            <el-tooltip :content="chatDrawerStore.expanded ? t('common.chatRestoreSize') : t('common.chatExpandFull')" placement="bottom">
              <el-button
                text
                circle
                :icon="chatDrawerStore.expanded ? ScaleToOriginal : FullScreen"
                @click="chatDrawerStore.toggleExpand()"
              />
            </el-tooltip>
            <!-- 收起工作台（保留当前对话） -->
            <el-tooltip :content="t('common.chatMinimizeTip')" placement="bottom">
              <el-button text circle :icon="Close" @click="chatDrawerStore.close()" />
            </el-tooltip>
          </div>
        </div>
      </template>

      <div class="biz-chat-drawer__body">
        <ChatWorkspace v-if="hasMountedWorkspace" embedded />
      </div>
    </CudxDrawer>
  </template>
</template>

<style scoped>
.biz-chat-fab-wrap {
  position: fixed;
  right: 24px;
  bottom: 24px;
  z-index: 1500;
}

.biz-chat-fab {
  position: relative;
  height: 46px;
  padding: 0 20px;
  font-size: 14px;
  font-weight: 600;
  cursor: grab;
  touch-action: none;
  user-select: none;
  box-shadow: 0 10px 24px -6px rgba(64, 158, 255, 0.5), 0 4px 10px -2px rgba(15, 23, 42, 0.14);
  transition: transform 0.2s ease, box-shadow 0.2s ease;
}

.biz-chat-fab:hover {
  transform: translateY(-2px);
  box-shadow: 0 14px 28px -6px rgba(64, 158, 255, 0.6), 0 6px 14px -2px rgba(15, 23, 42, 0.18);
}

.biz-chat-fab:active {
  transform: translateY(0);
}

.biz-chat-fab.is-dragging {
  cursor: grabbing;
  transition: none;
  transform: scale(1.03);
  box-shadow: 0 18px 34px -6px rgba(64, 158, 255, 0.65), 0 8px 18px -2px rgba(15, 23, 42, 0.22);
}

.biz-chat-fab__pulse {
  position: absolute;
  top: -2px;
  right: -2px;
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: var(--el-color-success);
  border: 2px solid #ffffff;
  box-shadow: 0 0 0 0 rgba(103, 194, 58, 0.7);
  animation: chat-fab-pulse 1.5s infinite;
}

.chat-fab-fade-enter-active,
.chat-fab-fade-leave-active {
  transition: opacity 0.2s ease, transform 0.2s ease;
}

.chat-fab-fade-enter-from,
.chat-fab-fade-leave-to {
  opacity: 0;
  transform: scale(0.88) translateY(8px);
}

.biz-chat-drawer__header {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.biz-chat-drawer__title {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 15px;
  font-weight: 600;
  color: var(--cudx-text-primary);
}

.biz-chat-drawer__badge {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: linear-gradient(135deg, #2563eb 0%, #4f46e5 100%);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.biz-chat-drawer__streaming-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--cudx-accent-bg);
  border: 1px solid var(--cudx-accent-border);
  color: #1d4ed8;
  font-size: 12px;
  font-weight: 500;
}

.biz-chat-drawer__streaming-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #3b82f6;
  animation: chat-fab-pulse 1.2s infinite;
}

.biz-chat-drawer__actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.biz-chat-drawer__body {
  flex: 1;
  width: 100%;
  height: 100%;
  min-height: 0;
  display: flex;
  overflow: hidden;
}

@keyframes chat-fab-pulse {
  0% {
    box-shadow: 0 0 0 0 rgba(59, 130, 246, 0.55);
  }
  70% {
    box-shadow: 0 0 0 8px rgba(59, 130, 246, 0);
  }
  100% {
    box-shadow: 0 0 0 0 rgba(59, 130, 246, 0);
  }
}
</style>

<style>
.biz-chat-drawer > .el-drawer__header {
  padding: 12px 16px;
}

.biz-chat-drawer > .el-drawer__body {
  padding: 0 !important;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
</style>
