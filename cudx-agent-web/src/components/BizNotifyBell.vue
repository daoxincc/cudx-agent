<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { Bell } from '@element-plus/icons-vue'
import {
  notifyApi,
  subscribeNotifyStream,
  type NoticeInboxItem,
  type NoticePushEvent
} from '@/api/notify'
import { showApiError } from '@/utils/http'
import { logWarn } from '@/utils/errorLog'
import NotifyInboxDrawer from './notify/NotifyInboxDrawer.vue'
import NotifySendDialog from './notify/NotifySendDialog.vue'

defineOptions({ name: 'BizNotifyBell' })

const router = useRouter()

const drawerVisible = shallowRef(false)
const loading = shallowRef(false)
const unreadCount = shallowRef(0)
const filterTab = shallowRef<'all' | 'unread'>('all')
const items = ref<NoticeInboxItem[]>([])
const total = shallowRef(0)
const pageNum = shallowRef(1)
const pageSize = 15
const sendDialogRef = ref<InstanceType<typeof NotifySendDialog> | null>(null)

let streamAbort: AbortController | null = null
let reconnectTimer: number | null = null
let unmounted = false
let inboxLoadSeq = 0

async function fetchUnreadCount() {
  try {
    const res = await notifyApi.countUnread()
    unreadCount.value = res?.unreadCount ?? 0
  } catch (err: unknown) {
    logWarn('BizNotifyBell', '获取未读站内信数量失败，已降级保持当前计数', err)
  }
}

async function loadInbox() {
  const seq = ++inboxLoadSeq
  loading.value = true
  try {
    const res = await notifyApi.pageInbox({
      onlyUnread: filterTab.value === 'unread',
      pageNum: pageNum.value,
      pageSize
    })
    if (seq !== inboxLoadSeq) return
    items.value = res.records || []
    total.value = res.total || 0
  } catch (err: unknown) {
    if (seq !== inboxLoadSeq) return
    showApiError(err, '加载站内信失败')
  } finally {
    if (seq === inboxLoadSeq) {
      loading.value = false
    }
  }
}

function openDrawer() {
  drawerVisible.value = true
  pageNum.value = 1
  void loadInbox()
}

function handleTabChange() {
  pageNum.value = 1
  void loadInbox()
}

function handlePageChange(next: number) {
  pageNum.value = next
  void loadInbox()
}

async function handleItemClick(item: NoticeInboxItem) {
  if (!item.read) {
    try {
      await notifyApi.markRead(item.recipientRecordId)
      item.read = true
      unreadCount.value = Math.max(0, unreadCount.value - 1)
    } catch (err: unknown) {
      logWarn('BizNotifyBell', '标记站内信已读失败', err)
    }
  }
  if (item.linkUrl) {
    drawerVisible.value = false
    void router.push(item.linkUrl)
  }
}

async function handleMarkAllRead() {
  try {
    await notifyApi.markAllRead()
    unreadCount.value = 0
    items.value.forEach((it) => {
      it.read = true
    })
    if (filterTab.value === 'unread') {
      items.value = []
      total.value = 0
    }
    ElMessage.success('已全部标记为已读')
  } catch (err: unknown) {
    showApiError(err, '操作失败')
  }
}

async function handleDelete(item: NoticeInboxItem) {
  try {
    await notifyApi.deleteNotice(item.recipientRecordId)
    if (!item.read) {
      unreadCount.value = Math.max(0, unreadCount.value - 1)
    }
    await loadInbox()
  } catch (err: unknown) {
    showApiError(err, '删除失败')
  }
}

function handleIncomingNotice(event: NoticePushEvent) {
  unreadCount.value = event.unreadCount
  if (drawerVisible.value && pageNum.value === 1) {
    items.value = [
      event.item,
      ...items.value.filter((i) => i.recipientRecordId !== event.item.recipientRecordId)
    ]
    total.value += 1
  }
  ElNotification({
    title: event.item.title,
    message: event.item.content || '您有一条新的站内信通知',
    type:
      event.item.level === 'URGENT'
        ? 'error'
        : event.item.level === 'WARNING'
          ? 'warning'
          : 'info',
    duration: 4500,
    onClick: () => {
      void handleItemClick(event.item)
    }
  })
}

async function startStream() {
  if (unmounted) return
  streamAbort?.abort()
  streamAbort = new AbortController()
  try {
    await subscribeNotifyStream(
      {
        onConnected: (count) => {
          unreadCount.value = count
        },
        onNotice: handleIncomingNotice
      },
      streamAbort.signal
    )
  } catch (err: unknown) {
    if (!unmounted) {
      logWarn('BizNotifyBell', '站内信 SSE 连接中断，8 秒后自动重连', err)
    }
  }
  if (!unmounted) {
    reconnectTimer = window.setTimeout(() => {
      void startStream()
    }, 8000)
  }
}

onMounted(() => {
  void fetchUnreadCount()
  void startStream()
})

onBeforeUnmount(() => {
  unmounted = true
  streamAbort?.abort()
  if (reconnectTimer !== null) {
    window.clearTimeout(reconnectTimer)
  }
})
const { t } = useI18n()
</script>

<template>
  <div class="notify-bell-root">
    <!-- 站内信通知 -->
    <button type="button" class="bell-trigger" :title="t('common.notifyTitle')" @click="openDrawer">
      <el-badge :value="unreadCount" :hidden="unreadCount <= 0" :max="99">
        <el-icon :size="18"><Bell /></el-icon>
      </el-badge>
    </button>

    <NotifyInboxDrawer
      v-model:visible="drawerVisible"
      v-model:filter-tab="filterTab"
      :loading="loading"
      :unread-count="unreadCount"
      :items="items"
      :total="total"
      :page-num="pageNum"
      :page-size="pageSize"
      @tab-change="handleTabChange"
      @page-change="handlePageChange"
      @item-click="handleItemClick"
      @mark-all-read="handleMarkAllRead"
      @delete-item="handleDelete"
      @open-send="sendDialogRef?.open()"
    />

    <NotifySendDialog ref="sendDialogRef" />
  </div>
</template>

<style scoped>
.notify-bell-root {
  display: inline-flex;
  align-items: center;
}

.bell-trigger {
  width: 34px;
  height: 34px;
  padding: 0;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--cudx-text-secondary);
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  line-height: 1;
  transition: background 0.2s, color 0.2s;
}

.bell-trigger :deep(.el-badge) {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  line-height: 1;
}

.bell-trigger:hover {
  background: var(--cudx-bg-muted);
  color: var(--el-color-primary);
}
</style>
