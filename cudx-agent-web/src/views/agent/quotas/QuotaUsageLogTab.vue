<script setup lang="ts">
import { reactive, ref, shallowRef } from 'vue'
import { Search } from '@element-plus/icons-vue'
import {
  quotaApi,
  type AiUsageScene,
  type TokenUsageLogItem,
  type UsageSummaryStats
} from '../../../api/quota'
import type { OrgTreeNode } from '../../../api/system'
import { formatDateTime } from '../../../utils/date'
import { showApiError } from '../../../utils/http'
import BizDictSelect from '../../../components/BizDictSelect.vue'
import BizDictTag from '../../../components/BizDictTag.vue'

defineProps<{
  orgTree: OrgTreeNode[]
}>()

const query = reactive({
  usageScene: '' as AiUsageScene | '',
  costOrgId: '',
  username: '',
  modelName: '',
  pageNum: 1,
  pageSize: 20
})

const loading = shallowRef(false)
const rows = ref<TokenUsageLogItem[]>([])
const total = shallowRef(0)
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

async function load(resetPage = false) {
  if (resetPage) query.pageNum = 1
  loading.value = true
  try {
    const res = await quotaApi.pageLogs({
      usageScene: query.usageScene,
      costOrgId: query.costOrgId || undefined,
      username: query.username,
      modelName: query.modelName,
      pageNum: query.pageNum,
      pageSize: query.pageSize
    })
    rows.value = res.page.records || []
    total.value = res.page.total || 0
    summary.value = res.summary
  } catch (err) {
    showApiError(err, '加载 Token 消耗流水失败')
  } finally {
    loading.value = false
  }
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

    <div class="log-toolbar">
      <BizDictSelect
        v-model="query.usageScene"
        code="ai_usage_scene"
        placeholder="全部场景"
        clearable
        style="width: 135px"
        @change="load(true)"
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
        @change="load(true)"
      />
      <el-input
        v-model="query.username"
        placeholder="触发用户名"
        clearable
        style="width: 150px"
        @keyup.enter="load(true)"
        @clear="load(true)"
      />
      <el-input
        v-model="query.modelName"
        placeholder="模型名称"
        clearable
        style="width: 160px"
        @keyup.enter="load(true)"
        @clear="load(true)"
      />
      <el-button type="primary" :icon="Search" @click="load(true)">查询</el-button>
    </div>

    <div class="log-table-wrap">
      <el-table v-loading="loading" :data="rows" height="100%" stripe>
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
      </el-table>
    </div>

    <div class="log-pager">
      <el-pagination
        v-model:current-page="query.pageNum"
        v-model:page-size="query.pageSize"
        :total="total"
        :page-sizes="[20, 50, 100]"
        layout="total, sizes, prev, pager, next"
        @current-change="load(false)"
        @size-change="load(true)"
      />
    </div>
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

.log-toolbar {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  align-items: center;
}

.log-table-wrap {
  flex: 1;
  min-height: 0;
}

.log-pager {
  display: flex;
  justify-content: flex-end;
}
</style>
