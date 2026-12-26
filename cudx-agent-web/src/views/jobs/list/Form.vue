<script setup lang="ts">
import { formatDateTime } from '@/utils/date'
import { computed, nextTick, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Clock } from '@element-plus/icons-vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizUserSelector from '@/components/BizUserSelector.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'
import {
  jobApi,
  type ExecutorServiceItem,
  type JobInfoItem,
  type JobInfoSavePayload
} from '@/api/job'
import { showApiError } from '@/utils/http'

const { t } = useI18n()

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

const rules = computed<FormRules>(() => ({
  jobCode: [{ required: true, message: t('ops.jobs.form.jobCodeRequired'), trigger: 'blur' }],
  jobName: [{ required: true, message: t('ops.jobs.form.jobNameRequired'), trigger: 'blur' }],
  handlerName: [{ required: true, message: t('ops.jobs.form.handlerNameRequired'), trigger: 'blur' }],
  scheduleConf: [{ required: true, message: t('ops.jobs.form.scheduleConfRequired'), trigger: 'blur' }]
}))

function schedulePlaceholder() {
  if (form.scheduleType === 'FIX_RATE') return t('ops.jobs.form.schedulePlaceholderFixRate')
  if (form.scheduleType === 'ONCE') return t('ops.jobs.form.schedulePlaceholderOnce')
  return t('ops.jobs.form.schedulePlaceholderCron')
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
    ElMessage.warning(t('ops.jobs.form.scheduleConfFillFirst'))
    return
  }
  previewLoading.value = true
  try {
    previewTimes.value = await jobApi.previewNextTimes(form.scheduleType, form.scheduleConf.trim(), 5)
  } catch (e: any) {
    previewTimes.value = []
    showApiError(e, t('ops.jobs.form.previewFailed'))
  } finally {
    previewLoading.value = false
  }
}

async function onSubmit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  if (form.executorType === 'BEAN' && !form.serviceName) {
    ElMessage.warning(t('ops.jobs.form.beanServiceRequired'))
    return
  }

  submitting.value = true
  try {
    if (isEdit.value) {
      await jobApi.updateJob(editingId.value, { ...form })
      ElMessage.success(t('ops.jobs.form.updateSuccess'))
    } else {
      await jobApi.createJob({ ...form })
      ElMessage.success(t('ops.jobs.form.createSuccess'))
    }
    visible.value = false
    emit('submitted')
  } catch (e: any) {
    showApiError(e, isEdit.value ? t('ops.jobs.form.updateFailed') : t('ops.jobs.form.createFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="isEdit ? t('ops.jobs.form.editTitle') : t('ops.jobs.form.createTitle')"
    size="680px"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="130px">
      <el-form-item :label="t('ops.jobs.form.jobCode')" prop="jobCode">
        <el-input v-model="form.jobCode" :disabled="isEdit" :placeholder="t('ops.jobs.form.jobCodePlaceholder')" />
      </el-form-item>
      <el-form-item :label="t('ops.jobs.form.jobName')" prop="jobName">
        <el-input v-model="form.jobName" :placeholder="t('ops.jobs.form.jobNamePlaceholder')" />
      </el-form-item>
      <el-form-item :label="t('ops.jobs.list.jobGroup')" prop="jobGroup">
        <BizDictSelect v-model="form.jobGroup" code="job_group" :clearable="false" />
      </el-form-item>
      <el-form-item :label="t('ops.jobs.form.executorType')" prop="executorType">
        <BizDictRadio v-model="form.executorType" code="job_executor_type" option-type="button" />
      </el-form-item>
      <el-form-item v-if="form.executorType === 'BEAN'" :label="t('ops.jobs.list.targetService')" prop="serviceName">
        <el-select
          v-model="form.serviceName"
          filterable
          allow-create
          default-first-option
          :loading="loadingExecutors"
          :placeholder="t('ops.jobs.form.serviceNamePlaceholder')"
          style="width: 100%"
        >
          <el-option
            v-for="svc in executors"
            :key="svc.serviceName"
            :label="t('ops.jobs.form.serviceOptionLabel', { name: svc.serviceName, instances: svc.instanceCount, handlers: svc.handlers.length })"
            :value="svc.serviceName"
          />
        </el-select>
      </el-form-item>
      <el-form-item :label="form.executorType === 'BEAN' ? t('ops.jobs.form.handlerName') : t('ops.jobs.form.targetUrl')" prop="handlerName">
        <el-select
          v-if="form.executorType === 'BEAN' && currentServiceHandlers.length > 0"
          v-model="form.handlerName"
          filterable
          allow-create
          default-first-option
          :placeholder="t('ops.jobs.form.handlerSelectPlaceholder')"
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
          :placeholder="form.executorType === 'BEAN' ? t('ops.jobs.form.handlerInputPlaceholder') : t('ops.jobs.form.targetUrlPlaceholder')"
        />
      </el-form-item>
      <el-form-item :label="t('ops.jobs.form.jobParam')" prop="jobParam">
        <el-input
          v-model="form.jobParam"
          type="textarea"
          :rows="2"
          :placeholder="t('ops.jobs.form.jobParamPlaceholder', { example: '{&quot;retentionDays&quot;: 30}' })"
        />
      </el-form-item>
      <el-form-item :label="t('ops.jobs.form.scheduleType')" prop="scheduleType">
        <BizDictRadio v-model="form.scheduleType" code="job_schedule_type" option-type="button" />
      </el-form-item>
      <el-form-item :label="t('ops.jobs.form.scheduleConf')" prop="scheduleConf">
        <div class="schedule-row">
          <el-input v-model="form.scheduleConf" :placeholder="schedulePlaceholder()" />
          <el-button :icon="Clock" :loading="previewLoading" @click="onPreviewNextTimes">{{ t('ops.jobs.form.previewBtn') }}</el-button>
        </div>
        <div v-if="previewTimes.length > 0" class="preview-box">
          <div class="preview-title">{{ t('ops.jobs.form.previewTitle') }}</div>
          <div v-for="(time, idx) in previewTimes" :key="idx" class="preview-item">
            {{ idx + 1 }}. {{ formatDateTime(time) }}
          </div>
        </div>
      </el-form-item>
      <el-form-item v-if="form.executorType === 'BEAN'" :label="t('ops.jobs.form.routeStrategy')" prop="routeStrategy">
        <BizDictSelect v-model="form.routeStrategy" code="job_route_strategy" :clearable="false" />
      </el-form-item>
      <el-form-item :label="t('ops.jobs.form.blockStrategy')" prop="blockStrategy">
        <BizDictSelect v-model="form.blockStrategy" code="job_block_strategy" :clearable="false" />
      </el-form-item>
      <el-form-item :label="t('ops.jobs.form.misfireStrategy')" prop="misfireStrategy">
        <BizDictSelect v-model="form.misfireStrategy" code="job_misfire_strategy" :clearable="false" />
      </el-form-item>
      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item :label="t('ops.jobs.form.timeoutSeconds')" prop="timeoutSeconds">
            <el-input-number v-model="form.timeoutSeconds" :min="5" :max="86400" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item :label="t('ops.jobs.form.retryCount')" prop="retryCount">
            <el-input-number v-model="form.retryCount" :min="0" :max="10" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-form-item :label="t('ops.jobs.form.alarmUsers')">
        <BizUserSelector
          v-model="alarmUserIdList"
          multiple
          :placeholder="t('ops.jobs.form.alarmUsersPlaceholder')"
        />
      </el-form-item>
      <el-form-item :label="t('ops.jobs.form.initialStatus')">
        <el-switch
          v-model="form.status"
          :active-value="1"
          :inactive-value="0"
          :active-text="t('ops.jobs.form.statusRunning')"
          :inactive-text="t('ops.jobs.form.statusPaused')"
        />
      </el-form-item>
      <el-form-item :label="t('common.remark')">
        <el-input v-model="form.remark" type="textarea" :rows="2" :placeholder="t('ops.jobs.form.remarkPlaceholder')" />
      </el-form-item>
    </el-form>

    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" @click="onSubmit">{{ t('common.save') }}</el-button>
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
