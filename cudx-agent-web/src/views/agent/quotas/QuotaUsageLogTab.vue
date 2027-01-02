<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import {
  quotaApi,
  type AiUsageScene,
  type UsageSummaryStats
} from '@/api/quota'
import type { OrgTreeNode } from '@/api/system'
import { formatDateTime } from '@/utils/date'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { useDict } from '@/composables/useDict'

defineProps<{
  orgTree: OrgTreeNode[]
}>()

useDict('ai_usage_scene')
const { t } = useI18n()
const tableRef = ref<CudxTableInstance | null>(null)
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
        <!-- 筛选调用次数 -->
        <span class="stat-label">{{ t('agent.quotas.statFilteredRequests') }}</span>
        <span class="stat-val">{{ formatNum(summary.totalRequests) }}</span>
      </div>
      <div class="stat-chip">
        <!-- 总消耗 Token -->
        <span class="stat-label">{{ t('agent.quotas.colTotalTokens') }}</span>
        <span class="stat-val primary">{{ formatNum(summary.totalTokens) }}</span>
      </div>
      <div class="stat-chip">
        <!-- 输入 Token -->
        <span class="stat-label">{{ t('agent.quotas.colPromptTokens') }}</span>
        <span class="stat-val">{{ formatNum(summary.totalPromptTokens) }}</span>
      </div>
      <div class="stat-chip">
        <!-- 输出 Token -->
        <span class="stat-label">{{ t('agent.quotas.colCompletionTokens') }}</span>
        <span class="stat-val">{{ formatNum(summary.totalCompletionTokens) }}</span>
      </div>
    </div>

    <!-- i18n(error-message): 加载 Token 消耗流水失败 -->
    <CudxTable
      ref="tableRef"
      :request="fetchLogs"
      :query="query"
      :auto-load="false"
      :error-message="t('agent.quotas.loadLogsFailed')"
    >
      <template #search="{ search }">
        <!-- 全部场景 -->
        <BizDictSelect
          v-model="query.usageScene"
          code="ai_usage_scene"
          :placeholder="t('agent.quotas.allScenes')"
          clearable
          style="width: 135px"
          @change="search"
        />
        <!-- 成本归属组织 -->
        <el-tree-select
          v-model="query.costOrgId"
          :data="orgTree"
          :props="{ label: 'orgName', value: 'id', children: 'children' }"
          check-strictly
          clearable
          filterable
          :placeholder="t('agent.quotas.costOrgPlaceholder')"
          style="width: 190px"
          @change="search"
        />
        <!-- 触发用户名 -->
        <el-input
          v-model="query.username"
          :placeholder="t('agent.quotas.usernamePlaceholder')"
          clearable
          style="width: 150px"
          @keyup.enter="search"
          @clear="search"
        />
        <!-- 模型名称 -->
        <el-input
          v-model="query.modelName"
          :placeholder="t('agent.quotas.modelNamePlaceholder')"
          clearable
          style="width: 160px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <!-- 时间 -->
      <el-table-column :label="t('agent.quotas.colTime')" width="165">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <!-- 场景 -->
      <el-table-column :label="t('agent.quotas.colScene')" width="110">
        <template #default="{ row }">
          <BizDictTag code="ai_usage_scene" :value="row.usageScene" />
        </template>
      </el-table-column>
      <!-- 触发用户 -->
      <el-table-column prop="username" :label="t('agent.quotas.colUsername')" width="120" show-overflow-tooltip />
      <!-- 业务来源（会话/流程） -->
      <el-table-column prop="bizName" :label="t('agent.quotas.colBizName')" min-width="180" show-overflow-tooltip />
      <!-- 模型 -->
      <el-table-column prop="modelName" :label="t('agent.quotas.colModel')" width="150" show-overflow-tooltip />
      <!-- 输入 -->
      <el-table-column :label="t('agent.quotas.colInput')" width="95" align="right">
        <template #default="{ row }">{{ formatNum(row.promptTokens) }}</template>
      </el-table-column>
      <!-- 输出 -->
      <el-table-column :label="t('agent.quotas.colOutput')" width="95" align="right">
        <template #default="{ row }">{{ formatNum(row.completionTokens) }}</template>
      </el-table-column>
      <!-- 合计 Token -->
      <el-table-column :label="t('agent.quotas.colSumTokens')" width="110" align="right">
        <template #default="{ row }">
          <strong>{{ formatNum(row.totalTokens) }}</strong>
        </template>
      </el-table-column>
      <!-- 耗时(ms) -->
      <el-table-column :label="t('agent.quotas.colLatencyMs')" width="95" align="right">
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
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  padding: 8px 14px;
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.stat-label {
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.stat-val {
  font-size: 16px;
  font-weight: 600;
  color: var(--cudx-text-primary);
}

.stat-val.primary {
  color: #2563eb;
}
</style>
