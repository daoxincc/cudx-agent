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
    await ElMessageBox.confirm(`确定从失败节点重新执行流程实例「${row.title}」吗？`, '失败重试', {
      type: 'warning',
      confirmButtonText: '确定重试',
      cancelButtonText: '取消'
    })
    await workflowApi.retryFailedInstance(row.id)
    ElMessage.success('已触发失败节点重试')
    await tableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '重试失败')
    }
  }
}

async function handleTerminate(row: WorkflowInstance) {
  try {
    await ElMessageBox.confirm(`确定强制终止流程实例「${row.title}」吗？`, '终止流程实例', {
      type: 'warning',
      confirmButtonText: '确定终止',
      cancelButtonText: '取消'
    })
    await workflowApi.terminateInstance(row.id, '管理员强制终止')
    ElMessage.success('流程实例已终止')
    await tableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '终止失败')
    }
  }
}
const { t } = useI18n()
</script>

<template>
  <CudxPage :title="t('pages.workflow.instancesTitle')" subtitle="全局监控所有运行中与历史工作流实例，查看 AI 节点执行输出与审批轨迹">
    <template #actions>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="fetchInstances"
      :query="query"
      error-message="加载流程实例失败"
    >
      <template #search>
        <el-input v-model="query.keyword" placeholder="搜索标题 / 流程名称 / 发起人" clearable style="width: 240px" />
        <BizDictSelect
          v-model="query.status"
          code="wf_instance_status"
          placeholder="全部状态"
          style="width: 140px"
        />
      </template>

      <el-table-column prop="title" label="流程标题" min-width="220" show-overflow-tooltip />
      <el-table-column prop="flowName" label="所属流程" min-width="150" />
      <el-table-column label="版本" width="76" align="center">
        <template #default="{ row }">v{{ row.version }}</template>
      </el-table-column>
      <el-table-column prop="starterName" label="发起人" width="110" />
      <el-table-column label="状态" width="96" align="center">
        <template #default="{ row }">
          <BizDictTag code="wf_instance_status" :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="发起时间" width="180">
        <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="180" fixed="right">
        <template #default="{ row }">
          <el-button size="small" type="primary" link :icon="View" @click="detailRef?.open(row.id)">
            轨迹详情
          </el-button>
          <el-button
            v-if="row.status === 'FAILED'"
            size="small"
            type="warning"
            link
            :icon="RefreshRight"
            @click="handleRetry(row)"
          >
            重试
          </el-button>
          <AuthPermission
            v-if="row.status === 'RUNNING' || row.status === 'WAITING_HUMAN'"
            perm="wf:instance:terminate"
          >
            <el-button size="small" type="danger" link :icon="CircleClose" @click="handleTerminate(row)">
              终止
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <InstanceDetailDrawer ref="detailRef" show-execution-json @handled="tableRef?.reload()" />
  </CudxPage>
</template>
