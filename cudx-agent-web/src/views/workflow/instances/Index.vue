<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CircleClose, Refresh, RefreshRight } from '@element-plus/icons-vue'
import { workflowApi, type WorkflowInstance } from '@/api/workflow'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { useDict } from '@/composables/useDict'
import InstanceDetailDrawer from '@/views/workflow/tasks/InstanceDetailDrawer.vue'

defineOptions({ name: 'WorkflowInstancesView' })

useDict('wf_instance_status')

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
      // 确定从失败节点重新执行流程实例「{title}」吗？
      t('workflow.instances.retryConfirmMessage', { title: row.title }),
      // 失败重试
      t('workflow.instances.retryConfirmTitle'),
      {
        type: 'warning',
        // 确定重试
        confirmButtonText: t('workflow.instances.retryConfirmButton'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    await workflowApi.retryFailedInstance(row.id)
    // 已触发失败节点重试
    ElMessage.success(t('workflow.instances.retrySuccess'))
    await tableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 重试失败
      showApiError(err, t('workflow.instances.retryFailed'))
    }
  }
}

async function handleTerminate(row: WorkflowInstance) {
  try {
    await ElMessageBox.confirm(
      // 确定强制终止流程实例「{title}」吗？
      t('workflow.instances.terminateConfirmMessage', { title: row.title }),
      // 终止流程实例
      t('workflow.instances.terminateConfirmTitle'),
      {
        type: 'warning',
        // 确定终止
        confirmButtonText: t('workflow.instances.terminateConfirmButton'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    // 管理员强制终止
    await workflowApi.terminateInstance(row.id, t('workflow.instances.terminateReason'))
    // 流程实例已终止
    ElMessage.success(t('workflow.instances.terminateSuccess'))
    await tableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 终止失败
      showApiError(err, t('workflow.instances.terminateFailed'))
    }
  }
}
</script>

<template>
  <!-- 流程监控 / 全局监控所有运行中与历史工作流实例，查看 AI 节点执行输出与审批轨迹 -->
  <CudxPage :title="t('pages.workflow.instancesTitle')" :subtitle="t('workflow.instances.subtitle')">
    <template #actions>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载流程实例失败 -->
    <CudxTable
      ref="tableRef"
      :request="fetchInstances"
      :query="query"
      :error-message="t('workflow.instances.loadFailed')"
    >
      <template #search>
        <!-- 搜索标题 / 流程名称 / 发起人 -->
        <el-input v-model="query.keyword" :placeholder="t('workflow.instances.searchPlaceholder')" clearable style="width: 240px" />
        <!-- 全部状态 -->
        <BizDictSelect
          v-model="query.status"
          code="wf_instance_status"
          :placeholder="t('workflow.instances.allStatus')"
          style="width: 140px"
        />
      </template>

      <!-- 流程标题 -->
      <el-table-column prop="title" :label="t('workflow.instances.flowTitle')" min-width="220" show-overflow-tooltip />
      <!-- 所属流程 -->
      <el-table-column prop="flowName" :label="t('workflow.instances.belongFlow')" min-width="150" />
      <!-- 版本 -->
      <el-table-column :label="t('workflow.instances.version')" width="76" align="center">
        <template #default="{ row }">v{{ row.version }}</template>
      </el-table-column>
      <!-- 发起人 -->
      <el-table-column prop="starterName" :label="t('workflow.instances.starter')" width="110" />
      <!-- 状态 -->
      <el-table-column :label="t('common.status')" width="96" align="center">
        <template #default="{ row }">
          <BizDictTag code="wf_instance_status" :value="row.status" />
        </template>
      </el-table-column>
      <!-- 发起时间 -->
      <el-table-column :label="t('workflow.instances.startedAt')" width="180">
        <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="180" fixed="right">
        <template #default="{ row }">
          <CudxLinkButton preset="view" @click="detailRef?.open(row.id)">
            <!-- 轨迹详情 -->
            {{ t('workflow.instances.traceDetail') }}
          </CudxLinkButton>
          <CudxLinkButton
            v-if="row.status === 'FAILED'"
            type="warning"
            :icon="RefreshRight"
            @click="handleRetry(row)"
          >
            <!-- 重试 -->
            {{ t('workflow.instances.retry') }}
          </CudxLinkButton>
          <CudxLinkButton
            v-if="row.status === 'RUNNING' || row.status === 'WAITING_HUMAN'"
            type="danger"
            perm="wf:instance:terminate"
            :icon="CircleClose"
            @click="handleTerminate(row)"
          >
            <!-- 终止 -->
            {{ t('workflow.instances.terminate') }}
          </CudxLinkButton>
        </template>
      </el-table-column>
    </CudxTable>

    <InstanceDetailDrawer ref="detailRef" show-execution-json @handled="tableRef?.reload()" />
  </CudxPage>
</template>
