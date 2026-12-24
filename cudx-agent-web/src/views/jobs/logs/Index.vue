<script setup lang="ts">
import { formatDateTime } from '@/utils/date'
import { onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CircleClose, Delete, Refresh, View } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import DetailDrawer from './DetailDrawer.vue'
import CleanDialog from './CleanDialog.vue'
import { jobApi, type JobLogItem } from '@/api/job'
import { showApiError } from '@/utils/http'

defineOptions({ name: 'JobLogsView' })

const route = useRoute()
const tableRef = ref<CudxTableInstance<JobLogItem> | null>(null)
const detailDrawerRef = ref<InstanceType<typeof DetailDrawer> | null>(null)
const cleanDialogRef = ref<InstanceType<typeof CleanDialog> | null>(null)

const query = reactive({
  jobId: '',
  jobCode: '',
  triggerType: '',
  handleStatus: ''
})

async function loadLogs(params: Record<string, unknown>) {
  return jobApi.pageLogs(params)
}

async function onKill(row: JobLogItem) {
  try {
    await ElMessageBox.confirm(`确认强制终止任务「${row.jobName}」的当前执行实例吗？`, '终止确认', {
      type: 'warning',
      confirmButtonText: '确认终止',
      cancelButtonText: '取消'
    })
    const ok = await jobApi.killLog(row.id)
    ElMessage.success(ok ? '已下发终止信号' : '已标记终止（目标实例可能已结束）')
    tableRef.value?.reload()
  } catch (e: any) {
    if (e !== 'cancel' && e !== 'close') {
      showApiError(e, '终止任务失败')
    }
  }
}

function triggerStatusType(status: string) {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILED') return 'danger'
  return 'warning'
}


onMounted(() => {
  if (typeof route.query.jobId === 'string') {
    query.jobId = route.query.jobId
  }
  if (typeof route.query.jobCode === 'string') {
    query.jobCode = route.query.jobCode
  }
})
</script>

<template>
  <CudxPage title="定时任务执行日志" subtitle="追踪每次任务触发、执行实例、分片重试与执行输出详情，支持人工终止运行中任务">
    <template #actions>
      <AuthPermission perm="job:log:clean">
        <el-button :icon="Delete" @click="cleanDialogRef?.open()">清理日志</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="loadLogs"
      :query="query"
      row-key="id"
      error-message="加载任务执行日志失败"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.jobCode"
          placeholder="任务编码"
          clearable
          style="width: 190px"
          @keyup.enter="search"
          @clear="search"
        />
        <BizDictSelect
          v-model="query.triggerType"
          code="job_trigger_type"
          placeholder="触发类型"
          style="width: 135px"
          @change="search"
        />
        <BizDictSelect
          v-model="query.handleStatus"
          code="job_exec_status"
          placeholder="执行状态"
          style="width: 135px"
          @change="search"
        />
      </template>

      <el-table-column prop="jobName" label="任务名称" min-width="175" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="job-name-cell">
            <span class="job-title">{{ row.jobName }}</span>
            <span class="job-code">{{ row.jobCode }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column prop="triggerType" label="触发方式" width="105" align="center">
        <template #default="{ row }">
          <BizDictTag code="job_trigger_type" :value="row.triggerType" effect="plain" />
        </template>
      </el-table-column>

      <el-table-column prop="executorAddress" label="执行节点" min-width="155" show-overflow-tooltip>
        <template #default="{ row }">
          <code>{{ row.executorAddress || '-' }}</code>
        </template>
      </el-table-column>

      <el-table-column prop="triggerStatus" label="调度结果" width="100" align="center">
        <template #default="{ row }">
          <el-tag :type="triggerStatusType(row.triggerStatus)" size="small" effect="light">
            {{ row.triggerStatus }}
          </el-tag>
        </template>
      </el-table-column>

      <el-table-column prop="handleStatus" label="执行状态" width="105" align="center">
        <template #default="{ row }">
          <BizDictTag code="job_exec_status" :value="row.handleStatus" />
        </template>
      </el-table-column>

      <el-table-column prop="durationMs" label="耗时" width="95" align="right">
        <template #default="{ row }">
          {{ row.durationMs !== null && row.durationMs !== undefined ? `${row.durationMs} ms` : '-' }}
        </template>
      </el-table-column>

      <el-table-column label="触发时间" width="165">
        <template #default="{ row }">
          {{ formatDateTime(row.triggerTime) }}
        </template>
      </el-table-column>

      <el-table-column label="操作" width="150" fixed="right">
        <template #default="{ row }">
          <el-button link size="small" type="primary" :icon="View" @click="detailDrawerRef?.open(row)">详情</el-button>
          <AuthPermission perm="job:log:kill">
            <el-button
              v-if="row.handleStatus === 'RUNNING' || row.handleStatus === 'WAITING'"
              link
              size="small"
              type="danger"
              :icon="CircleClose"
              @click="onKill(row)"
            >
              终止
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <DetailDrawer ref="detailDrawerRef" />
    <CleanDialog ref="cleanDialogRef" @cleaned="tableRef?.reload()" />
  </CudxPage>
</template>

<style scoped>
.job-name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.job-title {
  font-weight: 500;
  color: var(--el-text-color-primary);
}

.job-code {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  font-family: monospace;
}
</style>
