<script setup lang="ts">
import { computed, nextTick, reactive, ref } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Clock } from '@element-plus/icons-vue'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import BizUserSelector from '../../../components/BizUserSelector.vue'
import {
  jobApi,
  type ExecutorServiceItem,
  type JobInfoItem,
  type JobInfoSavePayload
} from '../../../api/job'
import { showApiError } from '../../../utils/http'

const props = defineProps<{
  executors: ExecutorServiceItem[]
  loadingExecutors: boolean
}>()

const emit = defineEmits<{
  (e: 'submitted'): void
  (e: 'refresh-executors'): void
}>()

const visible = ref(false)
const isEdit = ref(false)
const editingId = ref('')
const submitting = ref(false)
const formRef = ref<FormInstance | null>(null)
const previewLoading = ref(false)
const previewTimes = ref<string[]>([])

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
  const found = props.executors.find((e) => e.serviceName === form.serviceName)
  return found?.handlers ?? []
})

const rules: FormRules = {
  jobCode: [{ required: true, message: '请输入任务编码', trigger: 'blur' }],
  jobName: [{ required: true, message: '请输入任务名称', trigger: 'blur' }],
  handlerName: [{ required: true, message: '请输入处理器名称或目标 URL', trigger: 'blur' }],
  scheduleConf: [{ required: true, message: '请输入调度配置', trigger: 'blur' }]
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

function openCreate() {
  isEdit.value = false
  editingId.value = ''
  Object.assign(form, createDefaultForm())
  previewTimes.value = []
  visible.value = true
  emit('refresh-executors')
  void nextTick(() => formRef.value?.clearValidate())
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
  visible.value = true
  emit('refresh-executors')
  void nextTick(() => formRef.value?.clearValidate())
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

async function onSubmit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  if (form.executorType === 'BEAN' && !form.serviceName) {
    ElMessage.warning('BEAN 模式下请选择或输入目标执行服务')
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
    visible.value = false
    emit('submitted')
  } catch (e: any) {
    showApiError(e, isEdit.value ? '更新任务失败' : '创建任务失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDrawer
    v-model="visible"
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
          <el-radio-button value="BEAN">BEAN（服务处理器）</el-radio-button>
          <el-radio-button value="HTTP">HTTP Webhook</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="form.executorType === 'BEAN'" label="目标服务" prop="serviceName">
        <el-select
          v-model="form.serviceName"
          filterable
          allow-create
          default-first-option
          :loading="loadingExecutors"
          placeholder="选择在线执行服务或手动输入"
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
          placeholder="选择任务处理器名称"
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
          :placeholder="form.executorType === 'BEAN' ? '输入任务处理器名称' : '输入 http(s)://... 目标地址'"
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
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="onSubmit">保存</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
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
