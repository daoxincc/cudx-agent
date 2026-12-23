<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { ArrowDown, ArrowUp, Search } from '@element-plus/icons-vue'
import { kbApi, type RagDebugHit, type RagDebugResponse } from '@/api/kb'
import { showApiError } from '@/utils/http'

const props = defineProps<{
  activeKbId: string
  defaultVectorWeight: number
  defaultMinScoreThreshold: number
  defaultAdjacentWindow: number
  defaultEnableRerank: boolean
}>()

const query = shallowRef('')
const topK = shallowRef(5)
const enableRerank = shallowRef(props.defaultEnableRerank)
const rerankUrl = shallowRef('')
const vectorWeight = shallowRef(props.defaultVectorWeight)
const minScoreThreshold = shallowRef(props.defaultMinScoreThreshold)
const adjacentWindow = shallowRef(props.defaultAdjacentWindow)
const testing = shallowRef(false)
const results = ref<RagDebugHit[]>([])
const metrics = ref<RagDebugResponse['metrics'] | null>(null)
const expandedHitIds = ref<Record<string, boolean>>({})

watch(
  () => [
    props.activeKbId,
    props.defaultVectorWeight,
    props.defaultMinScoreThreshold,
    props.defaultAdjacentWindow,
    props.defaultEnableRerank
  ],
  () => {
    vectorWeight.value = props.defaultVectorWeight
    minScoreThreshold.value = props.defaultMinScoreThreshold
    adjacentWindow.value = props.defaultAdjacentWindow
    enableRerank.value = props.defaultEnableRerank
  }
)

async function handleTest() {
  if (!query.value.trim() || testing.value) return
  testing.value = true
  expandedHitIds.value = {}
  try {
    const vw = Number(vectorWeight.value.toFixed(2))
    const kw = Number((1 - vw).toFixed(2))
    const res = await kbApi.debugSearchDocs({
      query: query.value.trim(),
      kbIds: props.activeKbId ? [props.activeKbId] : undefined,
      topK: topK.value,
      enableRerank: enableRerank.value,
      rerankUrl: rerankUrl.value.trim() || undefined,
      vectorWeight: vw,
      keywordWeight: kw,
      minScoreThreshold: minScoreThreshold.value,
      adjacentWindow: adjacentWindow.value
    })
    results.value = res.items || []
    metrics.value = res.metrics || null
  } catch (err: unknown) {
    showApiError(err, '检索失败')
  } finally {
    testing.value = false
  }
}

function formatPercent(v?: number | null): string {
  if (v === undefined || v === null) return '-'
  return `${(v * 100).toFixed(1)}%`
}
</script>

<template>
  <div class="rag-test-box">
    <div class="rag-test-top">
      <div class="rag-search-row">
        <el-input
          v-model="query"
          placeholder="输入测试问题验证多语言词法 + 语义向量 + 精排召回效果..."
          clearable
          @keyup.enter="handleTest"
        />
        <el-button type="primary" :icon="Search" :loading="testing" @click="handleTest">检索测试</el-button>
      </div>

      <div class="rag-test-controls">
        <span class="chunk-config-unit">
          语义 {{ Math.round(vectorWeight * 100) }}% / 词法 {{ Math.round((1 - vectorWeight) * 100) }}%
        </span>
        <el-slider v-model="vectorWeight" :min="0" :max="1" :step="0.05" style="width: 110px" />
        <span class="chunk-config-unit">阈值</span>
        <el-input-number
          v-model="minScoreThreshold"
          size="small"
          :min="0"
          :max="1"
          :step="0.05"
          :precision="2"
          style="width: 92px"
        />
        <el-select v-model="adjacentWindow" size="small" style="width: 102px">
          <el-option :value="0" label="窗口: 关" />
          <el-option :value="1" label="邻接 ±1" />
          <el-option :value="2" label="邻接 ±2" />
        </el-select>
        <el-switch v-model="enableRerank" active-text="精排" />
        <el-input
          v-if="enableRerank"
          v-model="rerankUrl"
          size="small"
          placeholder="可选：留空优先使用知识库精排模型"
          style="width: 225px"
        />
        <el-select v-model="topK" size="small" style="width: 86px">
          <el-option :value="3" label="Top 3" />
          <el-option :value="5" label="Top 5" />
          <el-option :value="8" label="Top 8" />
          <el-option :value="10" label="Top 10" />
        </el-select>
      </div>
    </div>

    <div v-if="metrics" class="rag-metrics-bar">
      <span>总耗时 <strong>{{ metrics.totalMs }}ms</strong></span>
      <span>向量化 {{ metrics.embedMs }}ms</span>
      <span>
        语义召回 {{ metrics.vectorMs }}ms
        <template v-if="metrics.vectorHits !== undefined"> ({{ metrics.vectorHits }}条)</template>
      </span>
      <span>
        多语言词法 {{ metrics.keywordMs }}ms
        <template v-if="metrics.keywordHits !== undefined"> ({{ metrics.keywordHits }}条)</template>
      </span>
      <span v-if="metrics.filteredByThreshold">阈值过滤 {{ metrics.filteredByThreshold }} 条</span>
      <span v-if="enableRerank">精排 {{ metrics.rerankMs }}ms</span>
      <span v-if="metrics.rerankMessage" :class="metrics.rerankApplied ? 'metric-ok' : 'metric-warn'">
        {{ metrics.rerankMessage }}
      </span>
    </div>

    <div v-loading="testing" class="rag-hits-scroll">
      <div v-for="r in results" :key="r.id" class="rag-hit">
        <div class="rag-hit-head">
          <div class="rag-hit-title">
            <strong>{{ r.title }} <span class="rag-char-count">({{ r.charCount }} 字)</span></strong>
            <span v-if="r.headingPath" class="score-pill heading-tag">{{ r.headingPath }}</span>
          </div>
          <div class="rag-score-badges">
            <span v-if="r.chunkMode === 'PARENT_CHILD'" class="score-pill parent-tag">父子回溯</span>
            <span v-if="r.adjacentExpanded" class="score-pill window-tag">邻接扩展</span>
            <span class="score-pill primary">综合 {{ formatPercent(r.score) }}</span>
            <span class="score-pill">语义 {{ formatPercent(r.vectorScore) }}</span>
            <span class="score-pill">词法 {{ r.keywordScore.toFixed(3) }}</span>
            <span class="score-pill">融合 {{ formatPercent(r.rrfScore) }}</span>
            <span v-if="r.rerankScore !== null" class="score-pill rerank">
              精排 {{ formatPercent(r.rerankScore) }}
            </span>
            <el-button
              size="small"
              type="primary"
              link
              :icon="expandedHitIds[r.id] ? ArrowUp : ArrowDown"
              @click="expandedHitIds[r.id] = !expandedHitIds[r.id]"
            >
              {{ expandedHitIds[r.id] ? '收起全文' : '展开全文' }}
            </el-button>
          </div>
        </div>
        <div v-if="r.matchedChildContent" class="matched-child-box">
          <strong>命中子块：</strong>{{ r.matchedChildContent }}
        </div>
        <div class="rag-hit-body">{{ expandedHitIds[r.id] ? r.fullContent : r.snippet }}</div>
      </div>

      <el-empty
        v-if="!testing && results.length === 0"
        :description="metrics ? '未检索到满足条件的文档片段，可尝试调低阈值或调整关键词' : '输入问题并点击「检索测试」，实时评估知识库召回效果'"
        :image-size="68"
      />
    </div>
  </div>
</template>

<style scoped>
.rag-test-box {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow: hidden;
}

.rag-test-top {
  padding: 12px 14px;
  border-radius: 8px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  display: flex;
  flex-direction: column;
  gap: 10px;
  flex-shrink: 0;
}

.rag-test-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.chunk-config-unit {
  font-size: 12px;
  color: #64748b;
}

.rag-search-row {
  display: flex;
  gap: 8px;
}

.rag-metrics-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  padding: 8px 12px;
  border-radius: 6px;
  background: #eff6ff;
  border: 1px solid #dbeafe;
  font-size: 12px;
  color: #334155;
  flex-shrink: 0;
}

.rag-hits-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding-right: 4px;
}

.metric-ok {
  color: #15803d;
  font-weight: 500;
}

.metric-warn {
  color: #b45309;
  font-weight: 500;
}

.rag-hit {
  padding: 10px 12px;
  border-radius: 8px;
  background: #ffffff;
  border: 1px solid #e5e7eb;
  margin-bottom: 8px;
}

.rag-hit-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 12.5px;
  color: #334155;
  margin-bottom: 6px;
}

.rag-hit-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.rag-char-count {
  font-weight: 400;
  color: #94a3b8;
  font-size: 12px;
}

.rag-score-badges {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.score-pill {
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 11.5px;
  background: #f1f5f9;
  color: #475569;
}

.score-pill.primary {
  background: #dcfce7;
  color: #15803d;
  font-weight: 600;
}

.score-pill.rerank {
  background: #ede9fe;
  color: #6d28d9;
  font-weight: 600;
}

.score-pill.parent-tag {
  background: #fef3c7;
  color: #b45309;
  font-weight: 600;
}

.score-pill.window-tag {
  background: #e0f2fe;
  color: #0369a1;
  font-weight: 600;
}

.score-pill.heading-tag {
  background: #f3e8ff;
  color: #6b21a8;
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.matched-child-box {
  margin-bottom: 8px;
  padding: 6px 10px;
  border-radius: 6px;
  background: #fffbeb;
  border-left: 3px solid #f59e0b;
  font-size: 12px;
  color: #78350f;
  line-height: 1.5;
}

.rag-hit-body {
  font-size: 13px;
  color: #475569;
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.6;
}
</style>
