<script setup lang="ts">
import { ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { VideoPlay } from '@element-plus/icons-vue'
import {
  integrationApi,
  type IntegrationEndpoint,
  type IntegrationInvokeResponse
} from '@/api/integration'
import { showApiError } from '@/utils/http'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'

const { t } = useI18n()
const VAR_PLACEHOLDER = '{{var}}'
const visible = shallowRef(false)
const running = shallowRef(false)
const endpoint = ref<IntegrationEndpoint | null>(null)
const paramsJson = shallowRef('{\n  "bizKey": "ORDER-20260001"\n}')
const headersJson = shallowRef('{}')
const result = ref<IntegrationInvokeResponse | null>(null)

function open(ep: IntegrationEndpoint) {
  endpoint.value = ep
  result.value = null
  visible.value = true
}

async function runDebug() {
  if (!endpoint.value) return
  let parsedParams: Record<string, unknown>
  let parsedHeaders: Record<string, string>
  try {
    parsedParams = paramsJson.value.trim() ? JSON.parse(paramsJson.value) : {}
  } catch {
    // 业务参数 JSON 格式不正确
    ElMessage.warning(t('system.integration.invalidParamsJson'))
    return
  }
  try {
    parsedHeaders = headersJson.value.trim() ? JSON.parse(headersJson.value) : {}
  } catch {
    // 附加请求头 JSON 格式不正确
    ElMessage.warning(t('system.integration.invalidHeadersJson'))
    return
  }

  running.value = true
  try {
    result.value = await integrationApi.debugEndpoint(endpoint.value.id, {
      params: parsedParams,
      extraHeaders: parsedHeaders
    })
  } catch (err: unknown) {
    // 在线调试失败
    showApiError(err, t('system.integration.debugFailed'))
  } finally {
    running.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 在线调试：{name} -->
  <CudxDrawer
    v-model="visible"
    :title="t('system.integration.debugTitle', { name: endpoint?.endpointName || '' })"
    size="820px"
  >
    <div v-if="endpoint" class="debug-panel">
      <el-descriptions :column="2" border size="small">
        <!-- 接口编码 -->
        <el-descriptions-item :label="t('system.integration.endpointCode')">{{ endpoint.endpointCode }}</el-descriptions-item>
        <!-- 通信协议 -->
        <el-descriptions-item :label="t('system.integration.protocol')">
          <BizDictTag code="integration_protocol" :value="endpoint.protocol" />
        </el-descriptions-item>
        <!-- 方法 / 路径 -->
        <el-descriptions-item :label="t('system.integration.methodPath')" :span="2">
          {{ endpoint.httpMethod }} {{ endpoint.path || '/' }}
        </el-descriptions-item>
      </el-descriptions>

      <div class="debug-block">
        <!-- 调试业务参数（JSON，用于替换模板中的 {variable}） -->
        <div class="debug-title">{{ t('system.integration.debugParamsTitle', { variable: VAR_PLACEHOLDER }) }}</div>
        <el-input v-model="paramsJson" type="textarea" :rows="5" />
      </div>

      <div class="debug-block">
        <!-- 附加请求头（选填 JSON） -->
        <div class="debug-title">{{ t('system.integration.debugHeadersTitle') }}</div>
        <el-input v-model="headersJson" type="textarea" :rows="2" />
      </div>

      <div>
        <el-button type="primary" :icon="VideoPlay" :loading="running" @click="runDebug">
          <!-- 发起真实调用 -->
          {{ t('system.integration.runDebug') }}
        </el-button>
      </div>

      <template v-if="result">
        <!-- 调用成功（HTTP {statusCode} · 耗时 {durationMs}ms） / 调用失败（HTTP {statusCode} · 耗时 {durationMs}ms）：{error} -->
        <el-alert
          :type="result.success ? 'success' : 'error'"
          :closable="false"
          show-icon
          :title="
            result.success
              ? t('system.integration.debugSuccessSummary', { statusCode: result.statusCode, durationMs: result.durationMs })
              : t('system.integration.debugFailureSummary', { statusCode: result.statusCode, durationMs: result.durationMs, error: result.errorMessage || '' })
          "
        />

        <!-- 提取后的结构化结果 -->
        <CudxCodeBlock
          :title="t('system.integration.extractedDataTitle')"
          :content="result.extractedData"
          format-json
          max-height="240px"
        />

        <!-- 原始响应报文 -->
        <CudxCodeBlock
          :title="t('system.integration.rawResponseTitle')"
          :content="result.rawBody"
          format-json
          max-height="240px"
        />
      </template>
    </div>
  </CudxDrawer>
</template>

<style scoped>
.debug-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.debug-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.debug-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.code-box {
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  font-size: 12px;
  line-height: 1.5;
  color: var(--cudx-text-regular);
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 240px;
  overflow: auto;
}
</style>
