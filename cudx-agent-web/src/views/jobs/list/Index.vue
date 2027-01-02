<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { formatDateTime } from '@/utils/date'
import { onMounted, onScopeDispose, reactive, ref } from 'vue'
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
import { canUseJobHandler } from './handlerAccess'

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

// 首屏加载与打开表单都会请求执行器，只接收最近一次刷新的结果。
let executorVersion = 0
onScopeDispose(() => { executorVersion++ })

async function loadExecutors() {
  const version = ++executorVersion
  loadingExecutors.value = true
  try {
    const services = await jobApi.listExecutors()
    if (version === executorVersion) executors.value = services
  } catch (e) {
    if (version !== executorVersion) return
    // 加载在线执行器列表失败
    showApiError(e, t('ops.jobs.list.loadExecutorsFailed'))
  } finally {
    if (version === executorVersion) loadingExecutors.value = false
  }
}

async function onToggleStatus(row: JobInfoItem) {
  const running = row.status === 1
  try {
    if (running) {
      await jobApi.stopJob(row.id)
      // 已暂停任务「{name}」
      ElMessage.success(t('ops.jobs.list.stoppedSuccess', { name: row.jobName }))
    } else {
      await jobApi.startJob(row.id)
      // 已启动任务「{name}」
      ElMessage.success(t('ops.jobs.list.startedSuccess', { name: row.jobName }))
    }
    tableRef.value?.reload()
  } catch (e: any) {
    // 暂停任务失败 / 启动任务失败
    showApiError(e, running ? t('ops.jobs.list.stopFailed') : t('ops.jobs.list.startFailed'))
  }
}

async function onDelete(row: JobInfoItem) {
  try {
    await ElMessageBox.confirm(
      // 确认删除定时任务「{name} ({code})」吗？
      t('ops.jobs.list.deleteConfirm', { name: row.jobName, code: row.jobCode }),
      // 删除确认
      t('ops.jobs.list.deleteConfirmTitle'),
      {
        type: 'warning',
        // 确认删除
        confirmButtonText: t('ops.jobs.list.deleteConfirmBtn'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    await jobApi.deleteJob(row.id)
    // 删除成功
    ElMessage.success(t('ops.jobs.list.deleteSuccess'))
    await tableRef.value?.removeAndReload()
  } catch (e: any) {
    if (e !== 'cancel' && e !== 'close') {
      // 删除任务失败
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
  <!-- 定时任务管理 / 统一管理平台分布式定时任务，支持 Cron/固定频率/一次性调度、动态执行器路由与失败告警 -->
  <CudxPage :title="t('pages.jobs.listTitle')" :subtitle="t('ops.jobs.list.subtitle')">
    <template #actions>
      <AuthPermission perm="job:info:create">
        <!-- 新增 -->
        <el-button type="primary" :icon="Plus" @click="formDrawerRef?.openCreate()">{{ t('common.create') }}</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载定时任务列表失败 -->
    <CudxTable
      ref="tableRef"
      :request="loadJobs"
      :query="query"
      row-key="id"
      :error-message="t('ops.jobs.list.loadFailed')"
    >
      <template #search="{ search }">
        <!-- 任务名称 / 编码 / 处理器 -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('ops.jobs.list.keywordPlaceholder')"
          clearable
          style="width: 220px"
          @keyup.enter="search"
          @clear="search"
        />
        <!-- 任务分组 -->
        <BizDictSelect
          v-model="query.jobGroup"
          code="job_group"
          :placeholder="t('ops.jobs.list.jobGroup')"
          style="width: 130px"
          @change="search"
        />
        <!-- 目标服务 -->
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
        <!-- 运行状态 -->
        <BizDictSelect
          v-model="query.status"
          code="job_status"
          :placeholder="t('ops.jobs.list.runStatus')"
          style="width: 120px"
          @change="search"
        />
      </template>

      <!-- 任务名称 -->
      <el-table-column prop="jobName" :label="t('ops.jobs.list.colJobName')" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="job-name-cell">
            <span class="job-title">{{ row.jobName }}</span>
            <span class="job-code">{{ row.jobCode }}</span>
          </div>
        </template>
      </el-table-column>

      <!-- 分组 -->
      <el-table-column prop="jobGroup" :label="t('ops.jobs.list.colGroup')" width="95" align="center">
        <template #default="{ row }">
          <BizDictTag code="job_group" :value="row.jobGroup" effect="plain" />
        </template>
      </el-table-column>

      <!-- 执行目标 -->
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

      <!-- 调度规则 -->
      <el-table-column :label="t('ops.jobs.list.colSchedule')" min-width="195" show-overflow-tooltip>
        <template #default="{ row }">
          <BizDictTag code="job_schedule_type" :value="row.scheduleType" effect="plain" style="margin-right: 6px" />
          <code>{{ row.scheduleConf }}</code>
        </template>
      </el-table-column>

      <!-- 状态 -->
      <el-table-column prop="status" :label="t('common.status')" width="90" align="center">
        <template #default="{ row }">
          <BizDictTag code="job_status" :value="row.status" />
        </template>
      </el-table-column>

      <!-- 下次触发时间 -->
      <el-table-column :label="t('ops.jobs.list.colNextTrigger')" width="165">
        <template #default="{ row }">
          {{ row.status === 1 ? formatDateTime(row.nextTriggerTime) : '-' }}
        </template>
      </el-table-column>

      <!-- 上次触发时间 -->
      <el-table-column :label="t('ops.jobs.list.colLastTrigger')" width="165">
        <template #default="{ row }">
          {{ formatDateTime(row.lastTriggerTime) }}
        </template>
      </el-table-column>

      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="260" fixed="right">
        <template #default="{ row }">
          <AuthPermission v-if="canUseJobHandler(row.handlerName)" perm="job:info:trigger">
            <!-- 执行 -->
            <el-button link size="small" type="primary" :icon="CaretRight" @click="triggerDialogRef?.open(row)">{{ t('ops.jobs.list.actionTrigger') }}</el-button>
          </AuthPermission>
          <AuthPermission v-if="row.status === 1 || canUseJobHandler(row.handlerName)" perm="job:info:toggle">
            <el-button
              link
              size="small"
              :type="row.status === 1 ? 'warning' : 'success'"
              :icon="row.status === 1 ? VideoPause : VideoPlay"
              @click="onToggleStatus(row)"
            >
              <!-- 暂停 / 启动 -->
              {{ row.status === 1 ? t('ops.jobs.list.actionPause') : t('ops.jobs.list.actionStart') }}
            </el-button>
          </AuthPermission>
          <!-- 日志 -->
          <el-button link size="small" type="info" :icon="Document" @click="jumpToLogs(row)">{{ t('ops.jobs.list.actionLogs') }}</el-button>
          <AuthPermission perm="job:info:update">
            <!-- 编辑 -->
            <el-button link size="small" type="primary" :icon="Edit" @click="formDrawerRef?.openEdit(row)">{{ t('common.edit') }}</el-button>
          </AuthPermission>
          <AuthPermission perm="job:info:delete">
            <!-- 删除 -->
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
  font-family: var(--cudx-font-mono);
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
