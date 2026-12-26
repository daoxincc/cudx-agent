<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { Download, DocumentCopy, MagicStick } from '@element-plus/icons-vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import CudxDialog from '@/components/CudxDialog.vue'
import CudxSplitLayout from '@/components/CudxSplitLayout.vue'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import { useClipboard } from '@/composables/useClipboard'
import { formatDateTime } from '@/utils/date'
import { showApiError } from '@/utils/http'
import {
  exportTraceEvalCase,
  fetchTraceRunDetail,
  type TraceEvalCaseExport,
  type TraceRunDetail,
  type TraceSpanNode
} from '@/api/agentTrace'

const visible = ref(false)
const loading = ref(false)
const detail = ref<TraceRunDetail | null>(null)
const selectedSpanId = ref<string>('')

const evalDialogVisible = ref(false)
const exportingEval = ref(false)
const evalExport = ref<TraceEvalCaseExport | null>(null)

const { t } = useI18n()
const { copy } = useClipboard()

const totalRunMs = computed(() => {
  const run = detail.value?.run
  if (!run) return 1
  const maxSpanEnd = Math.max(
    run.totalDurationMs || 0,
    ...(detail.value?.spans ?? []).map((s) => s.offsetMs + s.durationMs)
  )
  return Math.max(maxSpanEnd, 1)
})

const selectedSpan = computed<TraceSpanNode | null>(() => {
  const list = detail.value?.spans ?? []
  if (!list.length) return null
  return list.find((s) => s.spanId === selectedSpanId.value) ?? list[0]
})

async function open(runId: string) {
  visible.value = true
  loading.value = true
  detail.value = null
  selectedSpanId.value = ''
  try {
    const res = await fetchTraceRunDetail(runId)
    detail.value = res
    if (res.spans.length > 0) {
      selectedSpanId.value = res.spans[0].spanId
    }
  } catch (err) {
    // 加载链路 Span 详情失败
    showApiError(err, t('trace.loadDetailFailed'))
  } finally {
    loading.value = false
  }
}

async function handleExportEval() {
  const runId = detail.value?.run.runId
  if (!runId) return
  exportingEval.value = true
  try {
    evalExport.value = await exportTraceEvalCase(runId)
    evalDialogVisible.value = true
  } catch (err) {
    // 生成 Eval 评测用例失败
    showApiError(err, t('trace.exportEvalFailed'))
  } finally {
    exportingEval.value = false
  }
}

function downloadJsonl() {
  if (!evalExport.value) return
  const blob = new Blob([`${evalExport.value.jsonlLine}\n`], {
    type: 'application/x-ndjson;charset=utf-8'
  })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `eval-case-${evalExport.value.runId.slice(0, 12)}.jsonl`
  link.click()
  URL.revokeObjectURL(url)
  // 已下载 JSONL 评测用例文件
  ElMessage.success(t('trace.jsonlDownloaded'))
}

function barStyle(span: TraceSpanNode) {
  const left = Math.min(98, Math.max(0, (span.offsetMs / totalRunMs.value) * 100))
  const width = Math.min(100 - left, Math.max(2, (span.durationMs / totalRunMs.value) * 100))
  return {
    left: `${left}%`,
    width: `${width}%`
  }
}

function spanBarClass(span: TraceSpanNode): string {
  if (span.status === 'ERROR' || span.status === 'BLOCKED') return 'is-error'
  if (span.spanType === 'LLM_CALL') return 'is-llm'
  if (span.spanType === 'RAG_RETRIEVAL') return 'is-rag'
  if (span.spanType === 'TOOL_CALL') return 'is-tool'
  if (span.spanType === 'HITL_APPROVAL') return 'is-hitl'
  return 'is-default'
}

function formatMs(val?: number | null): string {
  if (val == null) return '-'
  return val >= 1000 ? `${(val / 1000).toFixed(2)}s` : `${val}ms`
}

defineExpose({ open })
</script>

<template>
  <!-- Agent 全链路 Span 瀑布分析 -->
  <CudxDrawer
    v-model="visible"
    :title="t('trace.drawerTitle')"
    size="84%"
    :destroy-on-close="true"
  >
    <template #header>
      <div class="drawer-header-bar">
        <!-- Agent 全链路 Span 瀑布分析 -->
        <span class="drawer-header-title">{{ t('trace.drawerTitle') }}</span>
        <AuthPermission perm="ai:trace:export">
          <el-button
            type="primary"
            plain
            :icon="MagicStick"
            :loading="exportingEval"
            :disabled="!detail"
            @click="handleExportEval"
          >
            <!-- 转化为 Eval 用例 -->
            {{ t('trace.convertEvalBtn') }}
          </el-button>
        </AuthPermission>
      </div>
    </template>

    <div v-loading="loading" class="detail-shell">
      <template v-if="detail">
        <!-- 顶部 Run 概览条 -->
        <div class="run-summary-bar">
          <div class="summary-item">
            <span class="label">Run ID</span>
            <CudxCopyText :text="detail.run.runId" label="Run ID" code-badge mono />
          </div>
          <div class="summary-item">
            <!-- 状态 -->
            <span class="label">{{ t('trace.colStatus') }}</span>
            <BizDictTag code="agent_trace_status" :value="detail.run.status" />
          </div>
          <div class="summary-item">
            <!-- Agent / 模型 -->
            <span class="label">{{ t('trace.colAgentModel') }}</span>
            <span class="val">{{ detail.run.agentCode || '-' }} · {{ detail.run.modelName || '-' }}</span>
          </div>
          <div class="summary-item">
            <!-- TTFT / 总耗时 -->
            <span class="label">{{ t('trace.colTtftDuration') }}</span>
            <span class="val">{{ formatMs(detail.run.ttftMs) }} / {{ formatMs(detail.run.totalDurationMs) }}</span>
          </div>
          <div class="summary-item">
            <!-- Token / 费用 -->
            <span class="label">{{ t('trace.colTokenCost') }}</span>
            <span class="val">
              {{ detail.run.totalTokens.toLocaleString() }} · ¥{{ Number(detail.run.estimatedCost || 0).toFixed(4) }}
            </span>
          </div>
          <div class="summary-item">
            <!-- 开始时间 -->
            <span class="label">{{ t('trace.colStartedAt') }}</span>
            <span class="val">{{ formatDateTime(detail.run.startedAt) }}</span>
          </div>
        </div>

        <!-- 运行异常：{msg} -->
        <el-alert
          v-if="detail.run.errorMessage"
          type="error"
          show-icon
          :closable="false"
          :title="t('trace.runErrorPrefix', { msg: detail.run.errorMessage })"
          class="run-error-alert"
        />

        <!-- 主体左右分栏：左侧 Span 瀑布树，右侧节点详情检视 -->
        <div class="split-wrap">
          <CudxSplitLayout aside-width="46%">
            <template #aside>
              <div class="waterfall-pane">
                <div class="pane-header">
                  <!-- 调用栈与瀑布时间轴（{count} 个 Span） -->
                  <span>{{ t('trace.waterfallPaneTitle', { count: detail.spans.length }) }}</span>
                  <!-- 总时长 {duration} -->
                  <span class="pane-hint">{{ t('trace.totalDurationLabel', { duration: formatMs(totalRunMs) }) }}</span>
                </div>
                <div class="waterfall-list">
                  <div
                    v-for="span in detail.spans"
                    :key="span.spanId"
                    class="waterfall-row"
                    :class="{ active: selectedSpan?.spanId === span.spanId }"
                    @click="selectedSpanId = span.spanId"
                  >
                    <div class="wf-info" :style="{ paddingLeft: `${span.depth * 16 + 8}px` }">
                      <BizDictTag code="agent_trace_span_type" :value="span.spanType" size="small" />
                      <span class="wf-name" :title="span.spanName">{{ span.spanName }}</span>
                      <el-tag v-if="span.idempotentHit" type="info" size="small" effect="plain">
                        <!-- 幂等 -->
                        {{ t('trace.idempotentTag') }}
                      </el-tag>
                      <el-tag v-if="span.status === 'ERROR' || span.status === 'BLOCKED'" type="danger" size="small">
                        {{ span.status }}
                      </el-tag>
                    </div>
                    <div class="wf-timeline">
                      <div class="wf-track">
                        <div class="wf-bar" :class="spanBarClass(span)" :style="barStyle(span)" />
                      </div>
                      <span class="wf-duration">{{ formatMs(span.durationMs) }}</span>
                    </div>
                  </div>
                </div>
              </div>
            </template>

            <div v-if="selectedSpan" class="inspector-pane">
              <div class="pane-header">
                <div class="inspector-title">
                  <BizDictTag code="agent_trace_span_type" :value="selectedSpan.spanType" />
                  <span>{{ selectedSpan.spanName }}</span>
                </div>
                <BizDictTag code="agent_trace_status" :value="selectedSpan.status" />
              </div>

              <div class="inspector-body">
                <el-descriptions :column="2" border size="small" class="span-desc">
                  <el-descriptions-item label="Span ID">
                    <CudxCopyText :text="selectedSpan.spanId" label="Span ID" code-badge mono />
                  </el-descriptions-item>
                  <!-- 相对起点 / 耗时 -->
                  <el-descriptions-item :label="t('trace.descOffsetDuration')">
                    +{{ formatMs(selectedSpan.offsetMs) }} / {{ formatMs(selectedSpan.durationMs) }}
                  </el-descriptions-item>
                  <!-- 首 Token 延迟 (TTFT) -->
                  <el-descriptions-item v-if="selectedSpan.ttftMs != null" :label="t('trace.descTtft')">
                    {{ formatMs(selectedSpan.ttftMs) }}
                  </el-descriptions-item>
                  <!-- 模型 / Prompt -->
                  <el-descriptions-item v-if="selectedSpan.modelName" :label="t('trace.descModelPrompt')">
                    {{ selectedSpan.modelName }} {{ selectedSpan.promptVersion ? `(${selectedSpan.promptVersion})` : '' }}
                  </el-descriptions-item>
                  <!-- Token 消耗 -->
                  <el-descriptions-item v-if="selectedSpan.totalTokens > 0" :label="t('trace.descTokens')">
                    <!-- 输入 {prompt} / 输出 {completion} / 缓存 {cached} -->
                    {{ t('trace.descTokensVal', { prompt: selectedSpan.promptTokens, completion: selectedSpan.completionTokens, cached: selectedSpan.cachedTokens }) }}
                  </el-descriptions-item>
                  <!-- 工具标识 -->
                  <el-descriptions-item v-if="selectedSpan.toolName" :label="t('trace.descToolName')">
                    {{ selectedSpan.toolName }}
                  </el-descriptions-item>
                  <!-- RAG 命中切片数 -->
                  <el-descriptions-item v-if="selectedSpan.ragHitCount != null" :label="t('trace.descRagHits')">
                    {{ selectedSpan.ragHitCount }}
                  </el-descriptions-item>
                  <!-- 开始时间 -->
                  <el-descriptions-item :label="t('trace.descStartedAt')">
                    {{ formatDateTime(selectedSpan.startedAt) }}
                  </el-descriptions-item>
                </el-descriptions>

                <el-alert
                  v-if="selectedSpan.errorMessage"
                  type="error"
                  show-icon
                  :closable="false"
                  :title="`${selectedSpan.errorCode || 'ERROR'}：${selectedSpan.errorMessage}`"
                  class="span-error-alert"
                />

                <!-- 输入负载（Prompt / Query / 工具参数） -->
                <CudxCodeBlock
                  :title="t('trace.inputPayloadTitle')"
                  :content="selectedSpan.inputPayload"
                  format-json
                  max-height="260px"
                />

                <!-- 输出负载（回复 / 思考链 / RAG 命中切片 / 工具返回） -->
                <CudxCodeBlock
                  :title="t('trace.outputPayloadTitle')"
                  :content="selectedSpan.outputPayload"
                  format-json
                  max-height="280px"
                />

                <!-- 扩展元数据 -->
                <CudxCodeBlock
                  v-if="Object.keys(selectedSpan.metadata || {}).length > 0"
                  :title="t('trace.metadataTitle')"
                  :content="selectedSpan.metadata"
                  format-json
                  max-height="180px"
                />
              </div>
            </div>
            <!-- 请选择左侧任意 Span 节点检视详情 -->
            <el-empty v-else :description="t('trace.selectSpanHint')" />
          </CudxSplitLayout>
        </div>
      </template>
      <!-- 未找到该运行轨迹详情 -->
      <el-empty v-else-if="!loading" :description="t('trace.notFoundDetail')" />
    </div>
  </CudxDrawer>

  <!-- 一键转化为 Eval 评测用例 -->
  <CudxDialog
    v-model="evalDialogVisible"
    :title="t('trace.evalDialogTitle')"
    width="760px"
  >
    <div v-if="evalExport" class="eval-export-body">
      <el-descriptions :column="2" border size="small">
        <!-- 来源 Run ID -->
        <el-descriptions-item :label="t('trace.evalSourceRun')">{{ evalExport.runId }}</el-descriptions-item>
        <!-- 用例标题 -->
        <el-descriptions-item :label="t('trace.evalCaseTitle')">{{ evalExport.caseTitle }}</el-descriptions-item>
        <!-- Agent / 模型 -->
        <el-descriptions-item :label="t('trace.colAgentModel')">
          {{ evalExport.agentCode || '-' }} / {{ evalExport.modelName || '-' }}
        </el-descriptions-item>
        <!-- 基线耗时 / 成本 -->
        <el-descriptions-item :label="t('trace.evalBaseline')">
          {{ formatMs(evalExport.baselineDurationMs) }} / ¥{{ Number(evalExport.baselineCost || 0).toFixed(4) }}
        </el-descriptions-item>
        <!-- 期望工具集 -->
        <el-descriptions-item :label="t('trace.evalExpectedTools')" :span="2">
          <el-space wrap>
            <el-tag v-for="t in evalExport.invokedTools" :key="t" size="small" type="warning">{{ t }}</el-tag>
            <!-- 无工具调用 -->
            <span v-if="evalExport.invokedTools.length === 0" class="muted">{{ t('trace.evalNoTools') }}</span>
          </el-space>
        </el-descriptions-item>
        <!-- RAG 命中来源 -->
        <el-descriptions-item :label="t('trace.evalRagSources')" :span="2">
          <el-space wrap>
            <el-tag v-for="s in evalExport.retrievedSources" :key="s" size="small" type="success">{{ s }}</el-tag>
            <!-- 无检索引用 -->
            <span v-if="evalExport.retrievedSources.length === 0" class="muted">{{ t('trace.evalNoSources') }}</span>
          </el-space>
        </el-descriptions-item>
      </el-descriptions>

      <!-- 标准 JSONL 评测用例（可直接导入 Eval 评测中心） -->
      <CudxCodeBlock
        :title="t('trace.evalJsonlTitle')"
        :content="evalExport.jsonlLine"
        format-json
        max-height="260px"
      />
    </div>
    <template #footer>
      <!-- 关闭 -->
      <el-button @click="evalDialogVisible = false">{{ t('common.close') }}</el-button>
      <el-button :icon="DocumentCopy" @click="copy(evalExport?.jsonlLine || '', 'JSONL')">
        <!-- 复制 JSONL -->
        {{ t('trace.copyJsonl') }}
      </el-button>
      <el-button type="primary" :icon="Download" @click="downloadJsonl">
        <!-- 下载 .jsonl 文件 -->
        {{ t('trace.downloadJsonl') }}
      </el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.drawer-header-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding-right: 12px;
  gap: 12px;
}

.drawer-header-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.detail-shell {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow: hidden;
}

.run-summary-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 14px 20px;
  padding: 10px 14px;
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
  flex-shrink: 0;
}

.summary-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.summary-item .label {
  color: var(--el-text-color-secondary);
}

.summary-item .val {
  font-weight: 500;
  color: var(--el-text-color-primary);
}

.run-error-alert {
  flex-shrink: 0;
}

.split-wrap {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.waterfall-pane,
.inspector-pane {
  height: 100%;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: var(--el-bg-color);
  overflow: hidden;
}

.pane-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  font-size: 13px;
  font-weight: 600;
  flex-shrink: 0;
}

.pane-hint {
  font-size: 12px;
  font-weight: 400;
  color: var(--el-text-color-secondary);
}

.waterfall-list {
  flex: 1;
  overflow-y: auto;
  padding: 6px 0;
}

.waterfall-row {
  display: grid;
  grid-template-columns: minmax(0, 1.3fr) minmax(130px, 1fr);
  align-items: center;
  gap: 8px;
  padding: 8px 10px 8px 0;
  cursor: pointer;
  border-bottom: 1px solid var(--el-border-color-extra-light);
  transition: background-color 0.15s ease;
}

.waterfall-row:hover {
  background: var(--el-fill-color-light);
}

.waterfall-row.active {
  background: var(--el-color-primary-light-9);
}

.wf-info {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.wf-name {
  font-size: 13px;
  color: var(--el-text-color-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.wf-timeline {
  display: flex;
  align-items: center;
  gap: 8px;
}

.wf-track {
  position: relative;
  flex: 1;
  height: 10px;
  background: var(--el-fill-color-lighter);
  border-radius: 5px;
  overflow: hidden;
}

.wf-bar {
  position: absolute;
  top: 0;
  bottom: 0;
  border-radius: 5px;
}

.wf-bar.is-llm {
  background: var(--el-color-primary);
}

.wf-bar.is-rag {
  background: var(--el-color-success);
}

.wf-bar.is-tool {
  background: var(--el-color-warning);
}

.wf-bar.is-hitl,
.wf-bar.is-error {
  background: var(--el-color-danger);
}

.wf-bar.is-default {
  background: var(--el-color-info);
}

.wf-duration {
  width: 56px;
  text-align: right;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  color: var(--el-text-color-secondary);
  flex-shrink: 0;
}

.inspector-title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.inspector-body {
  flex: 1;
  overflow-y: auto;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.span-error-alert {
  flex-shrink: 0;
}

.eval-export-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.muted {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
