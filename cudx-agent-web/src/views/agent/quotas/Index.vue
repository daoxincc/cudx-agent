<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onMounted, ref, shallowRef } from 'vue'
import { Plus } from '@element-plus/icons-vue'
import { systemApi, type OrgTreeNode } from '@/api/system'
import { logWarn } from '@/utils/errorLog'
import CudxPage from '@/components/CudxPage.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import PolicyForm from './PolicyForm.vue'
import QuotaPolicyTab from './QuotaPolicyTab.vue'
import QuotaLedgerTab from './QuotaLedgerTab.vue'
import QuotaUsageLogTab from './QuotaUsageLogTab.vue'

defineOptions({ name: 'TokenQuotasView' })

const activeTab = shallowRef<'policies' | 'ledger' | 'logs'>('policies')
const policyFormRef = ref<InstanceType<typeof PolicyForm> | null>(null)
const policyTabRef = ref<InstanceType<typeof QuotaPolicyTab> | null>(null)
const ledgerTabRef = ref<InstanceType<typeof QuotaLedgerTab> | null>(null)
const logTabRef = ref<InstanceType<typeof QuotaUsageLogTab> | null>(null)
const orgTree = ref<OrgTreeNode[]>([])

function handleTabChange(name: string | number) {
  if (name === 'ledger') {
    ledgerTabRef.value?.reload(true)
  } else if (name === 'logs') {
    void logTabRef.value?.load(true)
  }
}

onMounted(async () => {
  try {
    orgTree.value = (await systemApi.listOrgTree({ status: 'ACTIVE' })) || []
  } catch (err: unknown) {
    logWarn('TokenQuotas', '加载组织机构树失败，已降级为空列表', err)
    orgTree.value = []
  }
})
const { t } = useI18n()
</script>

<template>
  <!-- Token 配额管理 / 按租户与组织配置对话和工作流 Token 预算配额与用量台账 -->
  <CudxPage :title="t('pages.agent.quotasTitle')" :subtitle="t('pages.agent.quotasSubtitle')">
    <template #actions>
      <AuthPermission perm="ai:quota:manage">
        <!-- 新增 -->
        <el-button type="primary" :icon="Plus" @click="policyFormRef?.openCreate()">{{ t('common.create') }}</el-button>
      </AuthPermission>
    </template>

    <div class="cudx-flex-fill">
      <el-tabs v-model="activeTab" class="cudx-tabs-fill" @tab-change="handleTabChange">
        <!-- 配额规则配置 -->
        <el-tab-pane :label="t('agent.quotas.tabPolicies')" name="policies">
          <QuotaPolicyTab ref="policyTabRef" @edit="(row) => policyFormRef?.openEdit(row)" />
        </el-tab-pane>

        <!-- 周期用量账本 -->
        <el-tab-pane :label="t('agent.quotas.tabLedger')" name="ledger">
          <QuotaLedgerTab ref="ledgerTabRef" />
        </el-tab-pane>

        <!-- Token 消耗流水 -->
        <el-tab-pane :label="t('agent.quotas.tabLogs')" name="logs">
          <QuotaUsageLogTab ref="logTabRef" :org-tree="orgTree" />
        </el-tab-pane>
      </el-tabs>
    </div>

    <PolicyForm ref="policyFormRef" @submitted="policyTabRef?.reload(true)" />
  </CudxPage>
</template>
