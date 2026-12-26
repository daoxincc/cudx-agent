<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onMounted, ref, shallowRef } from 'vue'
import { Plus } from '@element-plus/icons-vue'
import { systemApi, type OrgTreeNode } from '@/api/system'
import CudxPage from '@/components/CudxPage.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import PolicyForm from './PolicyForm.vue'
import QuotaPolicyTab from './QuotaPolicyTab.vue'
import QuotaLedgerTab from './QuotaLedgerTab.vue'
import QuotaUsageLogTab from './QuotaUsageLogTab.vue'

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
  } catch {
    orgTree.value = []
  }
})
const { t } = useI18n()
</script>

<template>
  <CudxPage :title="t('pages.agent.quotasTitle')" :subtitle="t('pages.agent.quotasSubtitle')">
    <template #actions>
      <AuthPermission perm="ai:quota:manage">
        <el-button type="primary" :icon="Plus" @click="policyFormRef?.openCreate()">{{ t('common.create') }}</el-button>
      </AuthPermission>
    </template>

    <div class="quota-shell">
      <el-tabs v-model="activeTab" class="quota-tabs" @tab-change="handleTabChange">
        <el-tab-pane :label="t('agent.quotas.tabPolicies')" name="policies">
          <QuotaPolicyTab ref="policyTabRef" @edit="(row) => policyFormRef?.openEdit(row)" />
        </el-tab-pane>

        <el-tab-pane :label="t('agent.quotas.tabLedger')" name="ledger">
          <QuotaLedgerTab ref="ledgerTabRef" />
        </el-tab-pane>

        <el-tab-pane :label="t('agent.quotas.tabLogs')" name="logs">
          <QuotaUsageLogTab ref="logTabRef" :org-tree="orgTree" />
        </el-tab-pane>
      </el-tabs>
    </div>

    <PolicyForm ref="policyFormRef" @submitted="policyTabRef?.reload(true)" />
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
</style>
