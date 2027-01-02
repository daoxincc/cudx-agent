<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { AuditArchiveLogItem } from '@/api/audit'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import CudxTable from '@/components/CudxTable.vue'
import { useDict } from '@/composables/useDict'
import { formatDateTime } from '@/utils/date'

defineProps<{
  archives: AuditArchiveLogItem[]
  loading: boolean
  downloadingId: string | null
}>()

const emit = defineEmits<{
  download: [row: AuditArchiveLogItem]
}>()

const { t } = useI18n()
useDict('audit_archive_category', 'audit_archive_status')

function extractArchiveFilename(path?: string | null): string {
  if (!path || path.trim() === '' || path.trim() === '-') {
    return '-'
  }
  const normalized = path.replace(/\\/g, '/')
  const segments = normalized.split('/')
  return segments[segments.length - 1] || '-'
}
</script>

<template>
  <CudxTable
    :data="archives"
    :loading="loading"
    :pagination="false"
    :show-search-actions="false"
    stripe
    row-key="id"
  >
    <!-- 执行时间 -->
    <el-table-column prop="createdAt" :label="t('ops.audit.overview.colExecTime')" width="170">
      <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
    </el-table-column>
    <!-- 审计类型 -->
    <el-table-column prop="auditType" :label="t('ops.audit.overview.colAuditType')" width="150">
      <template #default="{ row }">
        <BizDictTag code="audit_archive_category" :value="row.auditType" />
      </template>
    </el-table-column>
    <!-- 截止时间 -->
    <el-table-column prop="cutoffTime" :label="t('ops.audit.overview.colCutoffTime')" width="170">
      <template #default="{ row }">{{ formatDateTime(row.cutoffTime) }}</template>
    </el-table-column>
    <!-- 归档条数 -->
    <el-table-column prop="recordCount" :label="t('ops.audit.overview.colRecordCount')" width="100" />
    <!-- 归档文件 -->
    <el-table-column prop="archivePath" :label="t('ops.audit.overview.colArchiveFile')" min-width="240" show-overflow-tooltip>
      <template #default="{ row }">
        <span>{{ extractArchiveFilename(row.archivePath) }}</span>
      </template>
    </el-table-column>
    <!-- 文件 SHA-256 摘要 -->
    <el-table-column prop="fileSha256" :label="t('ops.audit.overview.colFileSha256')" min-width="200" show-overflow-tooltip>
      <template #default="{ row }">
        <CudxCopyText v-if="row.fileSha256 && row.fileSha256 !== '-'" :text="row.fileSha256" />
        <span v-else>-</span>
      </template>
    </el-table-column>
    <!-- 触发人 -->
    <el-table-column prop="triggeredBy" :label="t('ops.audit.overview.colTriggeredBy')" width="120" show-overflow-tooltip />
    <!-- 状态 -->
    <el-table-column prop="status" :label="t('common.status')" width="100">
      <template #default="{ row }">
        <BizDictTag code="audit_archive_status" :value="row.status" />
      </template>
    </el-table-column>
    <!-- 操作 -->
    <el-table-column :label="t('common.actions')" width="110" fixed="right">
      <template #default="{ row }">
        <AuthPermission perm="audit:export">
          <CudxLinkButton
            v-if="row.status === 'SUCCESS'"
            preset="download"
            :loading="downloadingId === row.id"
            @click="emit('download', row)"
          >
            <!-- 下载 -->
            {{ t('ops.audit.overview.downloadArchive') }}
          </CudxLinkButton>
          <span v-else class="muted-text">-</span>
        </AuthPermission>
      </template>
    </el-table-column>
  </CudxTable>
</template>

<style scoped>
.muted-text {
  color: var(--cudx-text-placeholder);
  font-size: 12px;
}
</style>
