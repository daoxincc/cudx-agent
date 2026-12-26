<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { Check, View } from '@element-plus/icons-vue'
import type { PromptVersionItem } from '@/api/prompt'
import { formatDateTime } from '@/utils/date'
import AuthPermission from '@/components/AuthPermission.vue'

defineProps<{
  versions: PromptVersionItem[]
  loading: boolean
}>()

const emit = defineEmits<{
  load: [version: PromptVersionItem]
  publish: [version: PromptVersionItem]
}>()

const { t } = useI18n()
</script>

<template>
  <div class="versions-section">
    <!-- 不可变版本历史 -->
    <h4 class="versions-title">{{ t('agent.prompts.versionHistoryTitle') }}</h4>
    <el-table v-loading="loading" :data="versions" size="small" border>
      <!-- 版本 -->
      <el-table-column :label="t('agent.prompts.colVersion')" width="90">
        <template #default="{ row }">
          <el-tag :type="row.isPublished ? 'success' : 'info'" size="small">
            <!-- · 线上 -->
            v{{ row.versionNo }}{{ row.isPublished ? t('agent.prompts.onlineTag') : '' }}
          </el-tag>
        </template>
      </el-table-column>
      <!-- 变更说明 -->
      <el-table-column prop="changeLog" :label="t('agent.prompts.colChangeLog')" min-width="180" show-overflow-tooltip />
      <!-- 创建时间 -->
      <el-table-column :label="t('common.createdAt')" width="165">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="180">
        <template #default="{ row }">
          <el-button size="small" type="primary" link :icon="View" @click="emit('load', row)">
            <!-- 载入编辑 -->
            {{ t('agent.prompts.loadToEditor') }}
          </el-button>
          <AuthPermission perm="prompt:manage">
            <el-button
              v-if="!row.isPublished"
              size="small"
              type="success"
              link
              :icon="Check"
              @click="emit('publish', row)"
            >
              <!-- 发布/回滚 -->
              {{ t('agent.prompts.publishOrRollback') }}
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<style scoped>
.versions-section {
  margin-top: 12px;
}

.versions-title {
  margin: 0 0 8px;
}
</style>
