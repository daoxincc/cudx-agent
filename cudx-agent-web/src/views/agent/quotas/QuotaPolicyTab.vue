<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import { quotaApi, type QuotaScopeType, type TokenQuotaPolicy } from '@/api/quota'
import { formatDateTime } from '@/utils/date'
import { showApiError } from '@/utils/http'
import { useDict } from '@/composables/useDict'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'

const emit = defineEmits<{
  edit: [row: TokenQuotaPolicy]
}>()

const { t } = useI18n()
useDict('ai_quota_scope_type', 'ai_quota_exceed_action', 'sys_common_status')
const tableRef = ref<CudxTableInstance | null>(null)
const query = reactive({
  scopeType: '' as QuotaScopeType | '',
  status: '',
  keyword: ''
})

function formatLimit(limit: number): string {
  // 不限制
  if (limit < 0) return t('agent.quotas.unlimited')
  // 已禁用 (0)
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
    // 已启用规则 / 已停用规则
    ElMessage.success(nextStatus === 'ACTIVE' ? t('agent.quotas.policyEnabled') : t('agent.quotas.policyDisabled'))
    tableRef.value?.reload()
  } catch (err) {
    // 切换状态失败
    showApiError(err, t('agent.quotas.toggleStatusFailed'))
  }
}

async function handleDelete(row: TokenQuotaPolicy) {
  try {
    // 确认删除【{name}】的配额规则？ / 删除确认
    await ElMessageBox.confirm(t('agent.quotas.deleteConfirm', { name: row.targetName || row.targetId }), t('agent.quotas.deleteTitle'), {
      type: 'warning'
    })
    await quotaApi.deletePolicy(row.id)
    // 已删除
    ElMessage.success(t('agent.quotas.deletedSuccess'))
    tableRef.value?.reload()
  } catch (err) {
    // 删除失败
    if (err !== 'cancel') showApiError(err, t('agent.quotas.deleteFailed'))
  }
}

function reload(resetPage = false) {
  tableRef.value?.reload(resetPage)
}

defineExpose({ reload })
</script>

<template>
  <div class="cudx-flex-fill">
    <!-- i18n(error-message): 加载配额规则失败 -->
    <CudxTable ref="tableRef" :request="fetchPolicies" :query="query" :error-message="t('agent.quotas.loadPoliciesFailed')">
      <template #search="{ search }">
        <!-- 全部维度 -->
        <BizDictSelect
          v-model="query.scopeType"
          code="ai_quota_scope_type"
          :placeholder="t('agent.quotas.allScopes')"
          clearable
          style="width: 150px"
          @change="search"
        />
        <!-- 全部状态 -->
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          :placeholder="t('agent.quotas.allStatuses')"
          clearable
          style="width: 120px"
          @change="search"
        />
        <!-- 搜索目标名称/编码/备注 -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('agent.quotas.searchPolicyPlaceholder')"
          clearable
          style="width: 220px"
          @keyup.enter="search"
          @clear="search"
        />
      </template>

      <!-- 生效维度 -->
      <el-table-column :label="t('agent.quotas.scopeType')" width="130">
        <template #default="{ row }">
          <BizDictTag code="ai_quota_scope_type" :value="row.scopeType" />
        </template>
      </el-table-column>
      <!-- 目标对象 -->
      <el-table-column prop="targetName" :label="t('agent.quotas.colTarget')" min-width="180" show-overflow-tooltip />
      <!-- 每日上限 (Token) -->
      <el-table-column :label="t('agent.quotas.colDailyLimit')" width="150" align="right">
        <template #default="{ row }">{{ formatLimit(row.dailyTokenLimit) }}</template>
      </el-table-column>
      <!-- 每月上限 (Token) -->
      <el-table-column :label="t('agent.quotas.colMonthlyLimit')" width="150" align="right">
        <template #default="{ row }">{{ formatLimit(row.monthlyTokenLimit) }}</template>
      </el-table-column>
      <!-- 超额策略 -->
      <el-table-column :label="t('agent.quotas.colExceedAction')" width="115">
        <template #default="{ row }">
          <BizDictTag code="ai_quota_exceed_action" :value="row.exceedAction" effect="plain" />
        </template>
      </el-table-column>
      <!-- 状态 -->
      <el-table-column :label="t('common.status')" width="90">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
      <!-- 备注 -->
      <el-table-column prop="remark" :label="t('common.remark')" min-width="150" show-overflow-tooltip />
      <!-- 更新时间 -->
      <el-table-column :label="t('common.updatedAt')" width="165">
        <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="200" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="ai:quota:manage">
            <!-- 编辑 -->
            <CudxLinkButton preset="edit" @click="emit('edit', row)">{{ t('common.edit') }}</CudxLinkButton>
            <CudxLinkButton type="warning" :icon="Refresh" @click="handleToggleStatus(row)">
              <!-- 停用 / 启用 -->
              {{ row.status === 'ACTIVE' ? t('agent.quotas.disable') : t('agent.quotas.enable') }}
            </CudxLinkButton>
            <!-- 删除 -->
            <CudxLinkButton preset="delete" @click="handleDelete(row)">{{ t('common.delete') }}</CudxLinkButton>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>
  </div>
</template>
