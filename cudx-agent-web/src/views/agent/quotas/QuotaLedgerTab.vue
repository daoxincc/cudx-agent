<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { quotaApi, type AiUsageScene } from '@/api/quota'
import { formatDateTime } from '@/utils/date'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { useDict } from '@/composables/useDict'

useDict('ai_usage_scene')
const { t } = useI18n()
const tableRef = ref<CudxTableInstance | null>(null)
const query = reactive({
  usageScene: '' as AiUsageScene | '',
  periodType: 'DAILY' as 'DAILY' | 'MONTHLY',
  keyword: ''
})

function formatNum(val?: number): string {
  return (val ?? 0).toLocaleString()
}

async function fetchLedger(params: { pageNum: number; pageSize: number }) {
  return quotaApi.pageLedger({
    usageScene: query.usageScene,
    periodType: query.periodType,
    keyword: query.keyword,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

function reload(resetPage = false) {
  tableRef.value?.reload(resetPage)
}

defineExpose({ reload })
</script>

<template>
  <div class="cudx-flex-fill">
    <!-- i18n(error-message): 加载周期用量账本失败 -->
    <CudxTable ref="tableRef" :request="fetchLedger" :query="query" :error-message="t('agent.quotas.loadLedgerFailed')">
      <template #search="{ search }">
        <!-- 全部场景 -->
        <BizDictSelect
          v-model="query.usageScene"
          code="ai_usage_scene"
          :placeholder="t('agent.quotas.allScenes')"
          clearable
          style="width: 140px"
          @change="search"
        />
        <el-radio-group v-model="query.periodType" @change="search">
          <!-- 今日 -->
          <el-radio-button value="DAILY">{{ t('agent.quotas.periodDaily') }}</el-radio-button>
          <!-- 本月 -->
          <el-radio-button value="MONTHLY">{{ t('agent.quotas.periodMonthly') }}</el-radio-button>
        </el-radio-group>
        <!-- 搜索用户/成本组织 -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('agent.quotas.searchLedgerPlaceholder')"
          clearable
          style="width: 210px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <!-- 消费场景 -->
      <el-table-column :label="t('agent.quotas.colUsageScene')" width="115">
        <template #default="{ row }">
          <BizDictTag code="ai_usage_scene" :value="row.usageScene" />
        </template>
      </el-table-column>
      <!-- 归属主体（用户/组织） -->
      <el-table-column prop="ownerName" :label="t('agent.quotas.colOwnerName')" min-width="180" show-overflow-tooltip />
      <!-- 统计周期 -->
      <el-table-column prop="periodKey" :label="t('agent.quotas.colPeriodKey')" width="115" />
      <!-- 调用次数 -->
      <el-table-column :label="t('agent.quotas.colRequestCount')" width="100" align="right">
        <template #default="{ row }">{{ formatNum(row.requestCount) }}</template>
      </el-table-column>
      <!-- 输入 Token -->
      <el-table-column :label="t('agent.quotas.colPromptTokens')" width="130" align="right">
        <template #default="{ row }">{{ formatNum(row.promptTokens) }}</template>
      </el-table-column>
      <!-- 输出 Token -->
      <el-table-column :label="t('agent.quotas.colCompletionTokens')" width="130" align="right">
        <template #default="{ row }">{{ formatNum(row.completionTokens) }}</template>
      </el-table-column>
      <!-- 总消耗 Token -->
      <el-table-column :label="t('agent.quotas.colTotalTokens')" width="140" align="right">
        <template #default="{ row }">
          <strong>{{ formatNum(row.totalTokens) }}</strong>
        </template>
      </el-table-column>
      <!-- 更新时间 -->
      <el-table-column :label="t('common.updatedAt')" width="165">
        <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
      </el-table-column>
    </CudxTable>
  </div>
</template>
