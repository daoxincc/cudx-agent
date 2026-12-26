<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { formatDateTime } from '@/utils/date'
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Download, Refresh, View } from '@element-plus/icons-vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import DetailDrawer from './DetailDrawer.vue'
import {
  exportDataChangesFile,
  fetchDataChangeAudits,
  type DataChangeAuditItem
} from '@/api/audit'
import { showApiError } from '@/utils/http'

defineOptions({ name: 'AuditDataChangesView' })

const router = useRouter()
const tableRef = ref<CudxTableInstance<DataChangeAuditItem> | null>(null)
const detailDrawerRef = ref<InstanceType<typeof DetailDrawer> | null>(null)
const exporting = ref(false)

const query = reactive({
  bizModule: '',
  bizTable: '',
  action: '',
  actorType: '',
  actorName: '',
  traceId: ''
})

async function loadDataChanges(params: Record<string, unknown>) {
  return fetchDataChangeAudits(params)
}

function isAgentTrace(row: DataChangeAuditItem): boolean {
  return row.actorType === 'AGENT' && Boolean(row.traceId) && row.traceId !== 'N/A'
}

function jumpToAgentTrace(traceId?: string | null) {
  if (!traceId || traceId === 'N/A') return
  router.push({ path: '/audit/agent-traces', query: { traceId } })
}

async function onExport(format: 'xlsx' | 'json') {
  exporting.value = true
  try {
    await exportDataChangesFile(format, { ...query })
    ElMessage.success(t('ops.audit.exportSuccess', { format: format.toUpperCase() }))
  } catch (e: any) {
    showApiError(e, t('ops.audit.exportFailed'))
  } finally {
    exporting.value = false
  }
}

const { t } = useI18n()
</script>

<template>
  <CudxPage :title="t('pages.audit.dataChangesTitle')" :subtitle="t('ops.audit.dataChanges.subtitle')">
    <template #actions>
      <AuthPermission perm="audit:export">
        <el-button :icon="Download" :loading="exporting" @click="onExport('xlsx')">{{ t('common.export') }} Excel</el-button>
        <el-button :icon="Download" :loading="exporting" @click="onExport('json')">{{ t('common.export') }} JSON</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="loadDataChanges"
      :query="query"
      row-key="id"
      :error-message="t('ops.audit.dataChanges.loadFailed')"
    >
      <template #search="{ search }">
        <BizDictSelect
          v-model="query.bizModule"
          code="audit_biz_module"
          :placeholder="t('ops.audit.dataChanges.bizModule')"
          style="width: 130px"
          @change="search"
        />
        <el-input
          v-model="query.bizTable"
          :placeholder="t('ops.audit.dataChanges.bizTable')"
          clearable
          style="width: 145px"
          @keyup.enter="search"
          @clear="search"
        />
        <BizDictSelect
          v-model="query.action"
          code="audit_change_action"
          :placeholder="t('ops.audit.dataChanges.actionType')"
          style="width: 135px"
          @change="search"
        />
        <BizDictSelect
          v-model="query.actorType"
          code="audit_operator_type"
          :placeholder="t('ops.audit.dataChanges.actorType')"
          style="width: 120px"
          @change="search"
        />
        <el-input
          v-model="query.actorName"
          :placeholder="t('ops.audit.dataChanges.actorName')"
          clearable
          style="width: 130px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-input
          v-model="query.traceId"
          :placeholder="t('ops.audit.traceIdPlaceholder')"
          clearable
          style="width: 210px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <el-table-column prop="createdAt" :label="t('ops.audit.dataChanges.colChangedAt')" width="170">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column prop="bizModule" :label="t('ops.audit.dataChanges.colModule')" width="105">
        <template #default="{ row }">
          <BizDictTag code="audit_biz_module" :value="row.bizModule" effect="plain" />
        </template>
      </el-table-column>
      <el-table-column prop="bizTable" :label="t('ops.audit.dataChanges.colTable')" width="145" show-overflow-tooltip />
      <el-table-column prop="action" :label="t('ops.audit.dataChanges.colAction')" width="95">
        <template #default="{ row }">
          <BizDictTag code="audit_change_action" :value="row.action" />
        </template>
      </el-table-column>
      <el-table-column :label="t('ops.audit.dataChanges.actorType')" width="155">
        <template #default="{ row }">
          <BizDictTag code="audit_operator_type" :value="row.actorType" effect="plain" style="margin-right: 4px" />
          <span>{{ row.actorName }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="traceId" label="TraceId" width="195">
        <template #default="{ row }">
          <CudxCopyText
            :text="row.traceId"
            label="TraceId"
            ellipsis
            max-width="145px"
            :clickable="isAgentTrace(row)"
            :click-tooltip="t('ops.audit.clickToViewAgentTrace')"
            @click="jumpToAgentTrace"
          />
        </template>
      </el-table-column>
      <el-table-column prop="reason" :label="t('ops.audit.dataChanges.colReason')" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <span>{{ row.reason || '-' }}</span>
          <el-tag
            v-if="row.changedFields && row.changedFields.length > 0"
            size="small"
            type="info"
            effect="plain"
            class="diff-count-tag"
          >
            {{ t('ops.audit.dataChanges.changedFieldsCount', { count: row.changedFields.length }) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('ops.audit.detail')" width="105" fixed="right">
        <template #default="{ row }">
          <el-button type="primary" link size="small" :icon="View" @click="detailDrawerRef?.open(row)">
            {{ t('ops.audit.viewDetail') }}
          </el-button>
        </template>
      </el-table-column>
    </CudxTable>

    <DetailDrawer ref="detailDrawerRef" @jump-trace="jumpToAgentTrace" />
  </CudxPage>
</template>

<style scoped>
.diff-count-tag {
  margin-left: 6px;
}

.trace-cell {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
}

.trace-link {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 145px;
}

.trace-text {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  color: var(--cudx-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 145px;
}

.trace-copy-btn {
  color: var(--cudx-text-placeholder);
  padding: 0 2px;
  flex-shrink: 0;
}

.trace-copy-btn:hover {
  color: #409eff;
}
</style>
