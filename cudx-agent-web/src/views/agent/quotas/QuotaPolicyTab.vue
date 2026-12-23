<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Refresh, Search } from '@element-plus/icons-vue'
import { quotaApi, type QuotaScopeType, type TokenQuotaPolicy } from '../../../api/quota'
import { formatDateTime } from '../../../utils/date'
import { showApiError } from '../../../utils/http'
import CudxTable from '../../../components/CudxTable.vue'
import AuthPermission from '../../../components/AuthPermission.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'
import BizDictTag from '../../../components/BizDictTag.vue'

const emit = defineEmits<{
  edit: [row: TokenQuotaPolicy]
}>()

const tableRef = ref<InstanceType<typeof CudxTable> | null>(null)
const query = reactive({
  scopeType: '' as QuotaScopeType | '',
  status: '',
  keyword: ''
})

function formatLimit(limit: number): string {
  if (limit < 0) return '不限制'
  if (limit === 0) return '已禁用 (0)'
  return limit.toLocaleString()
}

async function fetchPolicies(params: { pageNum: number; pageSize: number }) {
  return quotaApi.pagePolicies({
    scopeType: query.scopeType,
    status: query.status,
    keyword: query.keyword,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

async function handleToggleStatus(row: TokenQuotaPolicy) {
  const nextStatus = row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  try {
    await quotaApi.togglePolicyStatus(row.id, nextStatus)
    ElMessage.success(nextStatus === 'ACTIVE' ? '已启用规则' : '已停用规则')
    tableRef.value?.reload()
  } catch (err) {
    showApiError(err, '切换状态失败')
  }
}

async function handleDelete(row: TokenQuotaPolicy) {
  try {
    await ElMessageBox.confirm(`确认删除【${row.targetName || row.targetId}】的配额规则？`, '删除确认', {
      type: 'warning'
    })
    await quotaApi.deletePolicy(row.id)
    ElMessage.success('已删除')
    tableRef.value?.reload()
  } catch (err) {
    if (err !== 'cancel') showApiError(err, '删除失败')
  }
}

function reload(resetPage = false) {
  tableRef.value?.reload(resetPage)
}

defineExpose({ reload })
</script>

<template>
  <div class="tab-body">
    <CudxTable ref="tableRef" :request="fetchPolicies" error-message="加载配额规则失败">
      <template #toolbar>
        <BizDictSelect
          v-model="query.scopeType"
          code="ai_quota_scope_type"
          placeholder="全部维度"
          clearable
          style="width: 150px"
          @change="tableRef?.reload(true)"
        />
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          placeholder="全部状态"
          clearable
          style="width: 120px"
          @change="tableRef?.reload(true)"
        />
        <el-input
          v-model="query.keyword"
          placeholder="搜索目标名称/编码/备注"
          clearable
          style="width: 220px"
          @keyup.enter="tableRef?.reload(true)"
          @clear="tableRef?.reload(true)"
        />
        <el-button :icon="Search" @click="tableRef?.reload(true)">查询</el-button>
      </template>

      <el-table-column label="生效维度" width="130">
        <template #default="{ row }">
          <BizDictTag code="ai_quota_scope_type" :value="row.scopeType" />
        </template>
      </el-table-column>
      <el-table-column prop="targetName" label="目标对象" min-width="180" show-overflow-tooltip />
      <el-table-column label="每日上限 (Token)" width="150" align="right">
        <template #default="{ row }">{{ formatLimit(row.dailyTokenLimit) }}</template>
      </el-table-column>
      <el-table-column label="每月上限 (Token)" width="150" align="right">
        <template #default="{ row }">{{ formatLimit(row.monthlyTokenLimit) }}</template>
      </el-table-column>
      <el-table-column label="超额策略" width="115">
        <template #default="{ row }">
          <BizDictTag code="ai_quota_exceed_action" :value="row.exceedAction" effect="plain" />
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column prop="remark" label="备注" min-width="150" show-overflow-tooltip />
      <el-table-column label="更新时间" width="165">
        <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <AuthPermission code="ai:quota:manage">
            <el-button type="primary" link :icon="Edit" @click="emit('edit', row)">编辑</el-button>
            <el-button type="warning" link :icon="Refresh" @click="handleToggleStatus(row)">
              {{ row.status === 'ACTIVE' ? '停用' : '启用' }}
            </el-button>
            <el-button type="danger" link :icon="Delete" @click="handleDelete(row)">删除</el-button>
          </AuthPermission>
        </template>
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
