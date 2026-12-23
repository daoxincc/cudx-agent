<script setup lang="ts">
import { reactive, ref } from 'vue'
import { Search } from '@element-plus/icons-vue'
import { quotaApi, type AiUsageScene } from '../../../api/quota'
import { formatDateTime } from '../../../utils/date'
import CudxTable from '../../../components/CudxTable.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'
import BizDictTag from '../../../components/BizDictTag.vue'

const tableRef = ref<InstanceType<typeof CudxTable> | null>(null)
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
    <CudxTable ref="tableRef" :request="fetchLedger" error-message="加载周期用量账本失败">
      <template #toolbar>
        <BizDictSelect
          v-model="query.usageScene"
          code="ai_usage_scene"
          placeholder="全部场景"
          clearable
          style="width: 140px"
          @change="tableRef?.reload(true)"
        />
        <el-radio-group v-model="query.periodType" @change="tableRef?.reload(true)">
          <el-radio-button value="DAILY">今日</el-radio-button>
          <el-radio-button value="MONTHLY">本月</el-radio-button>
        </el-radio-group>
        <el-input
          v-model="query.keyword"
          placeholder="搜索用户/成本组织"
          clearable
          style="width: 210px"
          @keyup.enter="tableRef?.reload(true)"
          @clear="tableRef?.reload(true)"
        />
        <el-button :icon="Search" @click="tableRef?.reload(true)">查询</el-button>
      </template>

      <el-table-column label="消费场景" width="115">
        <template #default="{ row }">
          <BizDictTag code="ai_usage_scene" :value="row.usageScene" />
        </template>
      </el-table-column>
      <el-table-column prop="ownerName" label="归属主体（用户/组织）" min-width="180" show-overflow-tooltip />
      <el-table-column prop="periodKey" label="统计周期" width="115" />
      <el-table-column label="调用次数" width="100" align="right">
        <template #default="{ row }">{{ formatNum(row.requestCount) }}</template>
      </el-table-column>
      <el-table-column label="输入 Token" width="130" align="right">
        <template #default="{ row }">{{ formatNum(row.promptTokens) }}</template>
      </el-table-column>
      <el-table-column label="输出 Token" width="130" align="right">
        <template #default="{ row }">{{ formatNum(row.completionTokens) }}</template>
      </el-table-column>
      <el-table-column label="总消耗 Token" width="140" align="right">
        <template #default="{ row }">
          <strong>{{ formatNum(row.totalTokens) }}</strong>
        </template>
      </el-table-column>
      <el-table-column label="更新时间" width="165">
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
