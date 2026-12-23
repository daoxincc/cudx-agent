<script setup lang="ts">
import { reactive, ref } from 'vue'
import {
  quotaApi,
  type AiUsageScene,
  type UsageSummaryStats
} from '../../../api/quota'
import type { OrgTreeNode } from '../../../api/system'
import { formatDateTime } from '../../../utils/date'
import CudxTable from '../../../components/CudxTable.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'
import BizDictTag from '../../../components/BizDictTag.vue'

defineProps<{
  orgTree: OrgTreeNode[]
}>()

const tableRef = ref<InstanceType<typeof CudxTable> | null>(null)
const query = reactive({
  usageScene: '' as AiUsageScene | '',
  costOrgId: '',
  username: '',
  modelName: ''
})

const summary = ref<UsageSummaryStats>({
  totalRequests: 0,
  totalPromptTokens: 0,
  totalCompletionTokens: 0,
  totalCachedTokens: 0,
  totalTokens: 0,
  totalEstimatedCost: 0
})

function formatNum(val?: number): string {
  return (val ?? 0).toLocaleString()
}

async function fetchLogs(params: { pageNum: number; pageSize: number }) {
  const res = await quotaApi.pageLogs({
    usageScene: query.usageScene,
    costOrgId: query.costOrgId || undefined,
    username: query.username,
    modelName: query.modelName,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
  summary.value = res.summary
  return res.page
}

function load(resetPage = false) {
  tableRef.value?.reload(resetPage)
}

defineExpose({ load })
</script>

<template>
  <div class="tab-body log-tab-body">
    <div class="summary-bar">
      <div class="stat-chip">
        <span class="stat-label">筛选调用次数</span>
        <span class="stat-val">{{ formatNum(summary.totalRequests) }}</span>
      </div>
      <div class="stat-chip">
        <span class="stat-label">总消耗 Token</span>
        <span class="stat-val primary">{{ formatNum(summary.totalTokens) }}</span>
      </div>
      <div class="stat-chip">
        <span class="stat-label">输入 Token</span>
        <span class="stat-val">{{ formatNum(summary.totalPromptTokens) }}</span>
      </div>
      <div class="stat-chip">
        <span class="stat-label">输出 Token</span>
        <span class="stat-val">{{ formatNum(summary.totalCompletionTokens) }}</span>
      </div>
    </div>

    <CudxTable
      ref="tableRef"
      :request="fetchLogs"
      :query="query"
      :auto-load="false"
      error-message="加载 Token 消耗流水失败"
    >
      <template #search="{ search }">
        <BizDictSelect
          v-model="query.usageScene"
          code="ai_usage_scene"
          placeholder="全部场景"
          clearable
          style="width: 135px"
          @change="search"
        />
        <el-tree-select
          v-model="query.costOrgId"
          :data="orgTree"
          :props="{ label: 'orgName', value: 'id', children: 'children' }"
          check-strictly
          clearable
          filterable
          placeholder="成本归属组织"
          style="width: 190px"
          @change="search"
        />
        <el-input
          v-model="query.username"
          placeholder="触发用户名"
          clearable
          style="width: 150px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-input
          v-model="query.modelName"
          placeholder="模型名称"
          clearable
          style="width: 160px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <el-table-column label="时间" width="165">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="场景" width="110">
        <template #default="{ row }">
          <BizDictTag code="ai_usage_scene" :value="row.usageScene" />
        </template>
      </el-table-column>
      <el-table-column prop="username" label="触发用户" width="120" show-overflow-tooltip />
      <el-table-column prop="bizName" label="业务来源（会话/流程）" min-width="180" show-overflow-tooltip />
      <el-table-column prop="modelName" label="模型" width="150" show-overflow-tooltip />
      <el-table-column label="输入" width="95" align="right">
        <template #default="{ row }">{{ formatNum(row.promptTokens) }}</template>
      </el-table-column>
      <el-table-column label="输出" width="95" align="right">
        <template #default="{ row }">{{ formatNum(row.completionTokens) }}</template>
      </el-table-column>
      <el-table-column label="合计 Token" width="110" align="right">
        <template #default="{ row }">
          <strong>{{ formatNum(row.totalTokens) }}</strong>
        </template>
      </el-table-column>
      <el-table-column label="耗时(ms)" width="95" align="right">
        <template #default="{ row }">{{ formatNum(row.latencyMs) }}</template>
      </el-table-column>
    </CudxTable>
  </div>
</template>

<style scoped>
.tab-body {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.log-tab-body {
  gap: 10px;
}

.summary-bar {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  flex-shrink: 0;
}

.stat-chip {
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 8px 14px;
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.stat-label {
  font-size: 12px;
  color: #64748b;
}

.stat-val {
  font-size: 16px;
  font-weight: 600;
  color: #0f172a;
}

.stat-val.primary {
  color: #2563eb;
}
</style>
