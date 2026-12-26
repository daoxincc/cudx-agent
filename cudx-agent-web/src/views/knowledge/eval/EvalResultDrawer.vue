<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { Check, Document, RefreshLeft } from '@element-plus/icons-vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import ChunkDrawer from '@/views/knowledge/base/ChunkDrawer.vue'
import { ragEvalApi, type CandidateTrace, type RagEvalResultDetail } from '@/api/ragEval'
import { formatDuration } from '@/utils/date'
import { showApiError } from '@/utils/http'

defineOptions({
  name: 'EvalResultDrawer'
})

const props = defineProps<{
  modelValue: boolean
  resultId: string | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'reviewed', detail: RagEvalResultDetail): void
}>()

const { t } = useI18n()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const loading = ref(false)
const saving = ref(false)
const detail = ref<RagEvalResultDetail | null>(null)
const chunkDrawerRef = ref<InstanceType<typeof ChunkDrawer> | null>(null)
const pendingLabels = reactive<Record<string, number | null>>({})

function openDocChunks(docId?: string | null, docName?: string | null, chunkId?: string | null) {
  if (!docId) {
    // 该记录未关联文档 ID，无法加载切片
    ElMessage.warning(t('knowledge.eval.noDocIdWarning'))
    return
  }
  // 文档
  chunkDrawerRef.value?.openByDocId(docId, docName || t('knowledge.eval.defaultDocName'), chunkId)
}

const reviewForm = reactive({
  humanErrorType: '' as string,
  humanNote: '',
  syncToDataset: false
})

watch(
  () => [props.modelValue, props.resultId] as const,
  ([open, id]) => {
    if (open && id) {
      loadDetail(id)
    }
  },
  { immediate: true }
)

async function loadDetail(id: string) {
  loading.value = true
  try {
    const data = await ragEvalApi.getResultDetail(id)
    detail.value = data
    reviewForm.humanErrorType = data.humanErrorType || ''
    reviewForm.humanNote = data.humanNote || ''
    reviewForm.syncToDataset = false
    for (const key of Object.keys(pendingLabels)) {
      delete pendingLabels[key]
    }
  } catch (err) {
    // 加载单条 Query 归因详情失败
    showApiError(err, t('knowledge.eval.loadResultDetailFailed'))
  } finally {
    loading.value = false
  }
}

function getEffectiveLabel(row: CandidateTrace): number {
  if (Object.prototype.hasOwnProperty.call(pendingLabels, row.chunkId)) {
    const staged = pendingLabels[row.chunkId]
    return staged !== null ? staged : row.relevanceLabel
  }
  return row.humanRelevanceLabel !== null ? row.humanRelevanceLabel : row.relevanceLabel
}

function isModified(row: CandidateTrace): boolean {
  if (Object.prototype.hasOwnProperty.call(pendingLabels, row.chunkId)) {
    return pendingLabels[row.chunkId] !== row.humanRelevanceLabel
  }
  return false
}

function toggleRelevance(row: CandidateTrace, target: number) {
  if (target === row.relevanceLabel && row.humanRelevanceLabel === null) {
    delete pendingLabels[row.chunkId]
    return
  }
  pendingLabels[row.chunkId] = target
}

function resetLabel(row: CandidateTrace) {
  pendingLabels[row.chunkId] = null
}

const modifiedCount = computed(() => Object.keys(pendingLabels).length)

function fmtScore(score: number | null | undefined): string {
  if (score === null || score === undefined) return '-'
  return score.toFixed(4)
}

function fmtRankScore(rank: number | null | undefined, score: number | null | undefined): string {
  if (rank === null || rank === undefined) return '-'
  return `#${rank} (${fmtScore(score)})`
}

async function handleSaveReview() {
  if (!detail.value) return
  saving.value = true
  try {
    const candidateUpdates = Object.entries(pendingLabels).map(([chunkId, humanRelevanceLabel]) => ({
      chunkId,
      humanRelevanceLabel
    }))
    const updated = await ragEvalApi.reviewResult(detail.value.id, {
      humanErrorType: reviewForm.humanErrorType || null,
      humanNote: reviewForm.humanNote.trim(),
      reviewed: true,
      candidateUpdates,
      syncToDataset: reviewForm.syncToDataset
    })
    detail.value = updated
    for (const key of Object.keys(pendingLabels)) {
      delete pendingLabels[key]
    }
    ElMessage.success(
      updated.syncedToDataset
        // 复核已保存，指标已重算并同步回写评测集标注
        ? t('knowledge.eval.reviewSavedSynced')
        // 复核已保存，本条与本轮汇总指标已实时重算
        : t('knowledge.eval.reviewSavedOnly')
    )
    emit('reviewed', updated)
  } catch (err) {
    // 保存复核与改标失败
    showApiError(err, t('knowledge.eval.saveReviewFailed'))
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <!-- Query 检索全链路归因透视 -->
  <CudxDrawer v-model="visible" :title="t('knowledge.eval.resultDrawerTitle')" size="84%">
    <div v-loading="loading" class="result-drawer">
      <template v-if="detail">
        <!-- 顶部 Query 概览与核心指标 -->
        <div class="query-header">
          <div class="query-title-row">
            <!-- 域外拒答题 -->
            <el-tag v-if="detail.ood" type="warning" size="small">{{ t('knowledge.eval.oodQueryOption') }}</el-tag>
            <!-- 常规检索题 -->
            <el-tag v-else type="info" size="small">{{ t('knowledge.eval.normalQueryOption') }}</el-tag>
            <span class="query-text">{{ detail.queryText }}</span>
          </div>
          <div class="query-meta-row">
            <!-- 系统归因： -->
            <span>{{ t('knowledge.eval.autoErrorLabel') }}<BizDictTag code="rag_eval_error_type" :value="detail.autoErrorType" /></span>
            <span v-if="detail.humanErrorType">
              <!-- 人工归因： -->
              {{ t('knowledge.eval.humanErrorLabel') }}<BizDictTag code="rag_eval_error_type" :value="detail.humanErrorType" />
            </span>
            <span v-if="!detail.ood">Hit@1: <strong>{{ (detail.hitAt1 * 100).toFixed(0) }}%</strong></span>
            <span v-if="!detail.ood">Recall@10: <strong>{{ (detail.recallAt10 * 100).toFixed(1) }}%</strong></span>
            <span v-if="!detail.ood">MRR@10: <strong>{{ (detail.mrrAt10 * 100).toFixed(1) }}%</strong></span>
            <span v-else>
              <!-- 拒答结果： -->
              {{ t('knowledge.eval.oodRejectResultLabel') }}
              <el-tag :type="detail.oodRejected ? 'success' : 'danger'" size="small">
                <!-- 成功拒答 / 误召回 -->
                {{ detail.oodRejected ? t('knowledge.eval.oodRejectedSuccess') : t('knowledge.eval.oodFalseRecall') }}
              </el-tag>
            </span>
            <!-- 耗时： -->
            <span>{{ t('knowledge.eval.latencyLabel') }}<strong>{{ formatDuration(detail.latencyMs) }}</strong></span>
          </div>
        </div>

        <!-- Gold 正例全链路阶段追踪条 -->
        <div v-if="!detail.ood && detail.goldTrace.length > 0" class="gold-trace-box">
          <!-- 标注正例（Gold）全链路去向追踪 -->
          <div class="section-title">{{ t('knowledge.eval.goldTraceTitle') }}</div>
          <div class="gold-list">
            <div v-for="g in detail.goldTrace" :key="g.goldKey" class="gold-item">
              <span class="gold-name" :title="g.docName || g.goldKey">{{ g.docName || g.goldKey }}</span>
              <span class="stage-pill" :class="{ hit: g.vectorRank !== null }">
                <!-- 向量路：{val} -->
                {{ t('knowledge.eval.stageVector', { val: fmtRankScore(g.vectorRank, g.vectorScore) }) }}
              </span>
              <span class="stage-pill" :class="{ hit: g.lexicalRank !== null }">
                <!-- 词法路：{val} -->
                {{ t('knowledge.eval.stageLexical', { val: fmtRankScore(g.lexicalRank, g.lexicalScore) }) }}
              </span>
              <span class="stage-pill" :class="{ hit: g.fusedRank !== null }">
                <!-- 融合后：{val} -->
                {{ t('knowledge.eval.stageFused', { val: fmtRankScore(g.fusedRank, g.fusedScore) }) }}
              </span>
              <span class="stage-pill" :class="{ hit: g.finalRank !== null }">
                <!-- 精排后：{val} -->
                {{ t('knowledge.eval.stageFinal', { val: fmtRankScore(g.finalRank, g.rerankScore) }) }}
              </span>
              <el-tag size="small" :type="g.inFinalTopK ? 'success' : g.passedThreshold ? 'warning' : 'danger'">
                <!-- 进入 Top-K / 未进 Top-K / 阈值过滤 / 未进候选池 -->
                {{
                  g.inFinalTopK
                    ? t('knowledge.eval.goldInTopK')
                    : g.passedThreshold
                      ? t('knowledge.eval.goldNotInTopK')
                      : g.finalRank
                        ? t('knowledge.eval.goldThresholdFiltered')
                        : t('knowledge.eval.goldNotInCandidates')
                }}
              </el-tag>
              <el-button
                v-if="g.docId"
                link
                size="small"
                type="primary"
                :icon="Document"
                @click="openDocChunks(g.docId, g.docName || g.goldKey)"
              >
                <!-- 查看切片 -->
                {{ t('knowledge.base.viewChunksBtn') }}
              </el-button>
            </div>
          </div>
        </div>

        <!-- Top-20 候选全链路打分透视表 -->
        <div class="candidates-section">
          <div class="section-header">
            <!-- Top-{count} 候选全链路打分与相关性标注 -->
            <span class="section-title">{{ t('knowledge.eval.candidatesTitle', { count: detail.topCandidates.length }) }}</span>
            <span v-if="modifiedCount > 0" class="pending-tip">
              <!-- 已暂存 {count} 条改标，点击下方保存生效 -->
              {{ t('knowledge.eval.pendingLabelTip', { count: modifiedCount }) }}
            </span>
          </div>
          <div class="table-wrap">
            <el-table :data="detail.topCandidates" border height="100%" row-key="chunkId">
              <el-table-column type="expand">
                <template #default="{ row }">
                  <div class="snippet-expand">
                    <div v-if="row.headingPath" class="expand-heading">
                      <!-- 章节路径：{path} -->
                      {{ t('knowledge.eval.headingPathLabel', { path: row.headingPath }) }}
                    </div>
                    <pre class="expand-body">{{ row.snippet }}</pre>
                  </div>
                </template>
              </el-table-column>
              <!-- 排名 -->
              <el-table-column :label="t('knowledge.eval.colRank')" width="66" align="center">
                <template #default="{ row }">
                  <strong>#{{ row.finalRank }}</strong>
                </template>
              </el-table-column>
              <!-- 文档与切片摘要 -->
              <el-table-column :label="t('knowledge.eval.colDocChunkSummary')" min-width="260">
                <template #default="{ row }">
                  <div class="doc-cell">
                    <div class="doc-head-row">
                      <div class="doc-name" :title="row.docName || ''">{{ row.docName || '-' }}</div>
                      <el-button
                        v-if="row.docId"
                        class="doc-chunk-btn"
                        link
                        size="small"
                        type="primary"
                        :icon="Document"
                        @click="openDocChunks(row.docId, row.docName, row.chunkId)"
                      >
                        <!-- 查看切片 -->
                        {{ t('knowledge.base.viewChunksBtn') }}
                      </el-button>
                    </div>
                    <div class="doc-snippet">{{ row.snippet }}</div>
                  </div>
                </template>
              </el-table-column>
              <!-- 向量分(排) -->
              <el-table-column :label="t('knowledge.eval.colVectorScoreRank')" width="126" align="center">
                <template #default="{ row }">{{ fmtRankScore(row.vectorRank, row.vectorScore) }}</template>
              </el-table-column>
              <!-- 词法分(排) -->
              <el-table-column :label="t('knowledge.eval.colLexicalScoreRank')" width="126" align="center">
                <template #default="{ row }">{{ fmtRankScore(row.lexicalRank, row.lexicalScore) }}</template>
              </el-table-column>
              <!-- 融合分(排) -->
              <el-table-column :label="t('knowledge.eval.colFusedScoreRank')" width="126" align="center">
                <template #default="{ row }">{{ fmtRankScore(row.fusedRank, row.fusedScore) }}</template>
              </el-table-column>
              <!-- Rerank 分 -->
              <el-table-column :label="t('knowledge.eval.colRerankScore')" width="96" align="center">
                <template #default="{ row }">{{ fmtScore(row.rerankScore) }}</template>
              </el-table-column>
              <!-- 状态 -->
              <el-table-column :label="t('common.status')" width="96" align="center">
                <template #default="{ row }">
                  <el-tag v-if="row.inFinalTopK" size="small" type="success">Top-K</el-tag>
                  <el-tag v-else-if="row.passedThreshold" size="small" type="info">Top-N</el-tag>
                  <!-- 阈值过滤 -->
                  <el-tag v-else size="small" type="warning">{{ t('knowledge.eval.thresholdFilteredTag') }}</el-tag>
                </template>
              </el-table-column>
              <!-- 相关性标签 -->
              <el-table-column :label="t('knowledge.eval.colRelevanceLabel')" width="160" align="center" fixed="right">
                <template #default="{ row }">
                  <div class="label-cell">
                    <el-tag
                      size="small"
                      :type="getEffectiveLabel(row) === 1 ? 'success' : 'info'"
                      :effect="isModified(row) ? 'dark' : 'light'"
                    >
                      <!-- 正例 (1) / 负例 (0) -->
                      {{ getEffectiveLabel(row) === 1 ? t('knowledge.eval.positiveLabel') : t('knowledge.eval.negativeLabel') }}
                    </el-tag>
                    <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
                      <el-button
                        v-if="getEffectiveLabel(row) === 0"
                        link
                        size="small"
                        type="success"
                        :icon="Check"
                        @click="toggleRelevance(row, 1)"
                      >
                        <!-- 标正例 -->
                        {{ t('knowledge.eval.markPositiveBtn') }}
                      </el-button>
                      <el-button
                        v-else
                        link
                        size="small"
                        type="warning"
                        :icon="RefreshLeft"
                        @click="toggleRelevance(row, 0)"
                      >
                        <!-- 标负例 -->
                        {{ t('knowledge.eval.markNegativeBtn') }}
                      </el-button>
                      <el-button
                        v-if="row.humanRelevanceLabel !== null || isModified(row)"
                        link
                        size="small"
                        type="info"
                        :icon="RefreshLeft"
                        @click="resetLabel(row)"
                      >
                        <!-- 还原 -->
                        {{ t('knowledge.eval.restoreLabelBtn') }}
                      </el-button>
                    </AuthPermission>
                  </div>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </div>

        <!-- 底部人工复核结论表单 -->
        <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
          <div class="review-footer">
            <el-form :model="reviewForm" label-width="110px" label-position="right" class="review-form">
              <div class="review-grid">
                <!-- 人工归因结论 -->
                <el-form-item :label="t('knowledge.eval.humanErrorConclusionLabel')">
                  <!-- 留空则沿用系统自动归因 -->
                  <BizDictSelect
                    v-model="reviewForm.humanErrorType"
                    code="rag_eval_error_type"
                    :placeholder="t('knowledge.eval.humanErrorPlaceholder')"
                    clearable
                  />
                </el-form-item>
                <!-- 复核分析备注 -->
                <el-form-item :label="t('knowledge.eval.humanNoteLabel')">
                  <!-- 记录定位结论（如：切分跨段、漏标正例等） -->
                  <el-input v-model="reviewForm.humanNote" :placeholder="t('knowledge.eval.humanNotePlaceholder')" />
                </el-form-item>
              </div>
              <div class="review-actions">
                <el-checkbox v-if="!detail.ood" v-model="reviewForm.syncToDataset">
                  <!-- 同步回写至评测集标注（默认仅在当前实验生效） -->
                  {{ t('knowledge.eval.syncToDatasetCheckbox') }}
                </el-checkbox>
                <el-button type="primary" :loading="saving" @click="handleSaveReview">
                  <!-- 保存复核并重算指标 -->
                  {{ t('knowledge.eval.saveReviewBtn') }}
                </el-button>
              </div>
            </el-form>
          </div>
        </AuthPermission>
      </template>
    </div>
    <ChunkDrawer ref="chunkDrawerRef" />
  </CudxDrawer>
</template>

<style scoped>
.result-drawer {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow: hidden;
}

.query-header {
  padding: 12px 14px;
  border-radius: 6px;
  background: var(--el-fill-color-light);
  display: flex;
  flex-direction: column;
  gap: 8px;
  flex-shrink: 0;
}

.query-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.query-text {
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.query-meta-row {
  display: flex;
  align-items: center;
  gap: 18px;
  flex-wrap: wrap;
  font-size: 13px;
  color: var(--el-text-color-regular);
}

.gold-trace-box {
  padding: 10px 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  flex-shrink: 0;
}

.section-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.gold-list {
  margin-top: 8px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 112px;
  overflow-y: auto;
}

.gold-item {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12px;
}

.gold-name {
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
  color: var(--el-text-color-primary);
}

.stage-pill {
  padding: 2px 8px;
  border-radius: 4px;
  background: var(--el-fill-color);
  color: var(--el-text-color-secondary);
}

.stage-pill.hit {
  background: var(--el-color-success-light-9);
  color: var(--el-color-success-dark-2);
}

.candidates-section {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  overflow: hidden;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
}

.pending-tip {
  font-size: 12px;
  color: var(--el-color-warning);
  font-weight: 500;
}

.table-wrap {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.doc-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.doc-head-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-width: 0;
}

.doc-name {
  min-width: 0;
  font-weight: 500;
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.doc-chunk-btn {
  flex-shrink: 0;
}

.doc-snippet {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.snippet-expand {
  padding: 8px 16px;
  background: var(--el-fill-color-lighter);
}

.expand-heading {
  font-size: 12px;
  color: var(--el-color-primary);
  margin-bottom: 6px;
}

.expand-body {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.6;
}

.label-cell {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  flex-wrap: wrap;
}

.review-footer {
  padding-top: 12px;
  border-top: 1px solid var(--el-border-color-lighter);
  flex-shrink: 0;
}

.review-grid {
  display: grid;
  grid-template-columns: 280px 1fr;
  gap: 12px;
}

.review-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-left: 110px;
}
</style>
