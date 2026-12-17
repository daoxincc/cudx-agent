<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, ArrowUp, Delete, Plus, Refresh, Search, Upload, View } from '@element-plus/icons-vue'
import {
  kbApi,
  type DocumentFile,
  type KnowledgeBase,
  type RagDebugHit,
  type RagDebugResponse
} from '../../../api/kb'
import { modelApi, type ModelDefinition } from '../../../api/model'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import AuthPermission from '../../../components/AuthPermission.vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import KbForm from './Form.vue'
import ChunkDrawer from './ChunkDrawer.vue'

defineOptions({ name: 'KnowledgeBaseView' })

const CHUNK_STRATEGY_OPTIONS = [
  { label: '智能递归分块（推荐）', value: 'RECURSIVE' },
  { label: '父子分块（小块检索·大块召回）', value: 'PARENT_CHILD' },
  { label: 'Markdown 标题结构分块', value: 'MARKDOWN' },
  { label: '段落 / 自定义分隔符', value: 'PARAGRAPH' },
  { label: '固定字符滑窗', value: 'FIXED' }
]

const knowledgeBases = ref<KnowledgeBase[]>([])
const activeKbId = ref<string | null>(null)
const kbDocs = ref<DocumentFile[]>([])
const kbDocsLoading = ref(false)
const allModels = ref<ModelDefinition[]>([])
const embeddingModels = computed(() => allModels.value.filter((m) => m.model_type === 'EMBEDDING' && m.enabled))
const rerankModels = computed(() => allModels.value.filter((m) => m.model_type === 'RERANK' && m.enabled))
const kbFormRef = ref<InstanceType<typeof KbForm> | null>(null)
const chunkDrawerRef = ref<InstanceType<typeof ChunkDrawer> | null>(null)
let pollTimer: ReturnType<typeof setInterval> | null = null

const uploadChunkConfig = reactive({
  embeddingModelId: '',
  chunkStrategy: 'RECURSIVE',
  chunkDelimiter: '',
  chunkSize: 800,
  chunkOverlap: 120
})
const kbUploading = ref(false)
const kbFileInputRef = ref<HTMLInputElement | null>(null)

const ragTestQuery = ref('')
const ragTestTopK = ref(5)
const ragEnableRerank = ref(false)
const ragRerankUrl = ref('')
const ragTesting = ref(false)
const ragTestResults = ref<RagDebugHit[]>([])
const ragTestMetrics = ref<RagDebugResponse['metrics'] | null>(null)
const expandedHitIds = ref<Record<string, boolean>>({})

async function refreshKbs() {
  knowledgeBases.value = await kbApi.listKbs()
}

function stopPoll() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function schedulePollIfParsing() {
  const hasParsing = kbDocs.value.some((d) => d.parse_status === 'PENDING' || d.parse_status === 'PARSING')
  if (!hasParsing) {
    stopPoll()
    return
  }
  if (pollTimer) return
  pollTimer = setInterval(async () => {
    if (!activeKbId.value) {
      stopPoll()
      return
    }
    try {
      kbDocs.value = await kbApi.listKbDocs(activeKbId.value)
      const stillParsing = kbDocs.value.some((d) => d.parse_status === 'PENDING' || d.parse_status === 'PARSING')
      if (!stillParsing) {
        stopPoll()
        await refreshKbs()
      }
    } catch {
      stopPoll()
    }
  }, 2500)
}

async function selectKb(id: string) {
  stopPoll()
  activeKbId.value = id
  const target = knowledgeBases.value.find((k) => k.id === id)
  if (target) {
    uploadChunkConfig.embeddingModelId = target.embedding_model_id || ''
    uploadChunkConfig.chunkStrategy = target.chunk_strategy || 'RECURSIVE'
    uploadChunkConfig.chunkDelimiter = target.chunk_delimiter || ''
    uploadChunkConfig.chunkSize = target.chunk_size || 800
    uploadChunkConfig.chunkOverlap = target.chunk_overlap ?? 120
  }
  kbDocsLoading.value = true
  try {
    kbDocs.value = await kbApi.listKbDocs(id)
    schedulePollIfParsing()
  } finally {
    kbDocsLoading.value = false
  }
}

async function handleKbCreated(id: string) {
  await refreshKbs()
  await selectKb(id)
}

async function handleSaveKbChunkConfig() {
  if (!activeKbId.value) return
  try {
    await kbApi.updateKbConfig(activeKbId.value, {
      embeddingModelId: uploadChunkConfig.embeddingModelId || null,
      chunkStrategy: uploadChunkConfig.chunkStrategy,
      chunkDelimiter: uploadChunkConfig.chunkDelimiter,
      chunkSize: uploadChunkConfig.chunkSize,
      chunkOverlap: uploadChunkConfig.chunkOverlap
    })
    await refreshKbs()
    ElMessage.success('默认切块与向量模型配置已保存')
  } catch (err: any) {
    showApiError(err, '保存配置失败')
  }
}

async function handleDeleteKb(id: string) {
  const target = knowledgeBases.value.find((k) => k.id === id)
  try {
    await ElMessageBox.confirm(`确认删除知识库「${target?.name || id}」及其全部文档和切片吗？`, '删除确认', {
      type: 'warning'
    })
    await kbApi.deleteKb(id)
    if (activeKbId.value === id) {
      stopPoll()
      activeKbId.value = null
      kbDocs.value = []
    }
    await refreshKbs()
    ElMessage.success('知识库已删除')
  } catch (err: any) {
    if (err !== 'cancel') {
      showApiError(err, '删除知识库失败')
    }
  }
}

async function handleKbFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file || !activeKbId.value) return
  kbUploading.value = true
  try {
    const res = await kbApi.uploadDoc(file, activeKbId.value, null, { ...uploadChunkConfig })
    if (res.parseStatus === 'PENDING' || res.parseStatus === 'PARSING') {
      ElMessage.success(`「${res.fileName}」已加入异步解析队列，系统正在后台切片与向量化`)
    } else {
      ElMessage.success(
        `已索引「${res.fileName}」[${res.chunkStrategy || uploadChunkConfig.chunkStrategy}]：${res.chunkCount} 切片（${res.elapsedMs ?? 0}ms）`
      )
    }
    await Promise.all([refreshKbs(), selectKb(activeKbId.value)])
  } catch (err: any) {
    showApiError(err, '文档上传失败')
  } finally {
    kbUploading.value = false
    input.value = ''
  }
}

async function handleDeleteDoc(row: DocumentFile) {
  try {
    await ElMessageBox.confirm(`确认删除文档「${row.file_name}」及其全部切片吗？`, '删除确认', { type: 'warning' })
    await kbApi.deleteDoc(row.id)
    if (activeKbId.value) {
      await Promise.all([refreshKbs(), selectKb(activeKbId.value)])
    }
    ElMessage.success('文档已删除')
  } catch (err: any) {
    if (err !== 'cancel') {
      showApiError(err, '删除文档失败')
    }
  }
}

function parseStatusTagType(status?: string) {
  if (status === 'READY') return 'success'
  if (status === 'FAILED') return 'danger'
  return 'warning'
}

async function handleRagTest() {
  if (!ragTestQuery.value.trim() || ragTesting.value) return
  ragTesting.value = true
  expandedHitIds.value = {}
  try {
    const res = await kbApi.debugSearchDocs({
      query: ragTestQuery.value.trim(),
      kbIds: activeKbId.value ? [activeKbId.value] : undefined,
      topK: ragTestTopK.value,
      enableRerank: ragEnableRerank.value,
      rerankUrl: ragRerankUrl.value.trim() || undefined
    })
    ragTestResults.value = res.items || []
    ragTestMetrics.value = res.metrics || null
  } catch (err: any) {
    showApiError(err, '检索失败')
  } finally {
    ragTesting.value = false
  }
}

function formatPercent(v?: number | null): string {
  if (v === undefined || v === null) return '-'
  return `${(v * 100).toFixed(1)}%`
}

onMounted(async () => {
  try {
    const [, mList] = await Promise.all([
      refreshKbs(),
      modelApi.listModels().catch(() => [] as ModelDefinition[])
    ])
    allModels.value = mList
    if (knowledgeBases.value.length > 0) {
      await selectKb(knowledgeBases.value[0].id)
    }
  } catch (e: any) {
    showApiError(e, '加载知识库失败')
  }
})

onBeforeUnmount(stopPoll)
</script>

<template>
  <CudxPage scrollable title="私有化知识库（Hybrid RAG：向量 + 全文混合检索 + Rerank）">
    <template #actions>
      <AuthPermission :perm="['kb:create', 'kb:manage']">
        <el-button type="primary" :icon="Plus" @click="kbFormRef?.openCreate()">新建知识库</el-button>
      </AuthPermission>
    </template>

    <div class="kb-grid">
      <div class="kb-sidebar">
        <div
          v-for="kb in knowledgeBases"
          :key="kb.id"
          class="kb-item"
          :class="{ active: kb.id === activeKbId }"
          @click="selectKb(kb.id)"
        >
          <div>
            <div class="kb-name">{{ kb.name }}</div>
            <div class="kb-meta">{{ kb.chunk_strategy || 'RECURSIVE' }} · {{ kb.doc_count }} 文档 · {{ kb.total_chunks }} 切片</div>
          </div>
          <AuthPermission :perm="['kb:delete', 'kb:manage']">
            <el-button size="small" type="danger" link :icon="Delete" @click.stop="handleDeleteKb(kb.id)">
              删除
            </el-button>
          </AuthPermission>
        </div>
        <div v-if="knowledgeBases.length === 0" class="kb-empty">暂无知识库，请先新建或确认检索服务已启动</div>
      </div>

      <div class="kb-content">
        <div v-if="activeKbId" class="chunk-config-bar">
          <span class="chunk-config-title">切块方案：</span>
          <el-select v-model="uploadChunkConfig.chunkStrategy" size="small" style="width: 185px">
            <el-option v-for="opt in CHUNK_STRATEGY_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
          </el-select>
          <el-input-number v-model="uploadChunkConfig.chunkSize" size="small" :min="150" :max="4000" :step="100" style="width: 110px" />
          <span class="chunk-config-unit">字 / 重叠</span>
          <el-input-number v-model="uploadChunkConfig.chunkOverlap" size="small" :min="0" :max="800" :step="20" style="width: 96px" />
          <el-input
            v-if="uploadChunkConfig.chunkStrategy === 'PARAGRAPH'"
            v-model="uploadChunkConfig.chunkDelimiter"
            size="small"
            placeholder="分隔符(默认空行)"
            style="width: 130px"
          />
          <el-select
            v-model="uploadChunkConfig.embeddingModelId"
            size="small"
            clearable
            placeholder="默认向量模型"
            style="width: 155px"
          >
            <el-option v-for="m in embeddingModels" :key="m.id" :label="m.display_name" :value="m.id" />
          </el-select>
          <AuthPermission perm="kb:manage">
            <el-button size="small" @click="handleSaveKbChunkConfig">保存默认</el-button>
          </AuthPermission>
          <div style="margin-left: auto; display: flex; gap: 6px; align-items: center">
            <el-button size="small" :icon="Refresh" @click="activeKbId && selectKb(activeKbId)">刷新</el-button>
            <AuthPermission :perm="['kb:manage', 'kb:create']">
              <input
                ref="kbFileInputRef"
                type="file"
                accept=".pdf,.docx,.xlsx,.pptx,.md,.txt,.html,.json,.csv,.yaml,.yml,.java,.py,.ts"
                style="display: none"
                @change="handleKbFileChange"
              />
              <el-button size="small" type="primary" :icon="Upload" :loading="kbUploading" @click="kbFileInputRef?.click()">
                上传文档并索引
              </el-button>
            </AuthPermission>
          </div>
        </div>

        <div v-if="activeKbId" class="kb-docs-table">
          <CudxTable
            :data="kbDocs"
            :loading="kbDocsLoading"
            :pagination="false"
            :show-search-actions="false"
            height="auto"
            row-key="id"
          >
            <el-table-column prop="file_name" label="文件名" min-width="200" show-overflow-tooltip />
            <el-table-column prop="file_type" label="类型" width="80" />
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <el-tooltip :disabled="!row.error_message" :content="row.error_message" placement="top">
                  <el-tag :type="parseStatusTagType(row.parse_status)" size="small">
                    {{ row.parse_status }}
                  </el-tag>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column prop="chunk_count" label="切片数" width="85" />
            <el-table-column label="上传时间" width="165">
              <template #default="{ row }">{{ formatDateTime(row.created_at) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="185">
              <template #default="{ row }">
                <el-button size="small" type="primary" link :icon="View" @click="chunkDrawerRef?.open(row)">
                  查看切片
                </el-button>
                <AuthPermission :perm="['kb:delete', 'kb:manage']">
                  <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteDoc(row)">
                    删除
                  </el-button>
                </AuthPermission>
              </template>
            </el-table-column>
          </CudxTable>
        </div>

        <div v-if="activeKbId" class="rag-test-box">
          <div class="rag-test-header">
            <h4 style="margin: 0">Hybrid RAG 召回与 Rerank 精排调试</h4>
            <div class="rag-test-controls">
              <el-switch v-model="ragEnableRerank" active-text="开启 Rerank 精排" />
              <el-input
                v-if="ragEnableRerank"
                v-model="ragRerankUrl"
                size="small"
                placeholder="默认 http://127.0.0.1:8082/rerank"
                style="width: 240px"
              />
              <el-select v-model="ragTestTopK" size="small" style="width: 90px">
                <el-option :value="3" label="Top 3" />
                <el-option :value="5" label="Top 5" />
                <el-option :value="8" label="Top 8" />
                <el-option :value="10" label="Top 10" />
              </el-select>
            </div>
          </div>
          <div style="display: flex; gap: 8px; margin: 12px 0">
            <el-input v-model="ragTestQuery" placeholder="输入测试问题验证向量 + 关键词 + Rerank 召回效果..." @keyup.enter="handleRagTest" />
            <el-button type="primary" :icon="Search" :loading="ragTesting" @click="handleRagTest">检索测试</el-button>
          </div>
          <div v-if="ragTestMetrics" class="rag-metrics-bar">
            <span>总耗时 <strong>{{ ragTestMetrics.totalMs }}ms</strong></span>
            <span>向量化 {{ ragTestMetrics.embedMs }}ms</span>
            <span>语义召回 {{ ragTestMetrics.vectorMs }}ms</span>
            <span>关键词 {{ ragTestMetrics.keywordMs }}ms</span>
            <span v-if="ragEnableRerank">Rerank {{ ragTestMetrics.rerankMs }}ms</span>
            <span v-if="ragTestMetrics.rerankMessage" :class="ragTestMetrics.rerankApplied ? 'metric-ok' : 'metric-warn'">
              {{ ragTestMetrics.rerankMessage }}
            </span>
          </div>
          <div v-for="r in ragTestResults" :key="r.id" class="rag-hit">
            <div class="rag-hit-head">
              <strong>{{ r.title }} <span class="rag-char-count">({{ r.charCount }} 字)</span></strong>
              <div class="rag-score-badges">
                <span v-if="r.chunkMode === 'PARENT_CHILD'" class="score-pill parent-tag">父子回溯</span>
                <span class="score-pill primary">综合 {{ formatPercent(r.score) }}</span>
                <span class="score-pill">语义 {{ formatPercent(r.vectorScore) }}</span>
                <span class="score-pill">RRF {{ formatPercent(r.rrfScore) }}</span>
                <span v-if="r.rerankScore !== null" class="score-pill rerank">Rerank {{ formatPercent(r.rerankScore) }}</span>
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
        </div>
      </div>
    </div>

    <ChunkDrawer ref="chunkDrawerRef" />
    <KbForm
      ref="kbFormRef"
      :chunk-strategy-options="CHUNK_STRATEGY_OPTIONS"
      :embedding-models="embeddingModels"
      :rerank-models="rerankModels"
      @created="handleKbCreated"
    />
  </CudxPage>
</template>

<style scoped>
.kb-grid { display: flex; gap: 20px; align-items: flex-start; }
.kb-sidebar { width: 260px; flex-shrink: 0; display: flex; flex-direction: column; gap: 8px; }
.kb-item { display: flex; align-items: center; justify-content: space-between; padding: 10px 12px; border-radius: 8px; border: 1px solid #e5e7eb; cursor: pointer; background: #fff; }
.kb-item.active { border-color: #409eff; background: #ecf5ff; }
.kb-name { font-weight: 600; font-size: 14px; color: #111827; }
.kb-meta { font-size: 12px; color: #6b7280; margin-top: 2px; }
.kb-empty { font-size: 13px; color: #9ca3af; padding: 16px 0; }
.kb-content { flex: 1; min-width: 0; }
.kb-docs-table { margin-bottom: 20px; }
.rag-test-box { padding: 14px; border-radius: 10px; background: #f8fafc; border: 1px solid #e2e8f0; }
.chunk-config-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; padding: 10px 12px; margin-bottom: 12px; border-radius: 8px; background: #f8fafc; border: 1px solid #e2e8f0; }
.chunk-config-title { font-size: 13px; font-weight: 600; color: #334155; }
.chunk-config-unit { font-size: 12px; color: #64748b; }
.rag-test-header { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 10px; }
.rag-test-controls { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.rag-metrics-bar { display: flex; flex-wrap: wrap; gap: 12px; padding: 6px 10px; margin-bottom: 10px; border-radius: 6px; background: #eff6ff; font-size: 12px; color: #334155; }
.metric-ok { color: #15803d; font-weight: 500; }
.metric-warn { color: #b45309; font-weight: 500; }
.rag-hit { padding: 10px 12px; border-radius: 8px; background: #fff; border: 1px solid #e5e7eb; margin-bottom: 8px; }
.rag-hit-head { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 12.5px; color: #334155; margin-bottom: 6px; }
.rag-char-count { font-weight: 400; color: #94a3b8; font-size: 12px; }
.rag-score-badges { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.score-pill { padding: 2px 7px; border-radius: 999px; font-size: 11.5px; background: #f1f5f9; color: #475569; }
.score-pill.primary { background: #dcfce7; color: #15803d; font-weight: 600; }
.score-pill.rerank { background: #ede9fe; color: #6d28d9; font-weight: 600; }
.score-pill.parent-tag { background: #fef3c7; color: #b45309; font-weight: 600; }
.matched-child-box { margin-bottom: 8px; padding: 6px 10px; border-radius: 6px; background: #fffbeb; border-left: 3px solid #f59e0b; font-size: 12px; color: #78350f; line-height: 1.5; }
.rag-hit-body { font-size: 13px; color: #475569; white-space: pre-wrap; word-break: break-word; line-height: 1.6; }
</style>
