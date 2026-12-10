<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  kbApi,
  type DocumentChunkItem,
  type DocumentFile,
  type KnowledgeBase,
  type RagDebugHit,
  type RagDebugResponse
} from '../../api/kb'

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
const kbDialogVisible = ref(false)
const kbForm = reactive({
  name: '',
  description: '',
  chunkStrategy: 'RECURSIVE',
  chunkDelimiter: '',
  chunkSize: 800,
  chunkOverlap: 120
})
const uploadChunkConfig = reactive({
  chunkStrategy: 'RECURSIVE',
  chunkDelimiter: '',
  chunkSize: 800,
  chunkOverlap: 120
})
const kbUploading = ref(false)
const kbFileInputRef = ref<HTMLInputElement | null>(null)

const chunkDrawerVisible = ref(false)
const chunkDrawerTitle = ref('')
const chunkDrawerLoading = ref(false)
const docChunks = ref<DocumentChunkItem[]>([])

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

async function selectKb(id: string) {
  activeKbId.value = id
  const target = knowledgeBases.value.find((k) => k.id === id)
  if (target) {
    uploadChunkConfig.chunkStrategy = target.chunk_strategy || 'RECURSIVE'
    uploadChunkConfig.chunkDelimiter = target.chunk_delimiter || ''
    uploadChunkConfig.chunkSize = target.chunk_size || 800
    uploadChunkConfig.chunkOverlap = target.chunk_overlap ?? 120
  }
  kbDocs.value = await kbApi.listKbDocs(id)
}

async function handleCreateKb() {
  if (!kbForm.name.trim()) return ElMessage.warning('请输入知识库名称')
  const created = await kbApi.createKb({
    name: kbForm.name.trim(),
    description: kbForm.description.trim(),
    chunkStrategy: kbForm.chunkStrategy,
    chunkDelimiter: kbForm.chunkDelimiter,
    chunkSize: kbForm.chunkSize,
    chunkOverlap: kbForm.chunkOverlap
  })
  kbForm.name = ''
  kbForm.description = ''
  kbDialogVisible.value = false
  await refreshKbs()
  await selectKb(created.id)
  ElMessage.success('知识库已创建')
}

async function handleSaveKbChunkConfig() {
  if (!activeKbId.value) return
  await kbApi.updateKbConfig(activeKbId.value, { ...uploadChunkConfig })
  await refreshKbs()
  ElMessage.success('默认切块方案已保存（对后续上传文档生效）')
}

async function handleDeleteKb(id: string) {
  await kbApi.deleteKb(id)
  if (activeKbId.value === id) {
    activeKbId.value = null
    kbDocs.value = []
  }
  await refreshKbs()
  ElMessage.success('知识库已删除')
}

async function handleKbFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file || !activeKbId.value) return
  kbUploading.value = true
  try {
    const res = await kbApi.uploadDoc(file, activeKbId.value, null, { ...uploadChunkConfig })
    ElMessage.success(
      `已索引「${res.fileName}」[${res.chunkStrategy || uploadChunkConfig.chunkStrategy}]：${res.chunkCount} 切片（${res.elapsedMs ?? 0}ms）`
    )
    await Promise.all([refreshKbs(), selectKb(activeKbId.value)])
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    kbUploading.value = false
    input.value = ''
  }
}

async function handleViewDocChunks(doc: DocumentFile) {
  chunkDrawerTitle.value = `${doc.file_name}（共 ${doc.chunk_count} 个切片）`
  chunkDrawerVisible.value = true
  chunkDrawerLoading.value = true
  docChunks.value = []
  try {
    docChunks.value = await kbApi.listDocChunks(doc.id)
  } catch (err: any) {
    ElMessage.error(`加载切片失败: ${err.message}`)
  } finally {
    chunkDrawerLoading.value = false
  }
}

async function handleDeleteDoc(docId: string) {
  await kbApi.deleteDoc(docId)
  if (activeKbId.value) {
    await Promise.all([refreshKbs(), selectKb(activeKbId.value)])
  }
  ElMessage.success('文档已删除')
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
    ElMessage.error(`检索失败: ${err.message}`)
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
    await refreshKbs()
    if (knowledgeBases.value.length > 0) {
      await selectKb(knowledgeBases.value[0].id)
    }
  } catch (e: any) {
    ElMessage.warning(`加载知识库失败: ${e.message}`)
  }
})
</script>

<template>
  <main class="models-main">
    <div class="page-header-bar">
      <h2 style="margin: 0">私有化知识库（Hybrid RAG：pgvector + 全文混合检索 + Rerank）</h2>
      <AuthPermission :perm="['kb:create', 'kb:manage']">
        <el-button type="primary" @click="kbDialogVisible = true">+ 新建知识库</el-button>
      </AuthPermission>
    </div>

    <el-dialog v-model="kbDialogVisible" title="新建知识库" width="480px">
      <el-form :model="kbForm" label-width="96px">
        <el-form-item label="知识库名称" required>
          <el-input v-model="kbForm.name" placeholder="如 产品文档 / 技术规范" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="kbForm.description" placeholder="可选，简要说明知识库用途" />
        </el-form-item>
        <el-form-item label="切块方案">
          <el-select v-model="kbForm.chunkStrategy" style="width: 100%">
            <el-option v-for="opt in CHUNK_STRATEGY_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="块大小">
          <el-input-number v-model="kbForm.chunkSize" :min="150" :max="4000" :step="100" style="width: 160px" />
        </el-form-item>
        <el-form-item label="重叠字符">
          <el-input-number v-model="kbForm.chunkOverlap" :min="0" :max="800" :step="20" style="width: 160px" />
        </el-form-item>
        <el-form-item v-if="kbForm.chunkStrategy === 'PARAGRAPH'" label="自定义分隔符">
          <el-input v-model="kbForm.chunkDelimiter" placeholder="默认空行，如 ---" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="kbDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="handleCreateKb">创建</el-button>
      </template>
    </el-dialog>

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
            <el-button size="small" type="danger" text @click.stop="handleDeleteKb(kb.id)">删除</el-button>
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
          <el-button size="small" @click="handleSaveKbChunkConfig">保存默认</el-button>
          <div style="margin-left: auto">
            <input ref="kbFileInputRef" type="file" accept=".pdf,.md,.txt,.html,.json,.csv,.yaml,.yml,.java,.py,.ts" style="display: none" @change="handleKbFileChange" />
            <el-button size="small" type="primary" :loading="kbUploading" @click="kbFileInputRef?.click()">上传文档并索引</el-button>
          </div>
        </div>

        <el-table v-if="activeKbId" :data="kbDocs" border style="margin-bottom: 20px">
          <el-table-column prop="file_name" label="文件名" />
          <el-table-column prop="file_type" label="类型" width="80" />
          <el-table-column prop="parse_status" label="状态" width="90" />
          <el-table-column prop="chunk_count" label="切片数" width="85" />
          <el-table-column label="操作" width="160">
            <template #default="{ row }">
              <el-button size="small" type="primary" text @click="handleViewDocChunks(row)">查看切片</el-button>
              <el-button size="small" type="danger" text @click="handleDeleteDoc(row.id)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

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
            <el-button type="primary" :loading="ragTesting" @click="handleRagTest">检索测试</el-button>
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
                <el-button size="small" type="primary" text @click="expandedHitIds[r.id] = !expandedHitIds[r.id]">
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

    <el-drawer v-model="chunkDrawerVisible" :title="chunkDrawerTitle" size="50%">
      <div v-if="chunkDrawerLoading" style="color: #64748b">正在加载切片详情...</div>
      <div v-else-if="docChunks.length === 0" style="color: #94a3b8">该文档暂无切片</div>
      <div v-else class="chunk-drawer-list">
        <div v-for="c in docChunks" :key="c.id" class="chunk-card">
          <div class="chunk-card-head">
            <strong>
              切片 #{{ c.chunk_index + 1 }}
              <span v-if="c.chunk_mode === 'PARENT_CHILD' && c.parent_index !== null && c.parent_index !== undefined" class="score-pill parent-tag" style="margin-left: 6px">
                所属父块 #{{ c.parent_index + 1 }}
              </span>
            </strong>
            <div style="display: flex; gap: 8px; align-items: center">
              <span class="score-pill">{{ c.char_count }} 字</span>
              <span class="score-pill" :class="c.has_embedding ? 'primary' : ''">{{ c.has_embedding ? '已向量化' : '仅全文索引' }}</span>
            </div>
          </div>
          <div class="chunk-card-body">{{ c.content }}</div>
          <details v-if="c.chunk_mode === 'PARENT_CHILD' && c.parent_content" class="parent-preview">
            <summary>查看所属父块全文（{{ c.parent_content.length }} 字）</summary>
            <div class="parent-preview-body">{{ c.parent_content }}</div>
          </details>
        </div>
      </div>
    </el-drawer>
  </main>
</template>

<style scoped>
.models-main { flex: 1; min-height: 0; max-height: calc(100% - 32px); margin: 16px; padding: 20px 24px; background: #ffffff; border-radius: 4px; box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06); display: flex; flex-direction: column; overflow-y: auto; overflow-x: hidden; }
.page-header-bar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; flex-shrink: 0; }
.kb-grid { display: flex; gap: 20px; align-items: flex-start; }
.kb-sidebar { width: 260px; flex-shrink: 0; display: flex; flex-direction: column; gap: 8px; }
.kb-item { display: flex; align-items: center; justify-content: space-between; padding: 10px 12px; border-radius: 8px; border: 1px solid #e5e7eb; cursor: pointer; background: #fff; }
.kb-item.active { border-color: #409eff; background: #ecf5ff; }
.kb-name { font-weight: 600; font-size: 14px; color: #111827; }
.kb-meta { font-size: 12px; color: #6b7280; margin-top: 2px; }
.kb-empty { font-size: 13px; color: #9ca3af; padding: 16px 0; }
.kb-content { flex: 1; min-width: 0; }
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
.parent-preview { margin-top: 8px; font-size: 12px; color: #475569; }
.parent-preview summary { cursor: pointer; color: #2563eb; font-weight: 500; user-select: none; }
.parent-preview-body { margin-top: 6px; padding: 8px 10px; border-radius: 6px; background: #ffffff; border: 1px solid #e2e8f0; white-space: pre-wrap; line-height: 1.6; }
.rag-hit-body { font-size: 13px; color: #475569; white-space: pre-wrap; word-break: break-word; line-height: 1.6; }
.chunk-drawer-list { display: flex; flex-direction: column; gap: 10px; }
.chunk-card { padding: 12px; border-radius: 8px; border: 1px solid #e2e8f0; background: #f8fafc; }
.chunk-card-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; font-size: 13px; color: #1e293b; }
.chunk-card-body { font-size: 13px; color: #334155; white-space: pre-wrap; word-break: break-word; line-height: 1.65; }
</style>
