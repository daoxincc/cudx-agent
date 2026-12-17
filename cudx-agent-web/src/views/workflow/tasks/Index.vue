<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Check, CircleClose, Finished, Refresh, View } from '@element-plus/icons-vue'
import {
  workflowApi,
  type WorkflowCcRecord,
  type WorkflowInstance,
  type WorkflowTask
} from '../../../api/workflow'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import InstanceDetailDrawer from './InstanceDetailDrawer.vue'

const activeTab = ref<'TODO' | 'DONE' | 'STARTED' | 'CC'>('TODO')
const taskTableRef = ref<InstanceType<typeof CudxTable<WorkflowTask>> | null>(null)
const startedTableRef = ref<InstanceType<typeof CudxTable<WorkflowInstance>> | null>(null)
const ccTableRef = ref<InstanceType<typeof CudxTable<WorkflowCcRecord>> | null>(null)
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

async function fetchMyCc(params: { pageNum: number; pageSize: number }) {
  return workflowApi.pageMyCc({
    keyword: query.keyword,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

watch(activeTab, (next, prev) => {
  if ((next === 'TODO' || next === 'DONE') && (prev === 'TODO' || prev === 'DONE')) {
    taskTableRef.value?.reload(true)
  }
})

function reloadActive() {
  if (activeTab.value === 'STARTED') {
    startedTableRef.value?.reload()
  } else if (activeTab.value === 'CC') {
    ccTableRef.value?.reload()
  } else {
    taskTableRef.value?.reload()
  }
}

async function handleOpenCcDetail(row: WorkflowCcRecord) {
  if (!row.isRead) {
    try {
      await workflowApi.markCcRead(row.id)
      row.isRead = true
    } catch {
      // 忽略已读标记异常，继续打开详情
    }
  }
  detailRef.value?.open(row.instanceId)
}

async function handleMarkAllCcRead() {
  try {
    await workflowApi.markAllCcRead()
    ElMessage.success('已全部标为已读')
    await ccTableRef.value?.reload()
  } catch (err: any) {
    showApiError(err, '操作失败')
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
      <el-button v-if="activeTab === 'CC'" :icon="Finished" @click="handleMarkAllCcRead">全部已读</el-button>
      <el-button :icon="Refresh" @click="reloadActive">刷新</el-button>
    </template>

    <div class="tasks-tabs-wrap">
      <el-tabs v-model="activeTab" class="tasks-tabs">
        <el-tab-pane label="待我审批" name="TODO" />
        <el-tab-pane label="我已处理" name="DONE" />
        <el-tab-pane label="我发起的" name="STARTED" />
        <el-tab-pane label="抄送我的" name="CC" />
      </el-tabs>

      <CudxTable
        v-if="activeTab === 'TODO' || activeTab === 'DONE'"
        ref="taskTableRef"
        :request="fetchTasks"
        :query="query"
        error-message="加载审批任务失败"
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
        <el-table-column label="到达时间" width="180">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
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
        v-else-if="activeTab === 'STARTED'"
        ref="startedTableRef"
        :request="fetchMyStarted"
        :query="query"
        error-message="加载我发起的流程失败"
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
        <el-table-column label="发起时间" width="180">
          <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
        </el-table-column>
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
      <CudxTable
        v-else
        ref="ccTableRef"
        :request="fetchMyCc"
        :query="query"
        error-message="加载抄送记录失败"
      >
        <template #search>
          <el-input v-model="query.keyword" placeholder="搜索流程标题或名称" clearable style="width: 240px" />
        </template>

        <el-table-column prop="instanceTitle" label="流程标题" min-width="220" show-overflow-tooltip />
        <el-table-column prop="flowName" label="所属流程" min-width="150" />
        <el-table-column label="阅读状态" width="96" align="center">
          <template #default="{ row }">
            <el-tag :type="row.isRead ? 'info' : 'warning'" size="small">
              {{ row.isRead ? '已读' : '未读' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="抄送时间" width="180">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" link :icon="View" @click="handleOpenCcDetail(row)">
              查看详情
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
