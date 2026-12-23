<script setup lang="ts">
import { Check, View } from '@element-plus/icons-vue'
import type { PromptVersionItem } from '../../../api/prompt'
import { formatDateTime } from '../../../utils/date'
import AuthPermission from '../../../components/AuthPermission.vue'

defineProps<{
  versions: PromptVersionItem[]
  loading: boolean
}>()

const emit = defineEmits<{
  load: [version: PromptVersionItem]
  publish: [version: PromptVersionItem]
}>()
</script>

<template>
  <div class="versions-section">
    <h4 class="versions-title">不可变版本历史</h4>
    <el-table v-loading="loading" :data="versions" size="small" border>
      <el-table-column label="版本" width="90">
        <template #default="{ row }">
          <el-tag :type="row.isPublished ? 'success' : 'info'" size="small">
            v{{ row.versionNo }}{{ row.isPublished ? ' · 线上' : '' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="changeLog" label="变更说明" min-width="180" show-overflow-tooltip />
      <el-table-column label="创建时间" width="165">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="180">
        <template #default="{ row }">
          <el-button size="small" type="primary" link :icon="View" @click="emit('load', row)">
            载入编辑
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
              发布/回滚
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
