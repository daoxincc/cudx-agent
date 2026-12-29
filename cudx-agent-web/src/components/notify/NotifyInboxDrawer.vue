<script setup lang="ts">
import { Check, Delete, Promotion } from '@element-plus/icons-vue'
import type { NoticeInboxItem } from '@/api/notify'
import { formatDateTime } from '@/utils/date'
import { useDict } from '@/composables/useDict'
import { i18n } from '@/locales'
import CudxDrawer from '@/components/CudxDrawer.vue'

const t = i18n.global.t

defineProps<{
  loading: boolean
  unreadCount: number
  items: NoticeInboxItem[]
  total: number
  pageNum: number
  pageSize: number
}>()

const visible = defineModel<boolean>('visible', { required: true })
const filterTab = defineModel<'all' | 'unread'>('filterTab', { required: true })

const emit = defineEmits<{
  'tab-change': []
  'page-change': [page: number]
  'item-click': [item: NoticeInboxItem]
  'mark-all-read': []
  'delete-item': [item: NoticeInboxItem]
  'open-send': []
}>()

const { getLabel: getDictLabel, getTagType: getDictTagType } = useDict(
  'sys_notice_category',
  'sys_notice_level'
)
</script>

<template>
  <!-- 站内信通知 -->
  <CudxDrawer v-model="visible" :title="t('common.notifyTitle')" size="460px">
    <div class="notify-drawer-body">
      <div class="notify-toolbar">
        <el-radio-group v-model="filterTab" size="small" @change="emit('tab-change')">
          <!-- 全部 -->
          <el-radio-button value="all">{{ t('common.all') }}</el-radio-button>
          <el-radio-button value="unread">
            <!-- 未读 ({count}) -->
            {{ t('components.notify.unreadWithCount', { count: unreadCount }) }}
          </el-radio-button>
        </el-radio-group>
        <div class="notify-toolbar-actions">
          <AuthPermission perm="sys:notify:send">
            <el-button link type="primary" size="small" :icon="Promotion" @click="emit('open-send')">
              <!-- 发通知 -->
              {{ t('components.notify.sendNotice') }}
            </el-button>
          </AuthPermission>
          <el-button
            link
            type="primary"
            size="small"
            :icon="Check"
            :disabled="unreadCount <= 0"
            @click="emit('mark-all-read')"
          >
            <!-- 全部已读 -->
            {{ t('components.notify.markAllRead') }}
          </el-button>
        </div>
      </div>

      <div v-loading="loading" class="notify-list">
        <div
          v-for="item in items"
          :key="item.recipientRecordId"
          class="notify-card"
          :class="{ 'is-unread': !item.read, 'is-clickable': !!item.linkUrl || !item.read }"
          @click="emit('item-click', item)"
        >
          <div class="notify-card-head">
            <div class="notify-card-title-row">
              <span v-if="!item.read" class="unread-dot" />
              <el-tag
                :type="getDictTagType('sys_notice_level', item.level) || 'info'"
                size="small"
                effect="plain"
              >
                {{ getDictLabel('sys_notice_category', item.category, item.category) }}
              </el-tag>
              <span class="notify-card-title">{{ item.title }}</span>
            </div>
            <!-- 删除 -->
            <el-button
              link
              type="danger"
              size="small"
              :icon="Delete"
              :title="t('common.delete')"
              @click.stop="emit('delete-item', item)"
            />
          </div>
          <div v-if="item.content" class="notify-card-content">{{ item.content }}</div>
          <div class="notify-card-meta">
            <!-- 系统通知 -->
            <span>{{ item.senderName || t('components.notify.systemNotice') }}</span>
            <span>{{ formatDateTime(item.createdAt, '') }}</span>
          </div>
        </div>

        <!-- 暂无站内信通知 -->
        <el-empty
          v-if="!loading && items.length === 0"
          :description="t('components.notify.emptyInbox')"
          :image-size="72"
        />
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
          @current-change="(p: number) => emit('page-change', p)"
        />
        <!-- 共 {total} 条 -->
        <span v-else class="notify-total">{{ t('components.notify.totalCount', { total }) }}</span>
        <!-- 关闭 -->
        <el-button @click="visible = false">{{ t('common.close') }}</el-button>
      </div>
    </template>
  </CudxDrawer>
</template>

<style scoped>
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
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  background: var(--cudx-bg-surface);
  transition: border-color 0.2s, background 0.2s;
}

.notify-card.is-unread {
  background: var(--cudx-accent-bg);
  border-color: var(--cudx-accent-border);
}

.notify-card.is-clickable {
  cursor: pointer;
}

.notify-card.is-clickable:hover {
  border-color: var(--el-color-primary);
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
  color: var(--cudx-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.notify-card-content {
  margin-top: 6px;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--cudx-text-secondary);
  white-space: pre-wrap;
  word-break: break-word;
}

.notify-card-meta {
  margin-top: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11.5px;
  color: var(--cudx-text-placeholder);
}

.notify-footer {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.notify-total {
  font-size: 12px;
  color: var(--cudx-text-muted);
}
</style>
