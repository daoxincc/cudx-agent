<script setup lang="ts">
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
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import AuthPermission from '../../../components/AuthPermission.vue'
import JobForm from './Form.vue'
import TriggerDialog from './TriggerDialog.vue'
import { jobApi, type ExecutorServiceItem, type JobInfoItem } from '../../../api/job'
import { showApiError } from '../../../utils/http'

defineOptions({ name: 'JobListView' })

const router = useRouter()
const tableRef = ref<InstanceType<typeof CudxTable<JobInfoItem>> | null>(null)
const formDrawerRef = ref<InstanceType<typeof JobForm> | null>(null)
const triggerDialogRef = ref<InstanceType<typeof TriggerDialog> | null>(null)

const executors = ref<ExecutorServiceItem[]>([])
const loadingExecutors = ref(false)

const query = reactive({
  keyword: '',
  jobGroup: '',
  serviceName: '',
  status: '' as number | ''
})

async function loadJobs(params: Record<string, unknown>) {
  return jobApi.pageJobs(params)
}

async function loadExecutors() {
  loadingExecutors.value = true
  try {
    executors.value = await jobApi.listExecutors()
  } catch (e: any) {
    showApiError(e, '加载在线执行器列表失败')
  } finally {
    loadingExecutors.value = false
  }
}

async function onToggleStatus(row: JobInfoItem) {
  const running = row.status === 1
  try {
    if (running) {
      await jobApi.stopJob(row.id)
      ElMessage.success(`已暂停任务「${row.jobName}」`)
    } else {
      await jobApi.startJob(row.id)
      ElMessage.success(`已启动任务「${row.jobName}」`)
    }
    tableRef.value?.reload()
  } catch (e: any) {
    showApiError(e, running ? '暂停任务失败' : '启动任务失败')
  }
}

async function onDelete(row: JobInfoItem) {
  try {
    await ElMessageBox.confirm(`确认删除定时任务「${row.jobName} (${row.jobCode})」吗？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消'
    })
    await jobApi.deleteJob(row.id)
    ElMessage.success('删除成功')
    await tableRef.value?.removeAndReload()
  } catch (e: any) {
    if (e !== 'cancel' && e !== 'close') {
      showApiError(e, '删除任务失败')
    }
  }
}

function jumpToLogs(row: JobInfoItem) {
  router.push({
    path: '/jobs/logs',
    query: { jobId: row.id, jobCode: row.jobCode }
  })
}

function formatTime(val?: string | null) {
  if (!val) return '-'
  return val.replace('T', ' ').slice(0, 19)
}

onMounted(() => {
  loadExecutors()
})
</script>

<template>
  <CudxPage title="定时任务列表" subtitle="统一管理平台分布式定时任务，支持 Cron/固定频率/一次性调度、动态执行器路由与失败告警">
    <template #actions>
      <AuthPermission perm="job:info:create">
        <el-button type="primary" :icon="Plus" @click="formDrawerRef?.openCreate()">新增任务</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="loadJobs"
      :query="query"
      row-key="id"
      error-message="加载定时任务列表失败"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.keyword"
          placeholder="任务名称 / 编码 / 处理器"
          clearable
          style="width: 220px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-select v-model="query.jobGroup" placeholder="任务分组" clearable style="width: 130px" @change="search">
          <el-option label="平台 (platform)" value="platform" />
          <el-option label="AI (ai)" value="ai" />
          <el-option label="业务 (biz)" value="biz" />
        </el-select>
        <el-select
          v-model="query.serviceName"
          placeholder="目标服务"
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
        <el-select v-model="query.status" placeholder="运行状态" clearable style="width: 120px" @change="search">
          <el-option label="运行中" :value="1" />
          <el-option label="已暂停" :value="0" />
        </el-select>
      </template>

      <el-table-column prop="jobName" label="任务名称" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="job-name-cell">
            <span class="job-title">{{ row.jobName }}</span>
            <span class="job-code">{{ row.jobCode }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column prop="jobGroup" label="分组" width="95" align="center">
        <template #default="{ row }">
          <el-tag size="small" effect="plain">{{ row.jobGroup }}</el-tag>
        </template>
      </el-table-column>

      <el-table-column label="执行目标" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="target-cell">
            <el-tag size="small" :type="row.executorType === 'HTTP' ? 'warning' : 'primary'" effect="light">
              {{ row.executorType }}
            </el-tag>
            <span class="target-text">
              {{ row.executorType === 'BEAN' ? `${row.serviceName || '-'} / ${row.handlerName}` : row.handlerName }}
            </span>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="调度规则" min-width="175" show-overflow-tooltip>
        <template #default="{ row }">
          <el-tag size="small" type="info" effect="plain" style="margin-right: 6px">{{ row.scheduleType }}</el-tag>
          <code>{{ row.scheduleConf }}</code>
        </template>
      </el-table-column>

      <el-table-column prop="status" label="状态" width="90" align="center">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
            {{ row.status === 1 ? '运行中' : '已暂停' }}
          </el-tag>
        </template>
      </el-table-column>

      <el-table-column label="下次触发时间" width="165">
        <template #default="{ row }">
          {{ row.status === 1 ? formatTime(row.nextTriggerTime) : '-' }}
        </template>
      </el-table-column>

      <el-table-column label="上次触发时间" width="165">
        <template #default="{ row }">
          {{ formatTime(row.lastTriggerTime) }}
        </template>
      </el-table-column>

      <el-table-column label="操作" width="260" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="job:info:trigger">
            <el-button link type="primary" :icon="CaretRight" @click="triggerDialogRef?.open(row)">执行</el-button>
          </AuthPermission>
          <AuthPermission perm="job:info:toggle">
            <el-button
              link
              :type="row.status === 1 ? 'warning' : 'success'"
              :icon="row.status === 1 ? VideoPause : VideoPlay"
              @click="onToggleStatus(row)"
            >
              {{ row.status === 1 ? '暂停' : '启动' }}
            </el-button>
          </AuthPermission>
          <el-button link type="info" :icon="Document" @click="jumpToLogs(row)">日志</el-button>
          <AuthPermission perm="job:info:update">
            <el-button link type="primary" :icon="Edit" @click="formDrawerRef?.openEdit(row)">编辑</el-button>
          </AuthPermission>
          <AuthPermission perm="job:info:delete">
            <el-button link type="danger" :icon="Delete" @click="onDelete(row)">删除</el-button>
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
