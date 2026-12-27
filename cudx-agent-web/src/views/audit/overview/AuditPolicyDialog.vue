<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import CudxDialog from '@/components/CudxDialog.vue'
import { fetchAuditPolicy, updateAuditPolicy } from '@/api/audit'
import { showApiError } from '@/utils/http'

const emit = defineEmits<{
  (e: 'saved'): void
}>()

const { t } = useI18n()
const visible = ref(false)
const loading = ref(false)
const saving = ref(false)

const form = reactive({
  sessionTokenSpikeThreshold: 50000,
  toolFailureWindowMinutes: 10,
  toolFailureThreshold: 5,
  guardrailWindowMinutes: 10,
  guardrailThreshold: 3,
  loginFailureWindowMinutes: 5,
  loginFailureThreshold: 5,
  hotRetentionDays: 90
})

async function open() {
  visible.value = true
  loading.value = true
  try {
    const data = await fetchAuditPolicy()
    form.sessionTokenSpikeThreshold = data.sessionTokenSpikeThreshold
    form.toolFailureWindowMinutes = data.toolFailureWindowMinutes
    form.toolFailureThreshold = data.toolFailureThreshold
    form.guardrailWindowMinutes = data.guardrailWindowMinutes
    form.guardrailThreshold = data.guardrailThreshold
    form.loginFailureWindowMinutes = data.loginFailureWindowMinutes
    form.loginFailureThreshold = data.loginFailureThreshold
    form.hotRetentionDays = data.hotRetentionDays
  } catch (err: unknown) {
    // 加载审计治理策略失败
    showApiError(err, t('ops.audit.policy.loadFailed'))
  } finally {
    loading.value = false
  }
}

async function handleSave() {
  saving.value = true
  try {
    await updateAuditPolicy({ ...form })
    // 审计治理策略已保存并生效
    ElMessage.success(t('ops.audit.policy.saveSuccess'))
    visible.value = false
    emit('saved')
  } catch (err: unknown) {
    // 保存审计治理策略失败
    showApiError(err, t('ops.audit.policy.saveFailed'))
  } finally {
    saving.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 审计告警规则与热数据保留策略 -->
  <CudxDialog v-model="visible" :title="t('ops.audit.policy.dialogTitle')" width="640px">
    <el-form v-loading="loading" :model="form" label-width="148px">
      <!-- 会话 Token 突增告警 -->
      <el-divider content-position="left">{{ t('ops.audit.policy.sectionToken') }}</el-divider>
      <!-- 单会话 Token 阈值 -->
      <el-form-item :label="t('ops.audit.policy.sessionTokenSpikeThreshold')">
        <el-input-number
          v-model="form.sessionTokenSpikeThreshold"
          :min="1000"
          :max="10000000"
          :step="5000"
          controls-position="right"
          style="width: 100%"
        />
      </el-form-item>

      <!-- 工具连续失败告警 -->
      <el-divider content-position="left">{{ t('ops.audit.policy.sectionToolFailure') }}</el-divider>
      <el-row :gutter="16">
        <el-col :span="12">
          <!-- 统计窗口（分钟） -->
          <el-form-item :label="t('ops.audit.policy.toolFailureWindowMinutes')">
            <el-input-number
              v-model="form.toolFailureWindowMinutes"
              :min="1"
              :max="1440"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 触发次数阈值 -->
          <el-form-item :label="t('ops.audit.policy.toolFailureThreshold')">
            <el-input-number
              v-model="form.toolFailureThreshold"
              :min="1"
              :max="1000"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
      </el-row>

      <!-- 安全护栏拦截告警 -->
      <el-divider content-position="left">{{ t('ops.audit.policy.sectionGuardrail') }}</el-divider>
      <el-row :gutter="16">
        <el-col :span="12">
          <!-- 统计窗口（分钟） -->
          <el-form-item :label="t('ops.audit.policy.guardrailWindowMinutes')">
            <el-input-number
              v-model="form.guardrailWindowMinutes"
              :min="1"
              :max="1440"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 触发次数阈值 -->
          <el-form-item :label="t('ops.audit.policy.guardrailThreshold')">
            <el-input-number
              v-model="form.guardrailThreshold"
              :min="1"
              :max="1000"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
      </el-row>

      <!-- 登录防暴力破解告警 -->
      <el-divider content-position="left">{{ t('ops.audit.policy.sectionLoginFailure') }}</el-divider>
      <el-row :gutter="16">
        <el-col :span="12">
          <!-- 统计窗口（分钟） -->
          <el-form-item :label="t('ops.audit.policy.loginFailureWindowMinutes')">
            <el-input-number
              v-model="form.loginFailureWindowMinutes"
              :min="1"
              :max="1440"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 触发次数阈值 -->
          <el-form-item :label="t('ops.audit.policy.loginFailureThreshold')">
            <el-input-number
              v-model="form.loginFailureThreshold"
              :min="1"
              :max="1000"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </el-col>
      </el-row>

      <!-- 冷热分离归档保留期 -->
      <el-divider content-position="left">{{ t('ops.audit.policy.sectionRetention') }}</el-divider>
      <!-- 热数据保留天数 -->
      <el-form-item :label="t('ops.audit.policy.hotRetentionDays')">
        <el-input-number
          v-model="form.hotRetentionDays"
          :min="7"
          :max="3650"
          :step="30"
          controls-position="right"
          style="width: 100%"
        />
        <!-- 超过保留天数的审计记录将在冷热归档时转存为只读冷归档（7~3650 天） -->
        <div class="policy-tip">{{ t('ops.audit.policy.hotRetentionTip') }}</div>
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 保存 -->
      <el-button type="primary" :loading="saving" @click="handleSave">{{ t('common.save') }}</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.policy-tip {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--el-text-color-secondary);
}
</style>
