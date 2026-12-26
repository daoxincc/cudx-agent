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
    ElMessage.warning(t('system.integration.invalidParamsJson'))
    return
  }
  try {
    parsedHeaders = headersJson.value.trim() ? JSON.parse(headersJson.value) : {}
  } catch {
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
    showApiError(err, t('system.integration.debugFailed'))
  } finally {
    running.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="t('system.integration.debugTitle', { name: endpoint?.endpointName || '' })"
    size="820px"
  >
    <div v-if="endpoint" class="debug-panel">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item :label="t('system.integration.endpointCode')">{{ endpoint.endpointCode }}</el-descriptions-item>
        <el-descriptions-item :label="t('system.integration.protocol')">
          <BizDictTag code="integration_protocol" :value="endpoint.protocol" />
        </el-descriptions-item>
        <el-descriptions-item :label="t('system.integration.methodPath')" :span="2">
          {{ endpoint.httpMethod }} {{ endpoint.path || '/' }}
        </el-descriptions-item>
      </el-descriptions>

      <div class="debug-block">
        <div class="debug-title">{{ t('system.integration.debugParamsTitle', { variable: VAR_PLACEHOLDER }) }}</div>
        <el-input v-model="paramsJson" type="textarea" :rows="5" />
      </div>

      <div class="debug-block">
        <div class="debug-title">{{ t('system.integration.debugHeadersTitle') }}</div>
        <el-input v-model="headersJson" type="textarea" :rows="2" />
      </div>

      <div>
        <el-button type="primary" :icon="VideoPlay" :loading="running" @click="runDebug">
          {{ t('system.integration.runDebug') }}
        </el-button>
      </div>

      <template v-if="result">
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

        <CudxCodeBlock
          :title="t('system.integration.extractedDataTitle')"
          :content="result.extractedData"
          format-json
          max-height="240px"
        />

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
