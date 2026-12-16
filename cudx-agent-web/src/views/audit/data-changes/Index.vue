<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Download, View } from '@element-plus/icons-vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import {
  exportDataChangesFile,
  fetchDataChangeAudits,
  type DataChangeAuditItem
} from '../../../api/audit'
import { showApiError } from '../../../utils/http'

defineOptions({ name: 'AuditDataChangesView' })

const router = useRouter()
const tableRef = ref<InstanceType<typeof CudxTable> | null>(null)
const exporting = ref(false)
const detailVisible = ref(false)
const currentRow = ref<DataChangeAuditItem | null>(null)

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

function openDetail(row: DataChangeAuditItem) {
  currentRow.value = row
  detailVisible.value = true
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

function diffRowClass(changeType: string) {
  if (changeType === 'ADDED') return 'diff-added'
  if (changeType === 'REMOVED') return 'diff-removed'
  return 'diff-modified'
}

function formatVal(v: unknown) {
  if (v === null || v === undefined) return 'null'
  return typeof v === 'object' ? JSON.stringify(v) : String(v)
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
      <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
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
      <el-table-column label="详情" width="95" fixed="right">
        <template #default="{ row }">
          <el-button type="primary" link size="small" :icon="View" @click="openDetail(row)">查看详情</el-button>
        </template>
      </el-table-column>
    </CudxTable>

    <!-- 执行 SQL、字段级 Diff 与快照对比抽屉 -->
    <CudxDrawer v-model="detailVisible" title="数据变更详情（敏感字段已脱敏）" size="820px">
      <template v-if="currentRow">
        <el-descriptions :column="3" border size="small" style="margin-bottom: 14px">
          <el-descriptions-item label="业务表">{{ currentRow.bizModule }}.{{ currentRow.bizTable }}</el-descriptions-item>
          <el-descriptions-item label="业务单据 ID">{{ currentRow.bizId || '-' }}</el-descriptions-item>
          <el-descriptions-item label="动作">{{ currentRow.action }}</el-descriptions-item>
          <el-descriptions-item label="操作主体">{{ currentRow.actorType }} / {{ currentRow.actorName }}</el-descriptions-item>
          <el-descriptions-item label="客户端 IP">{{ currentRow.clientIp || '-' }}</el-descriptions-item>
          <el-descriptions-item label="TraceId">
            <el-link
              v-if="currentRow.traceId && currentRow.traceId !== 'N/A'"
              type="primary"
              @click="detailVisible = false; jumpToAgentTrace(currentRow.traceId)"
            >
              {{ currentRow.traceId }}
            </el-link>
            <span v-else>-</span>
          </el-descriptions-item>
          <el-descriptions-item label="请求路径" :span="2">{{ currentRow.requestUri || '-' }}</el-descriptions-item>
          <el-descriptions-item label="工单 / 原因">{{ currentRow.ticketNo || currentRow.reason || '-' }}</el-descriptions-item>
          <el-descriptions-item label="SHA-256 哈希" :span="3">
            <code class="hash-code">{{ currentRow.recordHash }}</code>
          </el-descriptions-item>
        </el-descriptions>

        <template v-if="currentRow.executedSql">
          <div class="section-header">
            <span class="section-title" style="margin: 0">执行 SQL（敏感参数已脱敏）</span>
            <el-tag v-if="currentRow.affectedRows !== null && currentRow.affectedRows !== undefined" size="small" type="info" effect="plain">
              影响行数：{{ currentRow.affectedRows }}
            </el-tag>
          </div>
          <pre class="sql-box mono">{{ currentRow.executedSql }}</pre>
        </template>

        <template v-if="currentRow.beforeData || currentRow.afterData || (currentRow.changedFields && currentRow.changedFields.length > 0)">
          <div class="section-title">字段级变更高亮 Diff</div>
          <div class="diff-table-wrap">
            <table class="diff-table">
              <thead>
                <tr>
                  <th style="width: 180px">字段名</th>
                  <th style="width: 100px">变更类型</th>
                  <th>变更前 (Before)</th>
                  <th>变更后 (After)</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="item in currentRow.changedFields"
                  :key="item.field"
                  :class="diffRowClass(item.changeType)"
                >
                  <td class="mono">{{ item.field }}</td>
                  <td>{{ item.changeType }}</td>
                  <td class="mono break-all">{{ formatVal(item.beforeValue) }}</td>
                  <td class="mono break-all">{{ formatVal(item.afterValue) }}</td>
                </tr>
                <tr v-if="!currentRow.changedFields || currentRow.changedFields.length === 0">
                  <td colspan="4" style="text-align: center; color: #9ca3af">无字段差异</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div class="snapshot-grid">
            <div>
              <div class="section-title">操作前完整快照 (before_data)</div>
              <pre class="json-box">{{ currentRow.beforeData ? JSON.stringify(currentRow.beforeData, null, 2) : 'null' }}</pre>
            </div>
            <div>
              <div class="section-title">操作后完整快照 (after_data)</div>
              <pre class="json-box">{{ currentRow.afterData ? JSON.stringify(currentRow.afterData, null, 2) : 'null' }}</pre>
            </div>
          </div>
        </template>
        <div v-else-if="currentRow.executedSql" class="sql-only-hint">
          本次变更采用轻量 SQL 审计模式，未开启变更前后行快照对比。
        </div>
      </template>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </CudxDrawer>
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
.section-title {
  font-size: 13px;
  font-weight: 600;
  color: #374151;
  margin: 12px 0 6px;
}
.hash-code {
  font-size: 11px;
  color: #4b5563;
  word-break: break-all;
}
.diff-table-wrap {
  max-height: 220px;
  overflow: auto;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
}
.diff-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}
.diff-table th,
.diff-table td {
  padding: 8px 10px;
  border-bottom: 1px solid #e5e7eb;
  text-align: left;
  vertical-align: top;
}
.diff-table th {
  background: #f9fafb;
  font-weight: 600;
}
.diff-added {
  background: #ecfdf5;
}
.diff-modified {
  background: #fffbeb;
}
.diff-removed {
  background: #fef2f2;
}
.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
.break-all {
  word-break: break-all;
}
.snapshot-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
.json-box {
  margin: 0;
  padding: 10px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  font-size: 12px;
  max-height: 200px;
  overflow: auto;
}
.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 12px 0 6px;
}
.sql-box {
  margin: 0;
  padding: 10px 12px;
  background: #0f172a;
  color: #e2e8f0;
  border-radius: 6px;
  font-size: 12px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 180px;
  overflow: auto;
}
.sql-only-hint {
  margin-top: 12px;
  padding: 10px 12px;
  background: #f8fafc;
  border: 1px dashed #cbd5e1;
  border-radius: 6px;
  font-size: 12px;
  color: #64748b;
}
</style>
