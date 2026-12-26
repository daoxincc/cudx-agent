<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CircleClose, Refresh, RefreshRight, View } from '@element-plus/icons-vue'
import { workflowApi, type WorkflowInstance } from '@/api/workflow'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import InstanceDetailDrawer from '@/views/workflow/tasks/InstanceDetailDrawer.vue'

const { t } = useI18n()
const tableRef = ref<CudxTableInstance<WorkflowInstance> | null>(null)
const detailRef = ref<InstanceType<typeof InstanceDetailDrawer> | null>(null)

const query = reactive({
  keyword: '',
  status: ''
})

async function fetchInstances(params: { pageNum: number; pageSize: number }) {
  return workflowApi.pageInstances({
    keyword: query.keyword,
    status: query.status,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

async function handleRetry(row: WorkflowInstance) {
  try {
    await ElMessageBox.confirm(
      t('workflow.instances.retryConfirmMessage', { title: row.title }),
      t('workflow.instances.retryConfirmTitle'),
      {
        type: 'warning',
        confirmButtonText: t('workflow.instances.retryConfirmButton'),
        cancelButtonText: t('common.cancel')
      }
    )
    await workflowApi.retryFailedInstance(row.id)
    ElMessage.success(t('workflow.instances.retrySuccess'))
    await tableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, t('workflow.instances.retryFailed'))
    }
  }
}

async function handleTerminate(row: WorkflowInstance) {
  try {
    await ElMessageBox.confirm(
      t('workflow.instances.terminateConfirmMessage', { title: row.title }),
      t('workflow.instances.terminateConfirmTitle'),
      {
        type: 'warning',
        confirmButtonText: t('workflow.instances.terminateConfirmButton'),
        cancelButtonText: t('common.cancel')
      }
    )
    await workflowApi.terminateInstance(row.id, t('workflow.instances.terminateReason'))
    ElMessage.success(t('workflow.instances.terminateSuccess'))
    await tableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, t('workflow.instances.terminateFailed'))
    }
  }
}
</script>

<template>
  <CudxPage :title="t('pages.workflow.instancesTitle')" :subtitle="t('workflow.instances.subtitle')">
    <template #actions>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="fetchInstances"
      :query="query"
      :error-message="t('workflow.instances.loadFailed')"
    >
      <template #search>
        <el-input v-model="query.keyword" :placeholder="t('workflow.instances.searchPlaceholder')" clearable style="width: 240px" />
        <BizDictSelect
          v-model="query.status"
          code="wf_instance_status"
          :placeholder="t('workflow.instances.allStatus')"
          style="width: 140px"
        />
      </template>

      <el-table-column prop="title" :label="t('workflow.instances.flowTitle')" min-width="220" show-overflow-tooltip />
      <el-table-column prop="flowName" :label="t('workflow.instances.belongFlow')" min-width="150" />
      <el-table-column :label="t('workflow.instances.version')" width="76" align="center">
        <template #default="{ row }">v{{ row.version }}</template>
      </el-table-column>
      <el-table-column prop="starterName" :label="t('workflow.instances.starter')" width="110" />
      <el-table-column :label="t('common.status')" width="96" align="center">
        <template #default="{ row }">
          <BizDictTag code="wf_instance_status" :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column :label="t('workflow.instances.startedAt')" width="180">
        <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
      </el-table-column>
      <el-table-column :label="t('common.actions')" width="180" fixed="right">
        <template #default="{ row }">
          <el-button size="small" type="primary" link :icon="View" @click="detailRef?.open(row.id)">
            {{ t('workflow.instances.traceDetail') }}
          </el-button>
          <el-button
            v-if="row.status === 'FAILED'"
            size="small"
            type="warning"
            link
            :icon="RefreshRight"
            @click="handleRetry(row)"
          >
            {{ t('workflow.instances.retry') }}
          </el-button>
          <AuthPermission
            v-if="row.status === 'RUNNING' || row.status === 'WAITING_HUMAN'"
            perm="wf:instance:terminate"
          >
            <el-button size="small" type="danger" link :icon="CircleClose" @click="handleTerminate(row)">
              {{ t('workflow.instances.terminate') }}
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <InstanceDetailDrawer ref="detailRef" show-execution-json @handled="tableRef?.reload()" />
  </CudxPage>
</template>
