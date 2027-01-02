<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { formatDateTime } from '@/utils/date'
import { onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CircleClose, Delete, Refresh } from '@element-plus/icons-vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import DetailDrawer from './DetailDrawer.vue'
import CleanDialog from './CleanDialog.vue'
import { jobApi, type JobLogItem } from '@/api/job'
import { showApiError } from '@/utils/http'
import { useDict } from '@/composables/useDict'

defineOptions({ name: 'JobLogsView' })

useDict('job_trigger_type', 'job_trigger_status', 'job_exec_status')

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
  // 编码是历史快照，按任务编号查看时应同时包含改名之前的日志。
  return jobApi.pageLogs(params.jobId ? { ...params, jobCode: undefined } : params)
}

async function onKill(row: JobLogItem) {
  try {
    await ElMessageBox.confirm(
      // 确认强制终止任务「{name}」的当前执行实例吗？
      t('ops.jobs.logs.killConfirm', { name: row.jobName }),
      // 终止确认
      t('ops.jobs.logs.killConfirmTitle'),
      {
        type: 'warning',
        // 确认终止
        confirmButtonText: t('ops.jobs.logs.killConfirmBtn'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    const ok = await jobApi.killLog(row.id)
    // 已下发终止信号 / 已标记终止（目标实例可能已结束）
    ElMessage.success(ok ? t('ops.jobs.logs.killSent') : t('ops.jobs.logs.killMarked'))
    tableRef.value?.reload()
  } catch (e: any) {
    if (e !== 'cancel' && e !== 'close') {
      // 终止任务失败
      showApiError(e, t('ops.jobs.logs.killFailed'))
    }
  }
}

function loadRouteLogs() {
  query.jobId = typeof route.query.jobId === 'string' ? route.query.jobId : ''
  query.jobCode = typeof route.query.jobCode === 'string' ? route.query.jobCode : ''
  query.triggerType = ''
  query.handleStatus = ''
  void tableRef.value?.reload(true)
}

// 先让表格保存空筛选快照，再按路由发起唯一一次首屏查询。
onMounted(loadRouteLogs)
watch(() => route.fullPath, () => {
  if (route.path === '/jobs/logs') loadRouteLogs()
})
const { t } = useI18n()
</script>

<template>
  <!-- 定时任务执行日志 / 追踪每次任务触发、执行实例、分片重试与执行输出详情，支持人工终止运行中任务 -->
  <CudxPage :title="t('pages.jobs.logsTitle')" :subtitle="t('ops.jobs.logs.subtitle')">
    <template #actions>
      <AuthPermission perm="job:log:clean">
        <!-- 删除 -->
        <el-button :icon="Delete" @click="cleanDialogRef?.open()">{{ t('common.delete') }}</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载任务执行日志失败 -->
    <CudxTable
      ref="tableRef"
      :request="loadLogs"
      :auto-load="false"
      :query="query"
      row-key="id"
      :error-message="t('ops.jobs.logs.loadFailed')"
    >
      <template #search="{ search }">
        <!-- 任务编码 -->
        <el-input
          v-model="query.jobCode"
          @update:model-value="query.jobId = ''"
          :placeholder="t('ops.jobs.form.jobCode')"
          clearable
          style="width: 190px"
          @keyup.enter="search"
          @clear="search"
        />
        <!-- 触发类型 -->
        <BizDictSelect
          v-model="query.triggerType"
          code="job_trigger_type"
          :placeholder="t('ops.jobs.logs.triggerType')"
          style="width: 135px"
          @change="search"
        />
        <!-- 执行状态 -->
        <BizDictSelect
          v-model="query.handleStatus"
          code="job_exec_status"
          :placeholder="t('ops.jobs.logs.execStatus')"
          style="width: 135px"
          @change="search"
        />
      </template>

      <!-- 任务名称 -->
      <el-table-column prop="jobName" :label="t('ops.jobs.list.colJobName')" min-width="175" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="job-name-cell">
            <span class="job-title">{{ row.jobName }}</span>
            <span class="job-code">{{ row.jobCode }}</span>
          </div>
        </template>
      </el-table-column>

      <!-- 触发方式 -->
      <el-table-column prop="triggerType" :label="t('ops.jobs.logs.triggerMethod')" width="105" align="center">
        <template #default="{ row }">
          <BizDictTag code="job_trigger_type" :value="row.triggerType" effect="plain" />
        </template>
      </el-table-column>

      <!-- 执行节点 -->
      <el-table-column prop="executorAddress" :label="t('ops.jobs.logs.colExecutorAddress')" min-width="155" show-overflow-tooltip>
        <template #default="{ row }">
          <code>{{ row.executorAddress || '-' }}</code>
        </template>
      </el-table-column>

      <!-- 调度结果 -->
      <el-table-column prop="triggerStatus" :label="t('ops.jobs.logs.colTriggerStatus')" width="100" align="center">
        <template #default="{ row }">
          <BizDictTag code="job_trigger_status" :value="row.triggerStatus" effect="light" />
        </template>
      </el-table-column>

      <!-- 执行状态 -->
      <el-table-column prop="handleStatus" :label="t('ops.jobs.logs.execStatus')" width="105" align="center">
        <template #default="{ row }">
          <BizDictTag code="job_exec_status" :value="row.handleStatus" />
        </template>
      </el-table-column>

      <!-- 耗时 -->
      <el-table-column prop="durationMs" :label="t('ops.jobs.logs.colDuration')" width="95" align="right">
        <template #default="{ row }">
          {{ row.durationMs !== null && row.durationMs !== undefined ? `${row.durationMs} ms` : '-' }}
        </template>
      </el-table-column>

      <!-- 触发时间 -->
      <el-table-column :label="t('ops.jobs.logs.colTriggerTime')" width="165">
        <template #default="{ row }">
          {{ formatDateTime(row.triggerTime) }}
        </template>
      </el-table-column>

      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="150" fixed="right">
        <template #default="{ row }">
          <!-- 详情 -->
          <CudxLinkButton preset="view" @click="detailDrawerRef?.open(row)">{{ t('ops.jobs.logs.actionDetail') }}</CudxLinkButton>
          <CudxLinkButton
            v-if="row.handleStatus === 'RUNNING' || row.handleStatus === 'WAITING'"
            perm="job:log:kill"
            type="danger"
            :icon="CircleClose"
            @click="onKill(row)"
          >
            <!-- 终止 -->
            {{ t('ops.jobs.logs.actionKill') }}
          </CudxLinkButton>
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
  font-family: var(--cudx-font-mono);
}
</style>
