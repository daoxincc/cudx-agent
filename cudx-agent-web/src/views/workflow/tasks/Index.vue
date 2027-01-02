<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { nextTick, onActivated, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Check, CircleClose, Finished, Refresh, View } from '@element-plus/icons-vue'
import {
  workflowApi,
  type WorkflowCcRecord,
  type WorkflowInstance,
  type WorkflowTask
} from '@/api/workflow'
import { showApiError } from '@/utils/http'
import { logWarn } from '@/utils/errorLog'
import { formatDateTime } from '@/utils/date'
import { getWorkflowStatusLabel, getWorkflowStatusTagType } from '@/utils/workflowStatus'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import InstanceDetailDrawer from './InstanceDetailDrawer.vue'

defineOptions({ name: 'WorkflowTasksView' })

type WorkflowTasksTab = 'TODO' | 'DONE' | 'STARTED' | 'CC'

const VALID_TABS = new Set<WorkflowTasksTab>(['TODO', 'DONE', 'STARTED', 'CC'])

function resolveTabFromQuery(rawTab: unknown): WorkflowTasksTab | null {
  const value = Array.isArray(rawTab) ? rawTab[0] : rawTab
  if (typeof value !== 'string') return null
  const normalized = value.trim().toUpperCase() as WorkflowTasksTab
  return VALID_TABS.has(normalized) ? normalized : null
}

const { t } = useI18n()
const route = useRoute()
const activeTab = ref<WorkflowTasksTab>(resolveTabFromQuery(route.query.tab) ?? 'TODO')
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

async function syncTabFromRoute(reloadIfMatched: boolean) {
  const target = resolveTabFromQuery(route.query.tab)
  if (!target) return
  if (activeTab.value !== target) {
    activeTab.value = target
  }
  if (reloadIfMatched) {
    await nextTick()
    reloadActive()
  }
}

watch(
  () => route.query.tab,
  () => {
    void syncTabFromRoute(true)
  }
)

onActivated(() => {
  void syncTabFromRoute(true)
})

async function handleOpenCcDetail(row: WorkflowCcRecord) {
  if (!row.isRead) {
    try {
      await workflowApi.markCcRead(row.id)
      row.isRead = true
    } catch (err: unknown) {
      logWarn('WorkflowTasks', '标记抄送记录已读失败，仍将继续打开详情', err)
    }
  }
  detailRef.value?.open(row.instanceId)
}

async function handleMarkAllCcRead() {
  try {
    await workflowApi.markAllCcRead()
    // 已全部标为已读
    ElMessage.success(t('workflow.tasks.markAllReadSuccess'))
    await ccTableRef.value?.reload()
  } catch (err: any) {
    // 操作失败
    showApiError(err, t('common.failed'))
  }
}

async function handleWithdraw(row: WorkflowInstance) {
  try {
    await ElMessageBox.confirm(
      // 确定撤回流程「{title}」吗？撤回后所有待办审批任务将作废。
      t('workflow.tasks.withdrawConfirmMessage', { title: row.title }),
      // 撤回流程
      t('workflow.tasks.withdrawConfirmTitle'),
      {
        type: 'warning',
        // 确定撤回
        confirmButtonText: t('workflow.tasks.withdrawConfirmButton'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    // 发起人主动撤回
    await workflowApi.terminateInstance(row.id, t('workflow.tasks.withdrawReason'))
    // 流程已撤回
    ElMessage.success(t('workflow.tasks.withdrawSuccess'))
    await startedTableRef.value?.reload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 撤回失败
      showApiError(err, t('workflow.tasks.withdrawFailed'))
    }
  }
}
</script>

<template>
  <!-- 我的待办 / 统一办理待我审批的任务、回顾已办记录并跟踪我发起的工作流进度 -->
  <CudxPage :title="t('pages.workflow.tasksTitle')" :subtitle="t('workflow.tasks.subtitle')">
    <template #actions>
      <!-- 全部已读 -->
      <el-button v-if="activeTab === 'CC'" :icon="Finished" @click="handleMarkAllCcRead">{{ t('workflow.tasks.markAllRead') }}</el-button>
      <!-- 刷新 -->
      <el-button :icon="Refresh" @click="reloadActive">{{ t('common.refresh') }}</el-button>
    </template>

    <div class="tasks-tabs-wrap">
      <el-tabs v-model="activeTab" class="tasks-tabs">
        <!-- 待我审批 -->
        <el-tab-pane :label="t('workflow.tasks.tabTodo')" name="TODO" />
        <!-- 我已处理 -->
        <el-tab-pane :label="t('workflow.tasks.tabDone')" name="DONE" />
        <!-- 我发起的 -->
        <el-tab-pane :label="t('workflow.tasks.tabStarted')" name="STARTED" />
        <!-- 抄送我的 -->
        <el-tab-pane :label="t('workflow.tasks.tabCc')" name="CC" />
      </el-tabs>

      <!-- Tab 内容区：待我审批 / 我已处理 审批任务列表 -->
      <!-- i18n(error-message): 加载审批任务失败 -->
      <CudxTable
        v-if="activeTab === 'TODO' || activeTab === 'DONE'"
        ref="taskTableRef"
        :request="fetchTasks"
        :query="query"
        :error-message="t('workflow.tasks.loadTasksFailed')"
      >
        <template #search>
          <!-- 搜索流程标题 / 流程名称 / 节点 -->
          <el-input v-model="query.keyword" :placeholder="t('workflow.tasks.searchTaskPlaceholder')" clearable style="width: 240px" />
        </template>

        <!-- 流程标题 -->
        <el-table-column prop="instanceTitle" :label="t('workflow.tasks.flowTitle')" min-width="220" show-overflow-tooltip />
        <!-- 所属流程 -->
        <el-table-column prop="flowName" :label="t('workflow.tasks.belongFlow')" min-width="140" />
        <!-- 审批节点 -->
        <el-table-column prop="nodeName" :label="t('workflow.tasks.approvalNode')" min-width="140" />
        <!-- 发起人 -->
        <el-table-column prop="starterName" :label="t('workflow.tasks.starter')" width="110" />
        <!-- 状态 -->
        <el-table-column :label="t('common.status')" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="getWorkflowStatusTagType(row.status)" size="small">
              {{ getWorkflowStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <!-- 到达时间 -->
        <el-table-column :label="t('workflow.tasks.arrivedAt')" width="180">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <!-- 操作 -->
        <el-table-column :label="t('common.actions')" width="140" fixed="right">
          <template #default="{ row }">
            <el-button
              size="small"
              type="primary"
              link
              :icon="row.status === 'PENDING' ? Check : View"
              @click="detailRef?.open(row.instanceId, row)"
            >
              <!-- 审批办理 / 查看详情 -->
              {{ row.status === 'PENDING' ? t('workflow.tasks.handleApproval') : t('workflow.tasks.viewDetail') }}
            </el-button>
          </template>
        </el-table-column>
      </CudxTable>

      <!-- Tab 内容区：我发起的流程列表 -->
      <!-- i18n(error-message): 加载我发起的流程失败 -->
      <CudxTable
        v-else-if="activeTab === 'STARTED'"
        ref="startedTableRef"
        :request="fetchMyStarted"
        :query="query"
        :error-message="t('workflow.tasks.loadStartedFailed')"
      >
        <template #search>
          <!-- 搜索流程标题或名称 -->
          <el-input v-model="query.keyword" :placeholder="t('workflow.tasks.searchTitlePlaceholder')" clearable style="width: 240px" />
        </template>

        <!-- 流程标题 -->
        <el-table-column prop="title" :label="t('workflow.tasks.flowTitle')" min-width="220" show-overflow-tooltip />
        <!-- 所属流程 -->
        <el-table-column prop="flowName" :label="t('workflow.tasks.belongFlow')" min-width="140" />
        <!-- 状态 -->
        <el-table-column :label="t('common.status')" width="96" align="center">
          <template #default="{ row }">
            <BizDictTag code="wf_instance_status" :value="row.status" />
          </template>
        </el-table-column>
        <!-- 发起时间 -->
        <el-table-column :label="t('workflow.tasks.startedAt')" width="180">
          <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
        </el-table-column>
        <!-- 操作 -->
        <el-table-column :label="t('common.actions')" width="180" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" link :icon="View" @click="detailRef?.open(row.id)">
              <!-- 查看进度 -->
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
              <!-- 撤回 -->
              {{ t('workflow.tasks.withdraw') }}
            </el-button>
          </template>
        </el-table-column>
      </CudxTable>
      <!-- Tab 内容区：抄送我的流程列表 -->
      <!-- i18n(error-message): 加载抄送记录失败 -->
      <CudxTable
        v-else
        ref="ccTableRef"
        :request="fetchMyCc"
        :query="query"
        :error-message="t('workflow.tasks.loadCcFailed')"
      >
        <template #search>
          <!-- 搜索流程标题或名称 -->
          <el-input v-model="query.keyword" :placeholder="t('workflow.tasks.searchTitlePlaceholder')" clearable style="width: 240px" />
        </template>

        <!-- 流程标题 -->
        <el-table-column prop="instanceTitle" :label="t('workflow.tasks.flowTitle')" min-width="220" show-overflow-tooltip />
        <!-- 所属流程 -->
        <el-table-column prop="flowName" :label="t('workflow.tasks.belongFlow')" min-width="150" />
        <!-- 阅读状态 -->
        <el-table-column :label="t('workflow.tasks.readStatus')" width="96" align="center">
          <template #default="{ row }">
            <el-tag :type="row.isRead ? 'info' : 'warning'" size="small">
              <!-- 已读 / 未读 -->
              {{ row.isRead ? t('workflow.tasks.read') : t('workflow.tasks.unread') }}
            </el-tag>
          </template>
        </el-table-column>
        <!-- 抄送时间 -->
        <el-table-column :label="t('workflow.tasks.ccTime')" width="180">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <!-- 操作 -->
        <el-table-column :label="t('common.actions')" width="140" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" link :icon="View" @click="handleOpenCcDetail(row)">
              <!-- 查看详情 -->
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
