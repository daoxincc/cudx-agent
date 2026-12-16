<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { Bell, Check, Delete, Promotion } from '@element-plus/icons-vue'
import {
  notifyApi,
  subscribeNotifyStream,
  type NoticeInboxItem,
  type NoticePushEvent
} from '../api/notify'
import { showApiError } from '../utils/http'
import CudxDrawer from './CudxDrawer.vue'
import CudxDialog from './CudxDialog.vue'
import BizUserSelector from './BizUserSelector.vue'

defineOptions({ name: 'BizNotifyBell' })

const router = useRouter()

const drawerVisible = ref(false)
const loading = ref(false)
const unreadCount = ref(0)
const filterTab = ref<'all' | 'unread'>('all')
const items = ref<NoticeInboxItem[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = 15

const sendDialogVisible = ref(false)
const sending = ref(false)
const sendForm = reactive({
  title: '',
  content: '',
  category: 'SYSTEM',
  level: 'INFO',
  linkUrl: '',
  targetType: 'USER' as 'USER' | 'ALL',
  recipientIds: [] as string[]
})

let streamAbort: AbortController | null = null
let reconnectTimer: number | null = null
let unmounted = false

const CATEGORY_LABEL: Record<string, string> = {
  SYSTEM: '系统通知',
  AUDIT_ALERT: '审计告警',
  APPROVAL: '审批提醒',
  AGENT_TASK: 'Agent 任务',
  SECURITY: '安全提醒'
}

function levelTagType(level: string) {
  if (level === 'URGENT') return 'danger'
  if (level === 'WARNING') return 'warning'
  return 'info'
}

function formatTime(val?: string | null) {
  if (!val) return ''
  return val.replace('T', ' ').slice(0, 19)
}

async function fetchUnreadCount() {
  try {
    const res = await notifyApi.countUnread()
    unreadCount.value = res?.unreadCount ?? 0
  } catch {
    // 通知服务未启动时静默降级，不影响主工作台使用
  }
}

async function loadInbox() {
  loading.value = true
  try {
    const res = await notifyApi.pageInbox({
      onlyUnread: filterTab.value === 'unread',
      pageNum: pageNum.value,
      pageSize
    })
    items.value = res.records || []
    total.value = res.total || 0
  } catch (err: any) {
    showApiError(err, '加载站内信失败')
  } finally {
    loading.value = false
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
    } catch {
      // ignore
    }
  }
  if (item.linkUrl) {
    drawerVisible.value = false
    router.push(item.linkUrl)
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
  } catch (err: any) {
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
  } catch (err: any) {
    showApiError(err, '删除失败')
  }
}

function openSendDialog() {
  sendForm.title = ''
  sendForm.content = ''
  sendForm.category = 'SYSTEM'
  sendForm.level = 'INFO'
  sendForm.linkUrl = ''
  sendForm.targetType = 'USER'
  sendForm.recipientIds = []
  sendDialogVisible.value = true
}

async function submitSendNotice() {
  if (!sendForm.title.trim()) {
    return ElMessage.warning('请输入通知标题')
  }
  if (sendForm.targetType === 'USER' && sendForm.recipientIds.length === 0) {
    return ElMessage.warning('请至少选择一位接收用户，或切换为“全体成员”')
  }
  sending.value = true
  try {
    const res = await notifyApi.sendNotice({
      title: sendForm.title.trim(),
      content: sendForm.content.trim(),
      category: sendForm.category,
      level: sendForm.level,
      linkUrl: sendForm.linkUrl.trim() || undefined,
      targetType: sendForm.targetType,
      recipientIds: sendForm.targetType === 'USER' ? sendForm.recipientIds : undefined
    })
    sendDialogVisible.value = false
    ElMessage.success(`通知已投递至消息队列（共 ${res?.recipientCount ?? 0} 位接收人）`)
  } catch (err: any) {
    showApiError(err, '发送通知失败')
  } finally {
    sending.value = false
  }
}

function handleIncomingNotice(event: NoticePushEvent) {
  unreadCount.value = event.unreadCount
  if (drawerVisible.value && pageNum.value === 1) {
    items.value = [event.item, ...items.value.filter((i) => i.recipientRecordId !== event.item.recipientRecordId)]
    total.value += 1
  }
  ElNotification({
    title: event.item.title,
    message: event.item.content || '您有一条新的站内信通知',
    type: event.item.level === 'URGENT' ? 'error' : event.item.level === 'WARNING' ? 'warning' : 'info',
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
  } catch {
    // 连接中断后自动退避重连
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
</script>

<template>
  <div class="notify-bell-root">
    <button type="button" class="bell-trigger" title="站内信通知" @click="openDrawer">
      <el-badge :value="unreadCount" :hidden="unreadCount <= 0" :max="99">
        <el-icon :size="18"><Bell /></el-icon>
      </el-badge>
    </button>

    <CudxDrawer v-model="drawerVisible" title="站内信通知" size="460px">
      <div class="notify-drawer-body">
        <div class="notify-toolbar">
          <el-radio-group v-model="filterTab" size="small" @change="handleTabChange">
            <el-radio-button value="all">全部</el-radio-button>
            <el-radio-button value="unread">未读 ({{ unreadCount }})</el-radio-button>
          </el-radio-group>
          <div class="notify-toolbar-actions">
            <AuthPermission perm="sys:notify:send">
              <el-button link type="primary" size="small" :icon="Promotion" @click="openSendDialog">
                发通知
              </el-button>
            </AuthPermission>
            <el-button
              link
              type="primary"
              size="small"
              :icon="Check"
              :disabled="unreadCount <= 0"
              @click="handleMarkAllRead"
            >
              全部已读
            </el-button>
          </div>
        </div>

        <div v-loading="loading" class="notify-list">
          <div
            v-for="item in items"
            :key="item.recipientRecordId"
            class="notify-card"
            :class="{ 'is-unread': !item.read, 'is-clickable': !!item.linkUrl || !item.read }"
            @click="handleItemClick(item)"
          >
            <div class="notify-card-head">
              <div class="notify-card-title-row">
                <span v-if="!item.read" class="unread-dot" />
                <el-tag :type="levelTagType(item.level)" size="small" effect="plain">
                  {{ CATEGORY_LABEL[item.category] || item.category }}
                </el-tag>
                <span class="notify-card-title">{{ item.title }}</span>
              </div>
              <el-button
                link
                type="danger"
                size="small"
                :icon="Delete"
                title="删除"
                @click.stop="handleDelete(item)"
              />
            </div>
            <div v-if="item.content" class="notify-card-content">{{ item.content }}</div>
            <div class="notify-card-meta">
              <span>{{ item.senderName || '系统通知' }}</span>
              <span>{{ formatTime(item.createdAt) }}</span>
            </div>
          </div>

          <el-empty v-if="!loading && items.length === 0" description="暂无站内信通知" :image-size="72" />
        </div>
      </div>

      <template #footer>
        <div class="notify-footer">
          <el-pagination
            v-if="total > pageSize"
            small
            background
            layout="prev, pager, next"
            :current-page="pageNum"
            :page-size="pageSize"
            :total="total"
            @current-change="handlePageChange"
          />
          <span v-else class="notify-total">共 {{ total }} 条</span>
          <el-button @click="drawerVisible = false">关闭</el-button>
        </div>
      </template>
    </CudxDrawer>

    <CudxDialog v-model="sendDialogVisible" title="发送站内信通知" width="520px">
      <el-form :model="sendForm" label-width="84px">
        <el-form-item label="发送范围" required>
          <el-radio-group v-model="sendForm.targetType">
            <el-radio value="USER">指定用户</el-radio>
            <el-radio value="ALL">全体成员</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="sendForm.targetType === 'USER'" label="接收用户" required>
          <BizUserSelector
            v-model="sendForm.recipientIds"
            multiple
            placeholder="请选择接收用户（支持按姓名/账号搜索多选）"
          />
        </el-form-item>
        <el-form-item v-else label="投递说明">
          <span class="send-scope-hint">将向当前租户下的全体启用状态用户实时推送该站内信</span>
        </el-form-item>
        <el-form-item label="通知标题" required>
          <el-input v-model="sendForm.title" maxlength="100" placeholder="请输入通知标题" />
        </el-form-item>
        <el-form-item label="消息分类">
          <el-select v-model="sendForm.category" style="width: 100%">
            <el-option label="系统通知 (SYSTEM)" value="SYSTEM" />
            <el-option label="审计告警 (AUDIT_ALERT)" value="AUDIT_ALERT" />
            <el-option label="审批提醒 (APPROVAL)" value="APPROVAL" />
            <el-option label="Agent 任务 (AGENT_TASK)" value="AGENT_TASK" />
            <el-option label="安全提醒 (SECURITY)" value="SECURITY" />
          </el-select>
        </el-form-item>
        <el-form-item label="紧急级别">
          <el-radio-group v-model="sendForm.level">
            <el-radio value="INFO">普通</el-radio>
            <el-radio value="WARNING">重要</el-radio>
            <el-radio value="URGENT">紧急</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="正文内容">
          <el-input v-model="sendForm.content" type="textarea" :rows="3" placeholder="请输入通知详细内容" />
        </el-form-item>
        <el-form-item label="跳转路径">
          <el-input v-model="sendForm.linkUrl" placeholder="可选，如 /audit/data-changes" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="sendDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="sending" @click="submitSendNotice">投递发送</el-button>
      </template>
    </CudxDialog>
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
  border: none;
  border-radius: 6px;
  background: transparent;
  color: #475569;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  transition: background 0.2s, color 0.2s;
}

.bell-trigger:hover {
  background: #f1f5f9;
  color: #409eff;
}

.notify-drawer-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: 100%;
}

.notify-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-shrink: 0;
}

.notify-toolbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.notify-list {
  flex: 1;
  min-height: 160px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.notify-card {
  padding: 12px 14px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #ffffff;
  transition: border-color 0.2s, background 0.2s;
}

.notify-card.is-unread {
  background: #f8fbff;
  border-color: #bfdbfe;
}

.notify-card.is-clickable {
  cursor: pointer;
}

.notify-card.is-clickable:hover {
  border-color: #409eff;
}

.notify-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.notify-card-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 1;
}

.unread-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #ef4444;
  flex-shrink: 0;
}

.notify-card-title {
  font-size: 13.5px;
  font-weight: 600;
  color: #111827;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.notify-card-content {
  margin-top: 6px;
  font-size: 12.5px;
  line-height: 1.55;
  color: #475569;
  white-space: pre-wrap;
  word-break: break-word;
}

.notify-card-meta {
  margin-top: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11.5px;
  color: #94a3b8;
}

.notify-footer {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.notify-total {
  font-size: 12px;
  color: #64748b;
}

.send-scope-hint {
  font-size: 12.5px;
  color: #64748b;
}
</style>
