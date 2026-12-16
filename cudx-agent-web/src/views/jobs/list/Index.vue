<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  CaretRight,
  Clock,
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
import CudxDrawer from '../../../components/CudxDrawer.vue'
import CudxDialog from '../../../components/CudxDialog.vue'
import AuthPermission from '../../../components/AuthPermission.vue'
import BizUserSelector from '../../../components/BizUserSelector.vue'
import {
  jobApi,
  type ExecutorServiceItem,
  type JobInfoItem,
  type JobInfoSavePayload
} from '../../../api/job'
import { showApiError } from '../../../utils/http'

defineOptions({ name: 'JobListView' })

const router = useRouter()
const tableRef = ref<InstanceType<typeof CudxTable> | null>(null)
const formRef = ref<FormInstance | null>(null)

const executors = ref<ExecutorServiceItem[]>([])
const loadingExecutors = ref(false)
const drawerVisible = ref(false)
const isEdit = ref(false)
const editingId = ref('')
const submitting = ref(false)

const previewLoading = ref(false)
const previewTimes = ref<string[]>([])

const triggerDialogVisible = ref(false)
const triggerTarget = ref<JobInfoItem | null>(null)
const triggerParam = ref('')
const triggering = ref(false)

const query = reactive({
  keyword: '',
  jobGroup: '',
  serviceName: '',
  status: '' as number | ''
})

function createDefaultForm(): JobInfoSavePayload {
  return {
    jobCode: '',
    jobName: '',
    jobGroup: 'platform',
    executorType: 'BEAN',
    serviceName: '',
    handlerName: '',
    jobParam: '',
    scheduleType: 'CRON',
    scheduleConf: '0 0/5 * * * ?',
    routeStrategy: 'ROUND_ROBIN',
    blockStrategy: 'DISCARD_LATER',
    misfireStrategy: 'IGNORE',
    timeoutSeconds: 60,
    retryCount: 0,
    alarmUserIds: '',
    status: 0,
    remark: ''
  }
}

const form = reactive<JobInfoSavePayload>(createDefaultForm())

const alarmUserIdList = computed<string[]>({
  get() {
    if (!form.alarmUserIds) return []
    return form.alarmUserIds
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean)
  },
  set(val) {
    form.alarmUserIds = Array.isArray(val) ? val.join(',') : ''
  }
})

const currentServiceHandlers = computed(() => {
  if (!form.serviceName) return []
  const found = executors.value.find((e) => e.serviceName === form.serviceName)
  return found?.handlers ?? []
})

const rules: FormRules = {
  jobCode: [{ required: true, message: '请输入任务编码', trigger: 'blur' }],
  jobName: [{ required: true, message: '请输入任务名称', trigger: 'blur' }],
  handlerName: [{ required: true, message: '请输入处理器名称或目标 URL', trigger: 'blur' }],
  scheduleConf: [{ required: true, message: '请输入调度配置', trigger: 'blur' }]
}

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

function openCreate() {
  isEdit.value = false
  editingId.value = ''
  Object.assign(form, createDefaultForm())
  previewTimes.value = []
  drawerVisible.value = true
  loadExecutors()
}

function openEdit(row: JobInfoItem) {
  isEdit.value = true
  editingId.value = row.id
  Object.assign(form, {
    jobCode: row.jobCode,
    jobName: row.jobName,
    jobGroup: row.jobGroup || 'platform',
    executorType: row.executorType || 'BEAN',
    serviceName: row.serviceName || '',
    handlerName: row.handlerName,
    jobParam: row.jobParam || '',
    scheduleType: row.scheduleType || 'CRON',
    scheduleConf: row.scheduleConf,
    routeStrategy: row.routeStrategy || 'ROUND_ROBIN',
    blockStrategy: row.blockStrategy || 'DISCARD_LATER',
    misfireStrategy: row.misfireStrategy || 'IGNORE',
    timeoutSeconds: row.timeoutSeconds ?? 60,
    retryCount: row.retryCount ?? 0,
    alarmUserIds: row.alarmUserIds || '',
    status: row.status ?? 0,
    remark: row.remark || ''
  })
  previewTimes.value = []
  drawerVisible.value = true
  loadExecutors()
}

async function onSubmit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  if (form.executorType === 'BEAN' && !form.serviceName) {
    ElMessage.warning('BEAN 模式下请选择或输入目标微服务名')
    return
  }

  submitting.value = true
  try {
    if (isEdit.value) {
      await jobApi.updateJob(editingId.value, { ...form })
      ElMessage.success('任务更新成功')
    } else {
      await jobApi.createJob({ ...form })
      ElMessage.success('任务创建成功')
    }
    drawerVisible.value = false
    tableRef.value?.reload()
  } catch (e: any) {
    showApiError(e, isEdit.value ? '更新任务失败' : '创建任务失败')
  } finally {
    submitting.value = false
  }
}

async function onPreviewNextTimes() {
  if (!form.scheduleConf?.trim()) {
    ElMessage.warning('请先填写调度配置')
    return
  }
  previewLoading.value = true
  try {
    previewTimes.value = await jobApi.previewNextTimes(form.scheduleType, form.scheduleConf.trim(), 5)
  } catch (e: any) {
    previewTimes.value = []
    showApiError(e, '调度表达式校验失败')
  } finally {
    previewLoading.value = false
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

function openTrigger(row: JobInfoItem) {
  triggerTarget.value = row
  triggerParam.value = row.jobParam || ''
  triggerDialogVisible.value = true
}

async function confirmTrigger() {
  if (!triggerTarget.value) return
  triggering.value = true
  try {
    const logId = await jobApi.triggerJob(triggerTarget.value.id, triggerParam.value)
    ElMessage.success(`已触发执行（日志 ID: ${String(logId).slice(0, 8)}...）`)
    triggerDialogVisible.value = false
    tableRef.value?.reload()
  } catch (e: any) {
    showApiError(e, '手动触发失败')
  } finally {
    triggering.value = false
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
    tableRef.value?.reload()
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

function schedulePlaceholder() {
  if (form.scheduleType === 'FIX_RATE') return '固定间隔秒数，例如：60'
  if (form.scheduleType === 'ONCE') return 'ISO-8601 时间，例如：2026-12-31T23:59:00+08:00'
  return 'Spring 6 位 Cron，例如：0 30 2 * * ?'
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
  <CudxPage title="定时任务列表" subtitle="统一管理平台分布式定时任务，支持 Cron/固定频率/一次性调度、Nacos 执行器路由与失败告警">
    <template #actions>
      <AuthPermission perm="job:info:create">
        <el-button type="primary" :icon="Plus" @click="openCreate">新增任务</el-button>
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
          placeholder="目标微服务"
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
            <el-button link type="primary" :icon="CaretRight" @click="openTrigger(row)">执行</el-button>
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
            <el-button link type="primary" :icon="Edit" @click="openEdit(row)">编辑</el-button>
          </AuthPermission>
          <AuthPermission perm="job:info:delete">
            <el-button link type="danger" :icon="Delete" @click="onDelete(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <CudxDrawer
      v-model="drawerVisible"
      :title="isEdit ? '编辑定时任务' : '新增定时任务'"
      size="620px"
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-width="110px">
        <el-form-item label="任务编码" prop="jobCode">
          <el-input v-model="form.jobCode" :disabled="isEdit" placeholder="全局唯一标识，例如 audit_cold_hot_archive" />
        </el-form-item>
        <el-form-item label="任务名称" prop="jobName">
          <el-input v-model="form.jobName" placeholder="任务中文描述名称" />
        </el-form-item>
        <el-form-item label="任务分组" prop="jobGroup">
          <el-select v-model="form.jobGroup" style="width: 100%">
            <el-option label="平台 (platform)" value="platform" />
            <el-option label="AI (ai)" value="ai" />
            <el-option label="业务 (biz)" value="biz" />
          </el-select>
        </el-form-item>
        <el-form-item label="执行模式" prop="executorType">
          <el-radio-group v-model="form.executorType">
            <el-radio-button value="BEAN">BEAN（微服务 @CudxJob）</el-radio-button>
            <el-radio-button value="HTTP">HTTP Webhook</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.executorType === 'BEAN'" label="目标微服务" prop="serviceName">
          <el-select
            v-model="form.serviceName"
            filterable
            allow-create
            default-first-option
            :loading="loadingExecutors"
            placeholder="选择 Nacos 在线服务或手动输入"
            style="width: 100%"
          >
            <el-option
              v-for="svc in executors"
              :key="svc.serviceName"
              :label="`${svc.serviceName}（在线实例: ${svc.instanceCount}，处理器: ${svc.handlers.length}）`"
              :value="svc.serviceName"
            />
          </el-select>
        </el-form-item>
        <el-form-item :label="form.executorType === 'BEAN' ? '处理器名称' : '目标 URL'" prop="handlerName">
          <el-select
            v-if="form.executorType === 'BEAN' && currentServiceHandlers.length > 0"
            v-model="form.handlerName"
            filterable
            allow-create
            default-first-option
            placeholder="选择 @CudxJob 处理器名称"
            style="width: 100%"
          >
            <el-option
              v-for="h in currentServiceHandlers"
              :key="h.handlerName"
              :label="h.description ? `${h.handlerName} - ${h.description}` : h.handlerName"
              :value="h.handlerName"
            />
          </el-select>
          <el-input
            v-else
            v-model="form.handlerName"
            :placeholder="form.executorType === 'BEAN' ? '输入 @CudxJob 注解值' : '输入 http(s)://... 目标地址'"
          />
        </el-form-item>
        <el-form-item label="执行参数" prop="jobParam">
          <el-input
            v-model="form.jobParam"
            type="textarea"
            :rows="2"
            placeholder='可选 JSON 参数，例如 {"retentionDays": 30}'
          />
        </el-form-item>
        <el-form-item label="调度类型" prop="scheduleType">
          <el-radio-group v-model="form.scheduleType">
            <el-radio-button value="CRON">CRON 表达式</el-radio-button>
            <el-radio-button value="FIX_RATE">固定频率（秒）</el-radio-button>
            <el-radio-button value="ONCE">一次性</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="调度配置" prop="scheduleConf">
          <div class="schedule-row">
            <el-input v-model="form.scheduleConf" :placeholder="schedulePlaceholder()" />
            <el-button :icon="Clock" :loading="previewLoading" @click="onPreviewNextTimes">预览</el-button>
          </div>
          <div v-if="previewTimes.length > 0" class="preview-box">
            <div class="preview-title">未来 5 次触发时间：</div>
            <div v-for="(t, idx) in previewTimes" :key="idx" class="preview-item">
              {{ idx + 1 }}. {{ formatTime(t) }}
            </div>
          </div>
        </el-form-item>
        <el-form-item v-if="form.executorType === 'BEAN'" label="路由策略" prop="routeStrategy">
          <el-select v-model="form.routeStrategy" style="width: 100%">
            <el-option label="轮询 (ROUND_ROBIN)" value="ROUND_ROBIN" />
            <el-option label="随机 (RANDOM)" value="RANDOM" />
            <el-option label="第一个 (FIRST)" value="FIRST" />
            <el-option label="故障转移 (FAILOVER)" value="FAILOVER" />
            <el-option label="分片广播 (SHARDING_BROADCAST)" value="SHARDING_BROADCAST" />
          </el-select>
        </el-form-item>
        <el-form-item label="阻塞策略" prop="blockStrategy">
          <el-select v-model="form.blockStrategy" style="width: 100%">
            <el-option label="丢弃后续调度 (DISCARD_LATER)" value="DISCARD_LATER" />
            <el-option label="单机串行 (SERIAL)" value="SERIAL" />
            <el-option label="覆盖之前调度 (COVER_EARLY)" value="COVER_EARLY" />
          </el-select>
        </el-form-item>
        <el-form-item label="过期策略" prop="misfireStrategy">
          <el-select v-model="form.misfireStrategy" style="width: 100%">
            <el-option label="忽略 (IGNORE)" value="IGNORE" />
            <el-option label="立即补发一次 (FIRE_ONCE_NOW)" value="FIRE_ONCE_NOW" />
          </el-select>
        </el-form-item>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="超时时间(秒)" prop="timeoutSeconds">
              <el-input-number v-model="form.timeoutSeconds" :min="5" :max="86400" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="失败重试次数" prop="retryCount">
              <el-input-number v-model="form.retryCount" :min="0" :max="10" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="告警接收人">
          <BizUserSelector
            v-model="alarmUserIdList"
            multiple
            placeholder="任务失败或超时时发送站内信告警"
          />
        </el-form-item>
        <el-form-item label="初始状态">
          <el-switch
            v-model="form.status"
            :active-value="1"
            :inactive-value="0"
            active-text="运行中"
            inactive-text="暂停"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" placeholder="任务用途说明" />
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="onSubmit">保存</el-button>
      </template>
    </CudxDrawer>

    <CudxDialog v-model="triggerDialogVisible" title="手动触发执行" width="480px">
      <div style="margin-bottom: 12px; color: var(--el-text-color-secondary)">
        目标任务：<strong>{{ triggerTarget?.jobName }}</strong>（{{ triggerTarget?.jobCode }}）
      </div>
      <el-input
        v-model="triggerParam"
        type="textarea"
        :rows="4"
        placeholder="可选：临时覆盖本次执行参数（留空则使用任务默认参数）"
      />
      <template #footer>
        <el-button @click="triggerDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="triggering" @click="confirmTrigger">立即执行</el-button>
      </template>
    </CudxDialog>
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

.schedule-row {
  display: flex;
  gap: 8px;
  width: 100%;
}

.preview-box {
  margin-top: 8px;
  padding: 8px 12px;
  border-radius: 6px;
  background: var(--el-fill-color-light);
  width: 100%;
  font-size: 12px;
  line-height: 1.7;
}

.preview-title {
  font-weight: 500;
  margin-bottom: 2px;
}

.preview-item {
  font-family: monospace;
  color: var(--el-text-color-regular);
}
</style>
