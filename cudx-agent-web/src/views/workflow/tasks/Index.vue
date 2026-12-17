<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Check, CircleClose, Refresh, View } from '@element-plus/icons-vue'
import { workflowApi, type WorkflowInstance, type WorkflowTask } from '../../../api/workflow'
import { showApiError } from '../../../utils/http'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import InstanceDetailDrawer from './InstanceDetailDrawer.vue'

const activeTab = ref<'TODO' | 'DONE' | 'STARTED'>('TODO')
const taskTableRef = ref<InstanceType<typeof CudxTable<WorkflowTask>> | null>(null)
const startedTableRef = ref<InstanceType<typeof CudxTable<WorkflowInstance>> | null>(null)
const detailRef = ref<InstanceType<typeof InstanceDetailDrawer> | null>(null)

const query = reactive({
  keyword: ''
})

const STATUS_LABEL: Record<string, string> = {
  RUNNING: '执行中',
  WAITING_HUMAN: '待审批',
  COMPLETED: '已完成',
  REJECTED: '已驳回',
  CANCELLED: '已终止',
  FAILED: '执行失败',
  PENDING: '待处理',
  APPROVED: '已同意'
}

function statusTagType(status: string) {
  if (status === 'COMPLETED' || status === 'APPROVED') return 'success'
  if (status === 'WAITING_HUMAN' || status === 'PENDING') return 'warning'
  if (status === 'REJECTED' || status === 'FAILED') return 'danger'
  return 'info'
}

async function fetchTasks(params: { pageNum: number; pageSize: number }) {
  return workflowApi.pageMyTasks({
    mode: activeTab.value === 'DONE' ? 'DONE' : 'TODO',
    keyword: query.keyword,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

async function fetchMyStarted(params: { pageNum: number; pageSize: number }) {
  return workflowApi.pageMyStarted({
    keyword: query.keyword,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

watch(activeTab, () => {
  if (activeTab.value === 'STARTED') {
    startedTableRef.value?.search()
  } else {
    taskTableRef.value?.search()
  }
})

function reloadActive() {
  if (activeTab.value === 'STARTED') {
    startedTableRef.value?.reload()
  } else {
    taskTableRef.value?.reload()
  }
}

async function handleWithdraw(row: WorkflowInstance) {
  try {
    await ElMessageBox.confirm(`确定撤回流程「${row.title}」吗？撤回后所有待办审批任务将作废。`, '撤回流程', {
      type: 'warning',
      confirmButtonText: '确定撤回',
      cancelButtonText: '取消'
    })
    await workflowApi.terminateInstance(row.id, '发起人主动撤回')
    ElMessage.success('流程已撤回')
    await startedTableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '撤回失败')
    }
  }
}
</script>

<template>
  <CudxPage title="我的待办" subtitle="统一办理待我审批的任务、回顾已办记录并跟踪我发起的工作流进度">
    <template #actions>
      <el-button :icon="Refresh" @click="reloadActive">刷新</el-button>
    </template>

    <div class="tasks-tabs-wrap">
      <el-tabs v-model="activeTab" class="tasks-tabs">
        <el-tab-pane label="待我审批" name="TODO" />
        <el-tab-pane label="我已处理" name="DONE" />
        <el-tab-pane label="我发起的" name="STARTED" />
      </el-tabs>

      <CudxTable
        v-if="activeTab !== 'STARTED'"
        ref="taskTableRef"
        :request="fetchTasks"
        error-message="加载审批任务失败"
        @search="taskTableRef?.search()"
        @reset="() => { query.keyword = ''; taskTableRef?.reset() }"
      >
        <template #search>
          <el-input v-model="query.keyword" placeholder="搜索流程标题 / 流程名称 / 节点" clearable style="width: 240px" />
        </template>

        <el-table-column prop="instanceTitle" label="流程标题" min-width="220" show-overflow-tooltip />
        <el-table-column prop="flowName" label="所属流程" min-width="140" />
        <el-table-column prop="nodeName" label="审批节点" min-width="140" />
        <el-table-column prop="starterName" label="发起人" width="110" />
        <el-table-column label="状态" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.status)" size="small">{{ STATUS_LABEL[row.status] || row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="到达时间" width="180" />
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <el-button
              size="small"
              type="primary"
              link
              :icon="row.status === 'PENDING' ? Check : View"
              @click="detailRef?.open(row.instanceId, row)"
            >
              {{ row.status === 'PENDING' ? '审批办理' : '查看详情' }}
            </el-button>
          </template>
        </el-table-column>
      </CudxTable>

      <CudxTable
        v-else
        ref="startedTableRef"
        :request="fetchMyStarted"
        error-message="加载我发起的流程失败"
        @search="startedTableRef?.search()"
        @reset="() => { query.keyword = ''; startedTableRef?.reset() }"
      >
        <template #search>
          <el-input v-model="query.keyword" placeholder="搜索流程标题或名称" clearable style="width: 240px" />
        </template>

        <el-table-column prop="title" label="流程标题" min-width="220" show-overflow-tooltip />
        <el-table-column prop="flowName" label="所属流程" min-width="140" />
        <el-table-column label="状态" width="96" align="center">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.status)" size="small">{{ STATUS_LABEL[row.status] || row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="startedAt" label="发起时间" width="180" />
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" link :icon="View" @click="detailRef?.open(row.id)">
              查看进度
            </el-button>
            <el-button
              v-if="row.status === 'RUNNING' || row.status === 'WAITING_HUMAN'"
              size="small"
              type="danger"
              link
              :icon="CircleClose"
              @click="handleWithdraw(row)"
            >
              撤回
            </el-button>
          </template>
        </el-table-column>
      </CudxTable>
    </div>

    <InstanceDetailDrawer ref="detailRef" @handled="reloadActive" />
  </CudxPage>
</template>

<style scoped>
.tasks-tabs-wrap {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.tasks-tabs {
  flex-shrink: 0;
}

.tasks-tabs :deep(.el-tabs__header) {
  margin-bottom: 10px;
}
</style>
