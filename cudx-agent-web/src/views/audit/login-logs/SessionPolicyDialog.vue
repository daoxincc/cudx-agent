<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import BizDictRadio from '@/components/BizDictRadio.vue'
import CudxDialog from '@/components/CudxDialog.vue'
import { fetchSessionPolicy, updateSessionPolicy } from '@/api/audit'
import { showApiError } from '@/utils/http'

const { t } = useI18n()
const visible = ref(false)
const loading = ref(false)
const saving = ref(false)

const form = reactive<{
  accessTokenTtlSeconds: number
  refreshTokenTtlSeconds: number
  loginCaptchaMode: 'ALWAYS' | 'ADAPTIVE' | 'DISABLED'
  loginCaptchaFailThreshold: number
}>({
  accessTokenTtlSeconds: 7200,
  refreshTokenTtlSeconds: 43200,
  loginCaptchaMode: 'ALWAYS',
  loginCaptchaFailThreshold: 3
})

async function open() {
  visible.value = true
  loading.value = true
  try {
    const data = await fetchSessionPolicy()
    form.accessTokenTtlSeconds = data.accessTokenTtlSeconds
    form.refreshTokenTtlSeconds = data.refreshTokenTtlSeconds
    form.loginCaptchaMode = data.loginCaptchaMode || 'ALWAYS'
    form.loginCaptchaFailThreshold = data.loginCaptchaFailThreshold || 3
  } catch (err: unknown) {
    // 加载会话有效期策略失败
    showApiError(err, t('ops.audit.sessionPolicy.loadFailed'))
  } finally {
    loading.value = false
  }
}

async function handleSave() {
  saving.value = true
  try {
    await updateSessionPolicy({ ...form })
    // 会话令牌有效期策略已保存（新签发与刷新令牌即时生效）
    ElMessage.success(t('ops.audit.sessionPolicy.saveSuccess'))
    visible.value = false
  } catch (err: unknown) {
    // 保存会话有效期策略失败
    showApiError(err, t('ops.audit.sessionPolicy.saveFailed'))
  } finally {
    saving.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 登录会话与令牌有效期配置 -->
  <CudxDialog v-model="visible" :title="t('ops.audit.sessionPolicy.dialogTitle')" width="520px">
    <el-form v-loading="loading" :model="form" label-width="176px">
      <!-- 访问令牌有效期（秒） -->
      <el-form-item :label="t('ops.audit.sessionPolicy.accessTokenTtlSeconds')">
        <el-input-number
          v-model="form.accessTokenTtlSeconds"
          :min="300"
          :max="86400"
          :step="600"
          controls-position="right"
          style="width: 100%"
        />
        <!-- 范围 300~86400 秒（默认 7200 秒即 2 小时） -->
        <div class="policy-tip">{{ t('ops.audit.sessionPolicy.accessTokenTtlTip') }}</div>
      </el-form-item>
      <!-- 刷新令牌 / 会话有效期（秒） -->
      <el-form-item :label="t('ops.audit.sessionPolicy.refreshTokenTtlSeconds')">
        <el-input-number
          v-model="form.refreshTokenTtlSeconds"
          :min="3600"
          :max="2592000"
          :step="3600"
          controls-position="right"
          style="width: 100%"
        />
        <!-- 范围 3600~2592000 秒（默认 43200 秒即 12 小时，且不小于访问令牌有效期） -->
        <div class="policy-tip">{{ t('ops.audit.sessionPolicy.refreshTokenTtlTip') }}</div>
      </el-form-item>
      <el-divider />
      <!-- 登录人机验证策略 -->
      <el-form-item :label="t('ops.audit.sessionPolicy.loginCaptchaMode')">
        <BizDictRadio
          v-model="form.loginCaptchaMode"
          code="auth_captcha_mode"
          option-type="button"
        />
        <!-- 支持实时切换：每次登录必验、连续失败超限后自动触发或关闭 -->
        <div class="policy-tip">{{ t('ops.audit.sessionPolicy.loginCaptchaModeTip') }}</div>
      </el-form-item>
      <!-- 连续失败触发阈值（次） -->
      <el-form-item
        v-if="form.loginCaptchaMode === 'ADAPTIVE'"
        :label="t('ops.audit.sessionPolicy.loginCaptchaFailThreshold')"
      >
        <el-input-number
          v-model="form.loginCaptchaFailThreshold"
          :min="1"
          :max="20"
          :step="1"
          controls-position="right"
          style="width: 100%"
        />
        <!-- 同账号或来源 IP 在 15 分钟内连续失败达到该次数后自动弹出人机验证（1~20 次） -->
        <div class="policy-tip">{{ t('ops.audit.sessionPolicy.loginCaptchaFailThresholdTip') }}</div>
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
