<script setup lang="ts">
import { formatDateTime } from '@/utils/date'
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { CopyDocument, Download, Refresh, View } from '@element-plus/icons-vue'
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

async function copyTraceId(traceId?: string | null) {
  if (!traceId || traceId === 'N/A') return
  try {
    await navigator.clipboard.writeText(traceId)
    ElMessage.success('已复制 TraceId')
  } catch {
    ElMessage.warning('复制失败，请手动选中复制')
  }
}

async function onExport(format: 'xlsx' | 'json') {
  exporting.value = true
  try {
    await exportDataChangesFile(format, { ...query })
    ElMessage.success(`已导出带合规水印的 ${format.toUpperCase()} 文件`)
  } catch (e: any) {
    showApiError(e, '导出失败')
  } finally {
    exporting.value = false
  }
}

</script>

<template>
  <CudxPage title="数据变更日志" subtitle="记录核心业务表变更前后快照、字段级 Diff 高亮与防篡改 SHA-256 哈希校验">
    <template #actions>
      <AuthPermission perm="audit:export">
        <el-button :icon="Download" :loading="exporting" @click="onExport('xlsx')">导出 Excel</el-button>
        <el-button :icon="Download" :loading="exporting" @click="onExport('json')">导出 JSON</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="loadDataChanges"
      :query="query"
      row-key="id"
      error-message="加载数据变更审计日志失败"
    >
      <template #search="{ search }">
        <BizDictSelect
          v-model="query.bizModule"
          code="audit_biz_module"
          placeholder="业务模块"
          style="width: 130px"
          @change="search"
        />
        <el-input
          v-model="query.bizTable"
          placeholder="数据表名"
          clearable
          style="width: 145px"
          @keyup.enter="search"
          @clear="search"
        />
        <BizDictSelect
          v-model="query.action"
          code="audit_change_action"
          placeholder="动作类型"
          style="width: 135px"
          @change="search"
        />
        <BizDictSelect
          v-model="query.actorType"
          code="audit_operator_type"
          placeholder="操作主体"
          style="width: 120px"
          @change="search"
        />
        <el-input
          v-model="query.actorName"
          placeholder="操作人"
          clearable
          style="width: 130px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-input
          v-model="query.traceId"
          placeholder="TraceId 精准检索"
          clearable
          style="width: 210px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <el-table-column prop="createdAt" label="变更时间" width="170">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column prop="bizModule" label="模块" width="105">
        <template #default="{ row }">
          <BizDictTag code="audit_biz_module" :value="row.bizModule" effect="plain" />
        </template>
      </el-table-column>
      <el-table-column prop="bizTable" label="数据表" width="145" show-overflow-tooltip />
      <el-table-column prop="action" label="动作" width="95">
        <template #default="{ row }">
          <BizDictTag code="audit_change_action" :value="row.action" />
        </template>
      </el-table-column>
      <el-table-column label="操作主体" width="155">
        <template #default="{ row }">
          <BizDictTag code="audit_operator_type" :value="row.actorType" effect="plain" style="margin-right: 4px" />
          <span>{{ row.actorName }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="traceId" label="TraceId" width="195">
        <template #default="{ row }">
          <div v-if="row.traceId && row.traceId !== 'N/A'" class="trace-cell">
            <el-tooltip v-if="isAgentTrace(row)" content="点击查看关联的 Agent 审计轨迹" placement="top">
              <el-link type="primary" class="trace-link" @click="jumpToAgentTrace(row.traceId)">
                {{ row.traceId }}
              </el-link>
            </el-tooltip>
            <span v-else class="trace-text" :title="row.traceId">{{ row.traceId }}</span>
            <el-tooltip content="复制 TraceId" placement="top">
              <el-button
                link
                size="small"
                :icon="CopyDocument"
                class="trace-copy-btn"
                @click="copyTraceId(row.traceId)"
              />
            </el-tooltip>
          </div>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column prop="reason" label="变更原因" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <span>{{ row.reason || '-' }}</span>
          <el-tag
            v-if="row.changedFields && row.changedFields.length > 0"
            size="small"
            type="info"
            effect="plain"
            class="diff-count-tag"
          >
            {{ row.changedFields.length }} 项变更
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="详情" width="105" fixed="right">
        <template #default="{ row }">
          <el-button type="primary" link size="small" :icon="View" @click="detailDrawerRef?.open(row)">
            查看详情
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
  color: #475569;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 145px;
}

.trace-copy-btn {
  color: #94a3b8;
  padding: 0 2px;
  flex-shrink: 0;
}

.trace-copy-btn:hover {
  color: #409eff;
}
</style>
