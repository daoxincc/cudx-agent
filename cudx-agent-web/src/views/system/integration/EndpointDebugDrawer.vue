<script setup lang="ts">
import { ref, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import { VideoPlay } from '@element-plus/icons-vue'
import {
  integrationApi,
  type IntegrationEndpoint,
  type IntegrationInvokeResponse
} from '../../../api/integration'
import { showApiError } from '../../../utils/http'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import BizDictTag from '../../../components/BizDictTag.vue'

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
    ElMessage.warning('业务参数 JSON 格式不正确')
    return
  }
  try {
    parsedHeaders = headersJson.value.trim() ? JSON.parse(headersJson.value) : {}
  } catch {
    ElMessage.warning('附加请求头 JSON 格式不正确')
    return
  }

  running.value = true
  try {
    result.value = await integrationApi.debugEndpoint(endpoint.value.id, {
      params: parsedParams,
      extraHeaders: parsedHeaders
    })
  } catch (err: unknown) {
    showApiError(err, '在线调试失败')
  } finally {
    running.value = false
  }
}

function formatJsonPreview(val: unknown): string {
  if (val === undefined || val === null) return '（空）'
  if (typeof val === 'string') {
    try {
      return JSON.stringify(JSON.parse(val), null, 2)
    } catch {
      return val
    }
  }
  return JSON.stringify(val, null, 2)
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="`在线调试：${endpoint?.endpointName || ''}`"
    size="720px"
  >
    <div v-if="endpoint" class="debug-panel">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="接口编码">{{ endpoint.endpointCode }}</el-descriptions-item>
        <el-descriptions-item label="通信协议">
          <BizDictTag code="integration_protocol" :value="endpoint.protocol" />
        </el-descriptions-item>
        <el-descriptions-item label="方法 / 路径" :span="2">
          {{ endpoint.httpMethod }} {{ endpoint.path || '/' }}
        </el-descriptions-item>
      </el-descriptions>

      <div class="debug-block">
        <div class="debug-title">调试业务参数（JSON，用于替换模板中的 &#123;&#123;变量&#125;&#125;）</div>
        <el-input v-model="paramsJson" type="textarea" :rows="5" />
      </div>

      <div class="debug-block">
        <div class="debug-title">附加请求头（选填 JSON）</div>
        <el-input v-model="headersJson" type="textarea" :rows="2" />
      </div>

      <div>
        <el-button type="primary" :icon="VideoPlay" :loading="running" @click="runDebug">
          发起真实调用
        </el-button>
      </div>

      <template v-if="result">
        <el-alert
          :type="result.success ? 'success' : 'error'"
          :closable="false"
          show-icon
          :title="
            result.success
              ? `调用成功（HTTP ${result.statusCode} · 耗时 ${result.durationMs}ms）`
              : `调用失败（HTTP ${result.statusCode} · 耗时 ${result.durationMs}ms）：${result.errorMessage}`
          "
        />

        <div class="debug-block">
          <div class="debug-title">提取后的结构化结果</div>
          <pre class="code-box">{{ formatJsonPreview(result.extractedData) }}</pre>
        </div>

        <div class="debug-block">
          <div class="debug-title">原始响应报文</div>
          <pre class="code-box">{{ formatJsonPreview(result.rawBody) }}</pre>
        </div>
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
  color: #1e293b;
}

.code-box {
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  font-size: 12px;
  line-height: 1.5;
  color: #334155;
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 240px;
  overflow: auto;
}
</style>
