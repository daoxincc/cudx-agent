<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Download, Refresh, View } from '@element-plus/icons-vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import AuthPermission from '../../../components/AuthPermission.vue'
import DetailDrawer from './DetailDrawer.vue'
import {
  exportDataChangesFile,
  fetchDataChangeAudits,
  type DataChangeAuditItem
} from '../../../api/audit'
import { showApiError } from '../../../utils/http'

defineOptions({ name: 'AuditDataChangesView' })

const router = useRouter()
const tableRef = ref<InstanceType<typeof CudxTable<DataChangeAuditItem>> | null>(null)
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

function jumpToAgentTrace(traceId?: string | null) {
  if (!traceId || traceId === 'N/A') return
  router.push({ path: '/audit/agent-traces', query: { traceId } })
}

async function onExport(format: 'csv' | 'json') {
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

function actionTagType(action: string) {
  if (action === 'CREATE') return 'success'
  if (action === 'UPDATE') return 'warning'
  if (action === 'DELETE') return 'danger'
  return 'info'
}

function formatTime(val?: string | null) {
  if (!val) return '-'
  return val.replace('T', ' ').slice(0, 19)
}
</script>

<template>
  <CudxPage title="数据变更日志" subtitle="记录核心业务表变更前后快照、字段级 Diff 高亮与防篡改 SHA-256 哈希校验">
    <template #actions>
      <AuthPermission perm="audit:export">
        <el-button :icon="Download" :loading="exporting" @click="onExport('csv')">导出 CSV</el-button>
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
        <el-select v-model="query.bizModule" placeholder="业务模块" clearable style="width: 130px" @change="search">
          <el-option label="系统管理" value="system" />
          <el-option label="文件存储" value="file-storage" />
          <el-option label="平台管理" value="platform" />
          <el-option label="知识库" value="retrieval" />
          <el-option label="Agent" value="agent" />
        </el-select>
        <el-input
          v-model="query.bizTable"
          placeholder="数据表名"
          clearable
          style="width: 145px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-select v-model="query.action" placeholder="动作类型" clearable style="width: 135px" @change="search">
          <el-option label="新增 (CREATE)" value="CREATE" />
          <el-option label="修改 (UPDATE)" value="UPDATE" />
          <el-option label="删除 (DELETE)" value="DELETE" />
        </el-select>
        <el-select v-model="query.actorType" placeholder="操作主体" clearable style="width: 120px" @change="search">
          <el-option label="人工用户" value="USER" />
          <el-option label="Agent" value="AGENT" />
          <el-option label="系统任务" value="SYSTEM" />
        </el-select>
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
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column prop="bizModule" label="模块" width="95" />
      <el-table-column prop="bizTable" label="数据表" width="145" show-overflow-tooltip />
      <el-table-column prop="action" label="动作" width="95">
        <template #default="{ row }">
          <el-tag :type="actionTagType(row.action)" size="small">{{ row.action }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="变更字段" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <el-tag
            v-for="diff in (row.changedFields || []).slice(0, 3)"
            :key="diff.field"
            size="small"
            class="field-chip"
            :type="diff.changeType === 'ADDED' ? 'success' : diff.changeType === 'REMOVED' ? 'danger' : 'warning'"
          >
            {{ diff.field }}
          </el-tag>
          <span v-if="(row.changedFields || []).length > 3" class="more-count">
            +{{ row.changedFields.length - 3 }}
          </span>
          <span v-if="!row.changedFields || row.changedFields.length === 0">-</span>
        </template>
      </el-table-column>
      <el-table-column label="操作主体" width="145">
        <template #default="{ row }">
          <el-tag size="small" effect="plain" style="margin-right: 4px">{{ row.actorType }}</el-tag>
          <span>{{ row.actorName }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="traceId" label="TraceId（点击联动）" width="190" show-overflow-tooltip>
        <template #default="{ row }">
          <el-link
            v-if="row.traceId && row.traceId !== 'N/A'"
            type="primary"
            @click="jumpToAgentTrace(row.traceId)"
          >
            {{ row.traceId }}
          </el-link>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column prop="reason" label="变更原因" min-width="140" show-overflow-tooltip />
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
.field-chip {
  margin-right: 4px;
}
.more-count {
  font-size: 12px;
  color: #6b7280;
}
</style>
