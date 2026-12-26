<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Check, CircleClose, Finished, Refresh, View } from '@element-plus/icons-vue'
import {
  workflowApi,
  type WorkflowCcRecord,
  type WorkflowInstance,
  type WorkflowTask
} from '@/api/workflow'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import { getWorkflowStatusLabel, getWorkflowStatusTagType } from '@/utils/workflowStatus'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import InstanceDetailDrawer from './InstanceDetailDrawer.vue'

const { t } = useI18n()
const activeTab = ref<'TODO' | 'DONE' | 'STARTED' | 'CC'>('TODO')
const taskTableRef = ref<CudxTableInstance<WorkflowTask> | null>(null)
const startedTableRef = ref<CudxTableInstance<WorkflowInstance> | null>(null)
const ccTableRef = ref<CudxTableInstance<WorkflowCcRecord> | null>(null)
const detailRef = ref<InstanceType<typeof InstanceDetailDrawer> | null>(null)

const query = reactive({
  keyword: ''
})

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
    ElMessage.success(t('workflow.tasks.markAllReadSuccess'))
    await ccTableRef.value?.reload()
  } catch (err: any) {
    showApiError(err, t('common.failed'))
  }
}

async function handleWithdraw(row: WorkflowInstance) {
  try {
    await ElMessageBox.confirm(
      t('workflow.tasks.withdrawConfirmMessage', { title: row.title }),
      t('workflow.tasks.withdrawConfirmTitle'),
      {
        type: 'warning',
        confirmButtonText: t('workflow.tasks.withdrawConfirmButton'),
        cancelButtonText: t('common.cancel')
      }
    )
    await workflowApi.terminateInstance(row.id, t('workflow.tasks.withdrawReason'))
    ElMessage.success(t('workflow.tasks.withdrawSuccess'))
    await startedTableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, t('workflow.tasks.withdrawFailed'))
    }
  }
}
</script>

<template>
  <CudxPage :title="t('pages.workflow.tasksTitle')" :subtitle="t('workflow.tasks.subtitle')">
    <template #actions>
      <el-button v-if="activeTab === 'CC'" :icon="Finished" @click="handleMarkAllCcRead">{{ t('workflow.tasks.markAllRead') }}</el-button>
      <el-button :icon="Refresh" @click="reloadActive">{{ t('common.refresh') }}</el-button>
    </template>

    <div class="tasks-tabs-wrap">
      <el-tabs v-model="activeTab" class="tasks-tabs">
        <el-tab-pane :label="t('workflow.tasks.tabTodo')" name="TODO" />
        <el-tab-pane :label="t('workflow.tasks.tabDone')" name="DONE" />
        <el-tab-pane :label="t('workflow.tasks.tabStarted')" name="STARTED" />
        <el-tab-pane :label="t('workflow.tasks.tabCc')" name="CC" />
      </el-tabs>

      <CudxTable
        v-if="activeTab === 'TODO' || activeTab === 'DONE'"
        ref="taskTableRef"
        :request="fetchTasks"
        :query="query"
        :error-message="t('workflow.tasks.loadTasksFailed')"
      >
        <template #search>
          <el-input v-model="query.keyword" :placeholder="t('workflow.tasks.searchTaskPlaceholder')" clearable style="width: 240px" />
        </template>

        <el-table-column prop="instanceTitle" :label="t('workflow.tasks.flowTitle')" min-width="220" show-overflow-tooltip />
        <el-table-column prop="flowName" :label="t('workflow.tasks.belongFlow')" min-width="140" />
        <el-table-column prop="nodeName" :label="t('workflow.tasks.approvalNode')" min-width="140" />
        <el-table-column prop="starterName" :label="t('workflow.tasks.starter')" width="110" />
        <el-table-column :label="t('common.status')" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="getWorkflowStatusTagType(row.status)" size="small">
              {{ getWorkflowStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('workflow.tasks.arrivedAt')" width="180">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column :label="t('common.actions')" width="140" fixed="right">
          <template #default="{ row }">
            <el-button
              size="small"
              type="primary"
              link
              :icon="row.status === 'PENDING' ? Check : View"
              @click="detailRef?.open(row.instanceId, row)"
            >
              {{ row.status === 'PENDING' ? t('workflow.tasks.handleApproval') : t('workflow.tasks.viewDetail') }}
            </el-button>
          </template>
        </el-table-column>
      </CudxTable>

      <CudxTable
        v-else-if="activeTab === 'STARTED'"
        ref="startedTableRef"
        :request="fetchMyStarted"
        :query="query"
        :error-message="t('workflow.tasks.loadStartedFailed')"
      >
        <template #search>
          <el-input v-model="query.keyword" :placeholder="t('workflow.tasks.searchTitlePlaceholder')" clearable style="width: 240px" />
        </template>

        <el-table-column prop="title" :label="t('workflow.tasks.flowTitle')" min-width="220" show-overflow-tooltip />
        <el-table-column prop="flowName" :label="t('workflow.tasks.belongFlow')" min-width="140" />
        <el-table-column :label="t('common.status')" width="96" align="center">
          <template #default="{ row }">
            <BizDictTag code="wf_instance_status" :value="row.status" />
          </template>
        </el-table-column>
        <el-table-column :label="t('workflow.tasks.startedAt')" width="180">
          <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column :label="t('common.actions')" width="180" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" link :icon="View" @click="detailRef?.open(row.id)">
              {{ t('workflow.tasks.viewProgress') }}
            </el-button>
            <el-button
              v-if="row.status === 'RUNNING' || row.status === 'WAITING_HUMAN'"
              size="small"
              type="danger"
              link
              :icon="CircleClose"
              @click="handleWithdraw(row)"
            >
              {{ t('workflow.tasks.withdraw') }}
            </el-button>
          </template>
        </el-table-column>
      </CudxTable>
      <CudxTable
        v-else
        ref="ccTableRef"
        :request="fetchMyCc"
        :query="query"
        :error-message="t('workflow.tasks.loadCcFailed')"
      >
        <template #search>
          <el-input v-model="query.keyword" :placeholder="t('workflow.tasks.searchTitlePlaceholder')" clearable style="width: 240px" />
        </template>

        <el-table-column prop="instanceTitle" :label="t('workflow.tasks.flowTitle')" min-width="220" show-overflow-tooltip />
        <el-table-column prop="flowName" :label="t('workflow.tasks.belongFlow')" min-width="150" />
        <el-table-column :label="t('workflow.tasks.readStatus')" width="96" align="center">
          <template #default="{ row }">
            <el-tag :type="row.isRead ? 'info' : 'warning'" size="small">
              {{ row.isRead ? t('workflow.tasks.read') : t('workflow.tasks.unread') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('workflow.tasks.ccTime')" width="180">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column :label="t('common.actions')" width="140" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" link :icon="View" @click="handleOpenCcDetail(row)">
              {{ t('workflow.tasks.viewDetail') }}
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
