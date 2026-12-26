<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { quotaApi, type AiUsageScene } from '@/api/quota'
import { formatDateTime } from '@/utils/date'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'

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
  <div class="tab-body">
    <CudxTable ref="tableRef" :request="fetchLedger" :query="query" :error-message="t('agent.quotas.loadLedgerFailed')">
      <template #search="{ search }">
        <BizDictSelect
          v-model="query.usageScene"
          code="ai_usage_scene"
          :placeholder="t('agent.quotas.allScenes')"
          clearable
          style="width: 140px"
          @change="search"
        />
        <el-radio-group v-model="query.periodType" @change="search">
          <el-radio-button value="DAILY">{{ t('agent.quotas.periodDaily') }}</el-radio-button>
          <el-radio-button value="MONTHLY">{{ t('agent.quotas.periodMonthly') }}</el-radio-button>
        </el-radio-group>
        <el-input
          v-model="query.keyword"
          :placeholder="t('agent.quotas.searchLedgerPlaceholder')"
          clearable
          style="width: 210px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <el-table-column :label="t('agent.quotas.colUsageScene')" width="115">
        <template #default="{ row }">
          <BizDictTag code="ai_usage_scene" :value="row.usageScene" />
        </template>
      </el-table-column>
      <el-table-column prop="ownerName" :label="t('agent.quotas.colOwnerName')" min-width="180" show-overflow-tooltip />
      <el-table-column prop="periodKey" :label="t('agent.quotas.colPeriodKey')" width="115" />
      <el-table-column :label="t('agent.quotas.colRequestCount')" width="100" align="right">
        <template #default="{ row }">{{ formatNum(row.requestCount) }}</template>
      </el-table-column>
      <el-table-column :label="t('agent.quotas.colPromptTokens')" width="130" align="right">
        <template #default="{ row }">{{ formatNum(row.promptTokens) }}</template>
      </el-table-column>
      <el-table-column :label="t('agent.quotas.colCompletionTokens')" width="130" align="right">
        <template #default="{ row }">{{ formatNum(row.completionTokens) }}</template>
      </el-table-column>
      <el-table-column :label="t('agent.quotas.colTotalTokens')" width="140" align="right">
        <template #default="{ row }">
          <strong>{{ formatNum(row.totalTokens) }}</strong>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.updatedAt')" width="165">
        <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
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
</style>
