<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Plus, View } from '@element-plus/icons-vue'
import { kbApi, type DocumentFile, type KnowledgeBase } from '../../../api/kb'
import { modelApi, type ModelDefinition } from '../../../api/model'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import AuthPermission from '../../../components/AuthPermission.vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import KbForm from './Form.vue'
import ChunkDrawer from './ChunkDrawer.vue'
import KbSidebar from './KbSidebar.vue'
import KbChunkConfigBar, { type KbChunkConfigState } from './KbChunkConfigBar.vue'
import KbRagDebugPanel from './KbRagDebugPanel.vue'

defineOptions({ name: 'KnowledgeBaseView' })

const CHUNK_STRATEGY_OPTIONS = [
  { label: '结构感知语义分块（推荐）', value: 'RECURSIVE' },
  { label: '父子分块（小块检索·大块召回）', value: 'PARENT_CHILD' },
  { label: 'Markdown 标题结构分块', value: 'MARKDOWN' },
  { label: '段落 / 自定义分隔符', value: 'PARAGRAPH' },
  { label: '固定字符滑窗', value: 'FIXED' }
]

const knowledgeBases = ref<KnowledgeBase[]>([])
const activeKbId = shallowRef<string | null>(null)
const kbDocs = ref<DocumentFile[]>([])
const kbDocsLoading = shallowRef(false)
const kbUploading = shallowRef(false)
const allModels = ref<ModelDefinition[]>([])
const embeddingModels = computed(() => allModels.value.filter((m) => m.model_type === 'EMBEDDING' && m.enabled))
const rerankModels = computed(() => allModels.value.filter((m) => m.model_type === 'RERANK' && m.enabled))
const kbFormRef = ref<InstanceType<typeof KbForm> | null>(null)
const chunkDrawerRef = ref<InstanceType<typeof ChunkDrawer> | null>(null)
let pollTimer: ReturnType<typeof setInterval> | null = null

const uploadChunkConfig = reactive<KbChunkConfigState>({
  embeddingModelId: '',
  rerankModelId: '',
  chunkStrategy: 'RECURSIVE',
  chunkDelimiter: '',
  chunkSize: 800,
  chunkOverlap: 120,
  enableContextPrefix: true,
  preserveTableHeader: true,
  stripPdfHeaderFooter: true,
  vectorWeight: 0.65,
  minScoreThreshold: 0,
  adjacentWindow: 0,
  defaultEnableRerank: false
})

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
    const ing = target.ingestion_config || {}
    const ret = target.retrieval_config || {}
    uploadChunkConfig.embeddingModelId = target.embedding_model_id || ''
    uploadChunkConfig.rerankModelId = target.rerank_model_id || ''
    uploadChunkConfig.chunkStrategy = target.chunk_strategy || 'RECURSIVE'
    uploadChunkConfig.chunkDelimiter = target.chunk_delimiter || ''
    uploadChunkConfig.chunkSize = target.chunk_size || 800
    uploadChunkConfig.chunkOverlap = target.chunk_overlap ?? 120
    uploadChunkConfig.enableContextPrefix = ing.enableContextPrefix ?? true
    uploadChunkConfig.preserveTableHeader = ing.preserveTableHeader ?? true
    uploadChunkConfig.stripPdfHeaderFooter = ing.stripPdfHeaderFooter ?? true
    uploadChunkConfig.vectorWeight = ret.vectorWeight ?? 0.65
    uploadChunkConfig.minScoreThreshold = ret.minScoreThreshold ?? 0
    uploadChunkConfig.adjacentWindow = ret.adjacentWindow ?? 0
    uploadChunkConfig.defaultEnableRerank = ret.enableRerank ?? false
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
    const vectorWeight = Number(uploadChunkConfig.vectorWeight.toFixed(2))
    const keywordWeight = Number((1 - vectorWeight).toFixed(2))
    await kbApi.updateKbConfig(activeKbId.value, {
      embeddingModelId: uploadChunkConfig.embeddingModelId || null,
      rerankModelId: uploadChunkConfig.rerankModelId || null,
      chunkStrategy: uploadChunkConfig.chunkStrategy,
      chunkDelimiter: uploadChunkConfig.chunkDelimiter,
      chunkSize: uploadChunkConfig.chunkSize,
      chunkOverlap: uploadChunkConfig.chunkOverlap,
      ingestionConfig: {
        parseMode: 'STANDARD',
        enableContextPrefix: uploadChunkConfig.enableContextPrefix,
        preserveTableHeader: uploadChunkConfig.preserveTableHeader,
        stripPdfHeaderFooter: uploadChunkConfig.stripPdfHeaderFooter
      },
      retrievalConfig: {
        vectorWeight,
        keywordWeight,
        minScoreThreshold: uploadChunkConfig.minScoreThreshold,
        adjacentWindow: uploadChunkConfig.adjacentWindow,
        enableRerank: uploadChunkConfig.defaultEnableRerank
      }
    })
    await refreshKbs()
    ElMessage.success('知识库解析、切块与检索默认配置已保存')
  } catch (err: unknown) {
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
  } catch (err: unknown) {
    if (err !== 'cancel') showApiError(err, '删除知识库失败')
  }
}

async function handleUploadDoc(file: File) {
  if (!activeKbId.value) return
  kbUploading.value = true
  try {
    const res = await kbApi.uploadDoc(file, activeKbId.value, null, {
      chunkStrategy: uploadChunkConfig.chunkStrategy,
      chunkSize: uploadChunkConfig.chunkSize,
      chunkOverlap: uploadChunkConfig.chunkOverlap,
      chunkDelimiter: uploadChunkConfig.chunkDelimiter
    })
    if (res.parseStatus === 'PENDING' || res.parseStatus === 'PARSING') {
      ElMessage.success(`「${res.fileName}」已加入异步解析队列，系统正在后台结构化解析与建索`)
    } else {
      ElMessage.success(
        `已索引「${res.fileName}」[${res.chunkStrategy || uploadChunkConfig.chunkStrategy}]：${res.chunkCount} 切片（${res.elapsedMs ?? 0}ms）`
      )
    }
    await Promise.all([refreshKbs(), selectKb(activeKbId.value)])
  } catch (err: unknown) {
    showApiError(err, '文档上传失败')
  } finally {
    kbUploading.value = false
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
  } catch (err: unknown) {
    if (err !== 'cancel') showApiError(err, '删除文档失败')
  }
}

function parseStatusTagType(status?: string) {
  if (status === 'READY') return 'success'
  if (status === 'FAILED') return 'danger'
  return 'warning'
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
  } catch (e: unknown) {
    showApiError(e, '加载知识库失败')
  }
})

onBeforeUnmount(stopPoll)
</script>

<template>
  <CudxPage scrollable title="私有化知识库（结构化解析 · 多语言混合检索 · 动态精排）">
    <template #actions>
      <AuthPermission :perm="['kb:create', 'kb:manage']">
        <el-button type="primary" :icon="Plus" @click="kbFormRef?.openCreate()">新建知识库</el-button>
      </AuthPermission>
    </template>

    <div class="kb-grid">
      <KbSidebar
        :knowledge-bases="knowledgeBases"
        :active-kb-id="activeKbId"
        @select="selectKb"
        @delete="handleDeleteKb"
      />

      <div v-if="activeKbId" class="kb-content">
        <KbChunkConfigBar
          :config="uploadChunkConfig"
          :chunk-strategy-options="CHUNK_STRATEGY_OPTIONS"
          :embedding-models="embeddingModels"
          :rerank-models="rerankModels"
          :uploading="kbUploading"
          @save="handleSaveKbChunkConfig"
          @refresh="activeKbId && selectKb(activeKbId)"
          @upload-file="handleUploadDoc"
        />

        <div class="kb-docs-table">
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

        <KbRagDebugPanel
          :active-kb-id="activeKbId"
          :default-vector-weight="uploadChunkConfig.vectorWeight"
          :default-min-score-threshold="uploadChunkConfig.minScoreThreshold"
          :default-adjacent-window="uploadChunkConfig.adjacentWindow"
          :default-enable-rerank="uploadChunkConfig.defaultEnableRerank"
        />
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
.kb-grid {
  display: flex;
  gap: 20px;
  align-items: flex-start;
}

.kb-content {
  flex: 1;
  min-width: 0;
}

.kb-docs-table {
  margin-bottom: 20px;
}
</style>
