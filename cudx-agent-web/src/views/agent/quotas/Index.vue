<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, Refresh, Search } from '@element-plus/icons-vue'
import {
  quotaApi,
  type AiUsageScene,
  type QuotaScopeType,
  type TokenQuotaPolicy,
  type TokenUsageLogItem,
  type UsageSummaryStats
} from '../../../api/quota'
import { systemApi, type OrgTreeNode } from '../../../api/system'
import { formatDateTime } from '../../../utils/date'
import { showApiError } from '../../../utils/http'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import AuthPermission from '../../../components/AuthPermission.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'
import BizDictTag from '../../../components/BizDictTag.vue'
import PolicyForm from './PolicyForm.vue'

const activeTab = ref<'policies' | 'ledger' | 'logs'>('policies')
const policyFormRef = ref<InstanceType<typeof PolicyForm> | null>(null)
const policyTableRef = ref<InstanceType<typeof CudxTable> | null>(null)
const ledgerTableRef = ref<InstanceType<typeof CudxTable> | null>(null)
const orgTree = ref<OrgTreeNode[]>([])

const policyQuery = reactive({
  scopeType: '' as QuotaScopeType | '',
  status: '',
  keyword: ''
})

const ledgerQuery = reactive({
  usageScene: '' as AiUsageScene | '',
  periodType: 'DAILY' as 'DAILY' | 'MONTHLY',
  keyword: ''
})

const logQuery = reactive({
  usageScene: '' as AiUsageScene | '',
  costOrgId: '',
  username: '',
  modelName: '',
  pageNum: 1,
  pageSize: 20
})

const logLoading = ref(false)
const logRows = ref<TokenUsageLogItem[]>([])
const logTotal = ref(0)
const logSummary = ref<UsageSummaryStats>({
  totalRequests: 0,
  totalPromptTokens: 0,
  totalCompletionTokens: 0,
  totalCachedTokens: 0,
  totalTokens: 0,
  totalEstimatedCost: 0
})

function formatLimit(limit: number): string {
  if (limit < 0) return '不限制'
  if (limit === 0) return '已禁用 (0)'
  return limit.toLocaleString()
}

function formatNum(val?: number): string {
  return (val ?? 0).toLocaleString()
}

async function fetchPolicies(params: { pageNum: number; pageSize: number }) {
  return quotaApi.pagePolicies({
    scopeType: policyQuery.scopeType,
    status: policyQuery.status,
    keyword: policyQuery.keyword,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

async function fetchLedger(params: { pageNum: number; pageSize: number }) {
  return quotaApi.pageLedger({
    usageScene: ledgerQuery.usageScene,
    periodType: ledgerQuery.periodType,
    keyword: ledgerQuery.keyword,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

async function loadLogs(resetPage = false) {
  if (resetPage) logQuery.pageNum = 1
  logLoading.value = true
  try {
    const res = await quotaApi.pageLogs({
      usageScene: logQuery.usageScene,
      costOrgId: logQuery.costOrgId || undefined,
      username: logQuery.username,
      modelName: logQuery.modelName,
      pageNum: logQuery.pageNum,
      pageSize: logQuery.pageSize
    })
    logRows.value = res.page.records || []
    logTotal.value = res.page.total || 0
    logSummary.value = res.summary
  } catch (err) {
    showApiError(err, '加载 Token 消耗流水失败')
  } finally {
    logLoading.value = false
  }
}

async function handleToggleStatus(row: TokenQuotaPolicy) {
  const nextStatus = row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  try {
    await quotaApi.togglePolicyStatus(row.id, nextStatus)
    ElMessage.success(nextStatus === 'ACTIVE' ? '已启用规则' : '已停用规则')
    policyTableRef.value?.reload()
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
    policyTableRef.value?.reload()
  } catch (err) {
    if (err !== 'cancel') showApiError(err, '删除失败')
  }
}

function handleTabChange(name: string | number) {
  if (name === 'ledger') {
    ledgerTableRef.value?.reload(true)
  } else if (name === 'logs') {
    void loadLogs(true)
  }
}

onMounted(async () => {
  try {
    orgTree.value = (await systemApi.listOrgTree({ status: 'ACTIVE' })) || []
  } catch {
    orgTree.value = []
  }
})
</script>

<template>
  <CudxPage
    title="Token 配额管理"
    subtitle="按个人、角色、组织与工作流业务池分级限制日/月 Token 消耗，并提供逐笔消耗流水统计"
  >
    <template #actions>
      <AuthPermission code="ai:quota:manage">
        <el-button type="primary" :icon="Plus" @click="policyFormRef?.openCreate()">新增配额规则</el-button>
      </AuthPermission>
    </template>

    <div class="quota-shell">
      <el-tabs v-model="activeTab" class="quota-tabs" @tab-change="handleTabChange">
        <el-tab-pane label="配额规则配置" name="policies">
          <div class="tab-body">
            <CudxTable ref="policyTableRef" :request="fetchPolicies" error-message="加载配额规则失败">
              <template #toolbar>
                <BizDictSelect
                  v-model="policyQuery.scopeType"
                  code="ai_quota_scope_type"
                  placeholder="全部维度"
                  clearable
                  style="width: 150px"
                  @change="policyTableRef?.reload(true)"
                />
                <BizDictSelect
                  v-model="policyQuery.status"
                  code="sys_common_status"
                  placeholder="全部状态"
                  clearable
                  style="width: 120px"
                  @change="policyTableRef?.reload(true)"
                />
                <el-input
                  v-model="policyQuery.keyword"
                  placeholder="搜索目标名称/编码/备注"
                  clearable
                  style="width: 220px"
                  @keyup.enter="policyTableRef?.reload(true)"
                  @clear="policyTableRef?.reload(true)"
                />
                <el-button :icon="Search" @click="policyTableRef?.reload(true)">查询</el-button>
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
                    <el-button type="primary" link :icon="Edit" @click="policyFormRef?.openEdit(row)">编辑</el-button>
                    <el-button type="warning" link :icon="Refresh" @click="handleToggleStatus(row)">
                      {{ row.status === 'ACTIVE' ? '停用' : '启用' }}
                    </el-button>
                    <el-button type="danger" link :icon="Delete" @click="handleDelete(row)">删除</el-button>
                  </AuthPermission>
                </template>
              </el-table-column>
            </CudxTable>
          </div>
        </el-tab-pane>

        <el-tab-pane label="周期用量账本" name="ledger">
          <div class="tab-body">
            <CudxTable ref="ledgerTableRef" :request="fetchLedger" error-message="加载周期用量账本失败">
              <template #toolbar>
                <BizDictSelect
                  v-model="ledgerQuery.usageScene"
                  code="ai_usage_scene"
                  placeholder="全部场景"
                  clearable
                  style="width: 140px"
                  @change="ledgerTableRef?.reload(true)"
                />
                <el-radio-group v-model="ledgerQuery.periodType" @change="ledgerTableRef?.reload(true)">
                  <el-radio-button value="DAILY">今日</el-radio-button>
                  <el-radio-button value="MONTHLY">本月</el-radio-button>
                </el-radio-group>
                <el-input
                  v-model="ledgerQuery.keyword"
                  placeholder="搜索用户/成本组织"
                  clearable
                  style="width: 210px"
                  @keyup.enter="ledgerTableRef?.reload(true)"
                  @clear="ledgerTableRef?.reload(true)"
                />
                <el-button :icon="Search" @click="ledgerTableRef?.reload(true)">查询</el-button>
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
        </el-tab-pane>

        <el-tab-pane label="Token 消耗流水" name="logs">
          <div class="tab-body log-tab-body">
            <div class="summary-bar">
              <div class="stat-chip">
                <span class="stat-label">筛选调用次数</span>
                <span class="stat-val">{{ formatNum(logSummary.totalRequests) }}</span>
              </div>
              <div class="stat-chip">
                <span class="stat-label">总消耗 Token</span>
                <span class="stat-val primary">{{ formatNum(logSummary.totalTokens) }}</span>
              </div>
              <div class="stat-chip">
                <span class="stat-label">输入 Token</span>
                <span class="stat-val">{{ formatNum(logSummary.totalPromptTokens) }}</span>
              </div>
              <div class="stat-chip">
                <span class="stat-label">输出 Token</span>
                <span class="stat-val">{{ formatNum(logSummary.totalCompletionTokens) }}</span>
              </div>
            </div>

            <div class="log-toolbar">
              <BizDictSelect
                v-model="logQuery.usageScene"
                code="ai_usage_scene"
                placeholder="全部场景"
                clearable
                style="width: 135px"
                @change="loadLogs(true)"
              />
              <el-tree-select
                v-model="logQuery.costOrgId"
                :data="orgTree"
                :props="{ label: 'orgName', value: 'id', children: 'children' }"
                check-strictly
                clearable
                filterable
                placeholder="成本归属组织"
                style="width: 190px"
                @change="loadLogs(true)"
              />
              <el-input
                v-model="logQuery.username"
                placeholder="触发用户名"
                clearable
                style="width: 150px"
                @keyup.enter="loadLogs(true)"
                @clear="loadLogs(true)"
              />
              <el-input
                v-model="logQuery.modelName"
                placeholder="模型名称"
                clearable
                style="width: 160px"
                @keyup.enter="loadLogs(true)"
                @clear="loadLogs(true)"
              />
              <el-button type="primary" :icon="Search" @click="loadLogs(true)">查询</el-button>
            </div>

            <div class="log-table-wrap">
              <el-table v-loading="logLoading" :data="logRows" height="100%" stripe>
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
                v-model:current-page="logQuery.pageNum"
                v-model:page-size="logQuery.pageSize"
                :total="logTotal"
                :page-sizes="[20, 50, 100]"
                layout="total, sizes, prev, pager, next"
                @current-change="loadLogs(false)"
                @size-change="loadLogs(true)"
              />
            </div>
          </div>
        </el-tab-pane>
      </el-tabs>
    </div>

    <PolicyForm ref="policyFormRef" @submitted="policyTableRef?.reload(true)" />
  </CudxPage>
</template>

<style scoped>
.quota-shell {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.quota-tabs {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.quota-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
}
.quota-tabs :deep(.el-tab-pane) {
  height: 100%;
}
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
