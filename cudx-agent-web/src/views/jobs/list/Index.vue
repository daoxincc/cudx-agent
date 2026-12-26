<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { formatDateTime } from '@/utils/date'
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  CaretRight,
  Delete,
  Document,
  Edit,
  Plus,
  Refresh,
  VideoPause,
  VideoPlay
} from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import JobForm from './Form.vue'
import TriggerDialog from './TriggerDialog.vue'
import { jobApi, type ExecutorServiceItem, type JobInfoItem } from '@/api/job'
import { showApiError } from '@/utils/http'

defineOptions({ name: 'JobListView' })

const router = useRouter()
const tableRef = ref<CudxTableInstance<JobInfoItem> | null>(null)
const formDrawerRef = ref<InstanceType<typeof JobForm> | null>(null)
const triggerDialogRef = ref<InstanceType<typeof TriggerDialog> | null>(null)

const executors = ref<ExecutorServiceItem[]>([])
const loadingExecutors = ref(false)

const query = reactive({
  keyword: '',
  jobGroup: '',
  serviceName: '',
  status: ''
})

async function loadJobs(params: Record<string, unknown>) {
  return jobApi.pageJobs(params)
}

async function loadExecutors() {
  loadingExecutors.value = true
  try {
    executors.value = await jobApi.listExecutors()
  } catch (e: any) {
    showApiError(e, t('ops.jobs.list.loadExecutorsFailed'))
  } finally {
    loadingExecutors.value = false
  }
}

async function onToggleStatus(row: JobInfoItem) {
  const running = row.status === 1
  try {
    if (running) {
      await jobApi.stopJob(row.id)
      ElMessage.success(t('ops.jobs.list.stoppedSuccess', { name: row.jobName }))
    } else {
      await jobApi.startJob(row.id)
      ElMessage.success(t('ops.jobs.list.startedSuccess', { name: row.jobName }))
    }
    tableRef.value?.reload()
  } catch (e: any) {
    showApiError(e, running ? t('ops.jobs.list.stopFailed') : t('ops.jobs.list.startFailed'))
  }
}

async function onDelete(row: JobInfoItem) {
  try {
    await ElMessageBox.confirm(
      t('ops.jobs.list.deleteConfirm', { name: row.jobName, code: row.jobCode }),
      t('ops.jobs.list.deleteConfirmTitle'),
      {
        type: 'warning',
        confirmButtonText: t('ops.jobs.list.deleteConfirmBtn'),
        cancelButtonText: t('common.cancel')
      }
    )
    await jobApi.deleteJob(row.id)
    ElMessage.success(t('ops.jobs.list.deleteSuccess'))
    await tableRef.value?.removeAndReload()
  } catch (e: any) {
    if (e !== 'cancel' && e !== 'close') {
      showApiError(e, t('ops.jobs.list.deleteFailed'))
    }
  }
}

function jumpToLogs(row: JobInfoItem) {
  router.push({
    path: '/jobs/logs',
    query: { jobId: row.id, jobCode: row.jobCode }
  })
}


onMounted(() => {
  loadExecutors()
})
const { t } = useI18n()
</script>

<template>
  <CudxPage :title="t('pages.jobs.listTitle')" :subtitle="t('ops.jobs.list.subtitle')">
    <template #actions>
      <AuthPermission perm="job:info:create">
        <el-button type="primary" :icon="Plus" @click="formDrawerRef?.openCreate()">{{ t('common.create') }}</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="loadJobs"
      :query="query"
      row-key="id"
      :error-message="t('ops.jobs.list.loadFailed')"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.keyword"
          :placeholder="t('ops.jobs.list.keywordPlaceholder')"
          clearable
          style="width: 220px"
          @keyup.enter="search"
          @clear="search"
        />
        <BizDictSelect
          v-model="query.jobGroup"
          code="job_group"
          :placeholder="t('ops.jobs.list.jobGroup')"
          style="width: 130px"
          @change="search"
        />
        <el-select
          v-model="query.serviceName"
          :placeholder="t('ops.jobs.list.targetService')"
          clearable
          filterable
          style="width: 190px"
          @change="search"
        >
          <el-option
            v-for="svc in executors"
            :key="svc.serviceName"
            :label="`${svc.serviceName} (${svc.instanceCount})`"
            :value="svc.serviceName"
          />
        </el-select>
        <BizDictSelect
          v-model="query.status"
          code="job_status"
          :placeholder="t('ops.jobs.list.runStatus')"
          style="width: 120px"
          @change="search"
        />
      </template>

      <el-table-column prop="jobName" :label="t('ops.jobs.list.colJobName')" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="job-name-cell">
            <span class="job-title">{{ row.jobName }}</span>
            <span class="job-code">{{ row.jobCode }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column prop="jobGroup" :label="t('ops.jobs.list.colGroup')" width="95" align="center">
        <template #default="{ row }">
          <BizDictTag code="job_group" :value="row.jobGroup" effect="plain" />
        </template>
      </el-table-column>

      <el-table-column :label="t('ops.jobs.list.colTarget')" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="target-cell">
            <BizDictTag code="job_executor_type" :value="row.executorType" effect="light" />
            <span class="target-text">
              {{ row.executorType === 'BEAN' ? `${row.serviceName || '-'} / ${row.handlerName}` : row.handlerName }}
            </span>
          </div>
        </template>
      </el-table-column>

      <el-table-column :label="t('ops.jobs.list.colSchedule')" min-width="195" show-overflow-tooltip>
        <template #default="{ row }">
          <BizDictTag code="job_schedule_type" :value="row.scheduleType" effect="plain" style="margin-right: 6px" />
          <code>{{ row.scheduleConf }}</code>
        </template>
      </el-table-column>

      <el-table-column prop="status" :label="t('common.status')" width="90" align="center">
        <template #default="{ row }">
          <BizDictTag code="job_status" :value="row.status" />
        </template>
      </el-table-column>

      <el-table-column :label="t('ops.jobs.list.colNextTrigger')" width="165">
        <template #default="{ row }">
          {{ row.status === 1 ? formatDateTime(row.nextTriggerTime) : '-' }}
        </template>
      </el-table-column>

      <el-table-column :label="t('ops.jobs.list.colLastTrigger')" width="165">
        <template #default="{ row }">
          {{ formatDateTime(row.lastTriggerTime) }}
        </template>
      </el-table-column>

      <el-table-column :label="t('common.actions')" width="260" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="job:info:trigger">
            <el-button link size="small" type="primary" :icon="CaretRight" @click="triggerDialogRef?.open(row)">{{ t('ops.jobs.list.actionTrigger') }}</el-button>
          </AuthPermission>
          <AuthPermission perm="job:info:toggle">
            <el-button
              link
              size="small"
              :type="row.status === 1 ? 'warning' : 'success'"
              :icon="row.status === 1 ? VideoPause : VideoPlay"
              @click="onToggleStatus(row)"
            >
              {{ row.status === 1 ? t('ops.jobs.list.actionPause') : t('ops.jobs.list.actionStart') }}
            </el-button>
          </AuthPermission>
          <el-button link size="small" type="info" :icon="Document" @click="jumpToLogs(row)">{{ t('ops.jobs.list.actionLogs') }}</el-button>
          <AuthPermission perm="job:info:update">
            <el-button link size="small" type="primary" :icon="Edit" @click="formDrawerRef?.openEdit(row)">{{ t('common.edit') }}</el-button>
          </AuthPermission>
          <AuthPermission perm="job:info:delete">
            <el-button link size="small" type="danger" :icon="Delete" @click="onDelete(row)">{{ t('common.delete') }}</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <JobForm
      ref="formDrawerRef"
      :executors="executors"
      :loading-executors="loadingExecutors"
      @refresh-executors="loadExecutors"
      @submitted="tableRef?.reload()"
    />

    <TriggerDialog ref="triggerDialogRef" @triggered="tableRef?.reload()" />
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

.target-cell {
  display: flex;
  align-items: center;
  gap: 6px;
}

.target-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
