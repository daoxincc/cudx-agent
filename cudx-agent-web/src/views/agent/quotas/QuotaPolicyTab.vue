<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Refresh } from '@element-plus/icons-vue'
import { quotaApi, type QuotaScopeType, type TokenQuotaPolicy } from '@/api/quota'
import { formatDateTime } from '@/utils/date'
import { showApiError } from '@/utils/http'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'

const emit = defineEmits<{
  edit: [row: TokenQuotaPolicy]
}>()

const { t } = useI18n()
const tableRef = ref<CudxTableInstance | null>(null)
const query = reactive({
  scopeType: '' as QuotaScopeType | '',
  status: '',
  keyword: ''
})

function formatLimit(limit: number): string {
  if (limit < 0) return t('agent.quotas.unlimited')
  if (limit === 0) return t('agent.quotas.disabledZero')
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
    ElMessage.success(nextStatus === 'ACTIVE' ? t('agent.quotas.policyEnabled') : t('agent.quotas.policyDisabled'))
    tableRef.value?.reload()
  } catch (err) {
    showApiError(err, t('agent.quotas.toggleStatusFailed'))
  }
}

async function handleDelete(row: TokenQuotaPolicy) {
  try {
    await ElMessageBox.confirm(t('agent.quotas.deleteConfirm', { name: row.targetName || row.targetId }), t('agent.quotas.deleteTitle'), {
      type: 'warning'
    })
    await quotaApi.deletePolicy(row.id)
    ElMessage.success(t('agent.quotas.deletedSuccess'))
    tableRef.value?.reload()
  } catch (err) {
    if (err !== 'cancel') showApiError(err, t('agent.quotas.deleteFailed'))
  }
}

function reload(resetPage = false) {
  tableRef.value?.reload(resetPage)
}

defineExpose({ reload })
</script>

<template>
  <div class="tab-body">
    <CudxTable ref="tableRef" :request="fetchPolicies" :query="query" :error-message="t('agent.quotas.loadPoliciesFailed')">
      <template #search="{ search }">
        <BizDictSelect
          v-model="query.scopeType"
          code="ai_quota_scope_type"
          :placeholder="t('agent.quotas.allScopes')"
          clearable
          style="width: 150px"
          @change="search"
        />
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          :placeholder="t('agent.quotas.allStatuses')"
          clearable
          style="width: 120px"
          @change="search"
        />
        <el-input
          v-model="query.keyword"
          :placeholder="t('agent.quotas.searchPolicyPlaceholder')"
          clearable
          style="width: 220px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <el-table-column :label="t('agent.quotas.scopeType')" width="130">
        <template #default="{ row }">
          <BizDictTag code="ai_quota_scope_type" :value="row.scopeType" />
        </template>
      </el-table-column>
      <el-table-column prop="targetName" :label="t('agent.quotas.colTarget')" min-width="180" show-overflow-tooltip />
      <el-table-column :label="t('agent.quotas.colDailyLimit')" width="150" align="right">
        <template #default="{ row }">{{ formatLimit(row.dailyTokenLimit) }}</template>
      </el-table-column>
      <el-table-column :label="t('agent.quotas.colMonthlyLimit')" width="150" align="right">
        <template #default="{ row }">{{ formatLimit(row.monthlyTokenLimit) }}</template>
      </el-table-column>
      <el-table-column :label="t('agent.quotas.colExceedAction')" width="115">
        <template #default="{ row }">
          <BizDictTag code="ai_quota_exceed_action" :value="row.exceedAction" effect="plain" />
        </template>
      </el-table-column>
      <el-table-column :label="t('common.status')" width="90">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column prop="remark" :label="t('common.remark')" min-width="150" show-overflow-tooltip />
      <el-table-column :label="t('common.updatedAt')" width="165">
        <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column :label="t('common.actions')" width="200" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="ai:quota:manage">
            <el-button size="small" type="primary" link :icon="Edit" @click="emit('edit', row)">{{ t('common.edit') }}</el-button>
            <el-button size="small" type="warning" link :icon="Refresh" @click="handleToggleStatus(row)">
              {{ row.status === 'ACTIVE' ? t('agent.quotas.disable') : t('agent.quotas.enable') }}
            </el-button>
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(row)">{{ t('common.delete') }}</el-button>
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
