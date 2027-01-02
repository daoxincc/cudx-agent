<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Document, Plus, Refresh, Search, Setting } from '@element-plus/icons-vue'
import { kbApi, type DocumentFile, type KnowledgeBase } from '@/api/kb'
import { modelApi, type ModelDefinition } from '@/api/model'
import { showApiError } from '@/utils/http'
import { withFallback } from '@/utils/errorLog'
import { useDict } from '@/composables/useDict'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import CudxFilePreview from '@/components/CudxFilePreview.vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxSplitLayout from '@/components/CudxSplitLayout.vue'
import KbForm from './Form.vue'
import ChunkDrawer from './ChunkDrawer.vue'
import KbSidebar from './KbSidebar.vue'
import KbDocumentPanel from './KbDocumentPanel.vue'
import KbStrategyConfigPanel, { type KbChunkConfigState } from './KbStrategyConfigPanel.vue'
import KbRagDebugPanel from './KbRagDebugPanel.vue'

defineOptions({ name: 'KbView' })

const { t } = useI18n()
useDict('kb_chunk_strategy')

const knowledgeBases = ref<KnowledgeBase[]>([])
const kbsLoading = shallowRef(false)
const activeKbId = shallowRef<string | null>(null)
const activeTab = shallowRef<'docs' | 'debug' | 'config'>('docs')
const savingConfig = shallowRef(false)
const allModels = ref<ModelDefinition[]>([])

const embeddingModels = computed(() => allModels.value.filter((m) => m.model_type === 'EMBEDDING' && m.enabled))
const rerankModels = computed(() => allModels.value.filter((m) => m.model_type === 'RERANK' && m.enabled))
const chatModels = computed(() => allModels.value.filter((m) => m.model_type === 'CHAT' && m.enabled))
const activeKb = computed(() => knowledgeBases.value.find((k) => k.id === activeKbId.value) || null)

const kbFormRef = ref<InstanceType<typeof KbForm> | null>(null)
const chunkDrawerRef = ref<InstanceType<typeof ChunkDrawer> | null>(null)
const filePreviewRef = ref<InstanceType<typeof CudxFilePreview> | null>(null)
const docPanelRef = ref<InstanceType<typeof KbDocumentPanel> | null>(null)

const chunkConfig = reactive<KbChunkConfigState>({
  embeddingModelId: '',
  rerankModelId: '',
  parseMode: 'STANDARD',
  visionModelId: '',
  visionMaxPages: undefined,
  visionRenderDpi: undefined,
  maxTableRowsPerChunk: undefined,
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
  defaultEnableRerank: false,
  defaultTopK: 5,
  rerankTopN: 20,
  maxChunksPerDoc: 1
})

function syncConfigFromKb(target: KnowledgeBase) {
  const ing = target.ingestion_config || {}
  const ret = target.retrieval_config || {}
  chunkConfig.embeddingModelId = target.embedding_model_id || ''
  chunkConfig.rerankModelId = target.rerank_model_id || ''
  chunkConfig.parseMode = ing.parseMode || 'STANDARD'
  chunkConfig.visionModelId = ing.visionModelId || ''
  chunkConfig.visionMaxPages = ing.visionMaxPages && ing.visionMaxPages > 0 ? ing.visionMaxPages : undefined
  chunkConfig.visionRenderDpi = ing.visionRenderDpi && ing.visionRenderDpi >= 72 ? ing.visionRenderDpi : undefined
  chunkConfig.maxTableRowsPerChunk =
    ing.maxTableRowsPerChunk && ing.maxTableRowsPerChunk > 0 ? ing.maxTableRowsPerChunk : undefined
  chunkConfig.chunkStrategy = target.chunk_strategy || 'RECURSIVE'
  chunkConfig.chunkDelimiter = target.chunk_delimiter || ''
  chunkConfig.chunkSize = target.chunk_size || 800
  chunkConfig.chunkOverlap = target.chunk_overlap ?? 120
  chunkConfig.enableContextPrefix = ing.enableContextPrefix ?? true
  chunkConfig.preserveTableHeader = ing.preserveTableHeader ?? true
  chunkConfig.stripPdfHeaderFooter = ing.stripPdfHeaderFooter ?? true
  chunkConfig.vectorWeight = ret.vectorWeight ?? 0.65
  chunkConfig.minScoreThreshold = ret.minScoreThreshold ?? 0
  chunkConfig.adjacentWindow = ret.adjacentWindow ?? 0
  chunkConfig.defaultEnableRerank = ret.enableRerank ?? false
  chunkConfig.defaultTopK = ret.defaultTopK ?? 5
  chunkConfig.rerankTopN = ret.rerankTopN ?? 20
  chunkConfig.maxChunksPerDoc = ret.maxChunksPerDoc ?? 1
}

async function refreshKbs() {
  kbsLoading.value = true
  try {
    knowledgeBases.value = await kbApi.listKbs()
    if (activeKbId.value) {
      const target = knowledgeBases.value.find((k) => k.id === activeKbId.value)
      if (!target) {
        activeKbId.value = knowledgeBases.value[0]?.id ?? null
      }
    }
  } finally {
    kbsLoading.value = false
  }
}

function selectKb(id: string) {
  activeKbId.value = id
  const target = knowledgeBases.value.find((k) => k.id === id)
  if (target) {
    syncConfigFromKb(target)
  }
}

async function handleKbCreated(id: string) {
  await refreshKbs()
  selectKb(id)
  activeTab.value = 'docs'
}

async function handleSaveKbChunkConfig() {
  if (!activeKbId.value || savingConfig.value) return
  savingConfig.value = true
  try {
    const vectorWeight = Number(chunkConfig.vectorWeight.toFixed(2))
    const keywordWeight = Number((1 - vectorWeight).toFixed(2))
    await kbApi.updateKbConfig(activeKbId.value, {
      embeddingModelId: chunkConfig.embeddingModelId || null,
      rerankModelId: chunkConfig.rerankModelId || null,
      chunkStrategy: chunkConfig.chunkStrategy,
      chunkDelimiter: chunkConfig.chunkDelimiter,
      chunkSize: chunkConfig.chunkSize,
      chunkOverlap: chunkConfig.chunkOverlap,
      ingestionConfig: {
        parseMode: chunkConfig.parseMode || 'STANDARD',
        enableContextPrefix: chunkConfig.enableContextPrefix,
        preserveTableHeader: chunkConfig.preserveTableHeader,
        stripPdfHeaderFooter: chunkConfig.stripPdfHeaderFooter,
        visionModelId: chunkConfig.parseMode !== 'STANDARD' ? chunkConfig.visionModelId || null : null,
        visionMaxPages: chunkConfig.parseMode !== 'STANDARD' ? chunkConfig.visionMaxPages ?? null : null,
        visionRenderDpi: chunkConfig.parseMode !== 'STANDARD' ? chunkConfig.visionRenderDpi ?? null : null,
        maxTableRowsPerChunk: chunkConfig.maxTableRowsPerChunk ?? null
      },
      retrievalConfig: {
        vectorWeight,
        keywordWeight,
        minScoreThreshold: chunkConfig.minScoreThreshold,
        adjacentWindow: chunkConfig.adjacentWindow,
        enableRerank: chunkConfig.defaultEnableRerank,
        defaultTopK: chunkConfig.defaultTopK,
        rerankTopN: chunkConfig.rerankTopN,
        maxChunksPerDoc: chunkConfig.maxChunksPerDoc
      }
    })
    await refreshKbs()
    // 知识库解析、切块与检索默认配置已保存
    ElMessage.success(t('knowledge.base.configSaved'))
  } catch (err: unknown) {
    // 保存配置失败
    showApiError(err, t('knowledge.base.saveConfigFailed'))
  } finally {
    savingConfig.value = false
  }
}

async function handleDeleteKb(id: string) {
  const target = knowledgeBases.value.find((k) => k.id === id)
  try {
    await ElMessageBox.confirm(
      // 确认删除知识库「{name}」及其全部文档和切片吗？
      t('knowledge.base.deleteKbConfirm', { name: target?.name || id }),
      // 删除确认
      t('knowledge.base.deleteConfirmTitle'),
      {
        type: 'warning',
        // 确定删除
        confirmButtonText: t('knowledge.base.confirmDelete'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    await kbApi.deleteKb(id)
    if (activeKbId.value === id) {
      activeKbId.value = null
    }
    await refreshKbs()
    if (!activeKbId.value && knowledgeBases.value.length > 0) {
      selectKb(knowledgeBases.value[0].id)
    }
    // 知识库已删除
    ElMessage.success(t('knowledge.base.kbDeleted'))
  } catch (err: unknown) {
    if (err !== 'cancel' && err !== 'close') {
      // 删除知识库失败
      showApiError(err, t('knowledge.base.deleteKbFailed'))
    }
  }
}

function handleViewChunks(doc: DocumentFile) {
  chunkDrawerRef.value?.open(doc)
}

function handlePreviewDoc(doc: DocumentFile) {
  if (!doc.file_object_id) {
    // 该文档为早期导入记录，暂未关联原文件
    ElMessage.info(t('knowledge.base.legacyDocNoSourceFile'))
    return
  }
  filePreviewRef.value?.open({
    fileId: doc.file_object_id,
    fileName: doc.file_name,
    extension: doc.file_type,
    sizeBytes: doc.file_size
  })
}

async function handleRefreshAll() {
  try {
    await refreshKbs()
    if (activeKbId.value && activeTab.value === 'docs') {
      await docPanelRef.value?.reload(false)
    }
  } catch (err: unknown) {
    // 刷新知识库失败
    showApiError(err, t('knowledge.base.refreshKbFailed'))
  }
}

onMounted(async () => {
  try {
    const [, mList] = await Promise.all([
      refreshKbs(),
      withFallback(modelApi.listModels(), [] as ModelDefinition[], 'KbView.listModels')
    ])
    allModels.value = mList
    if (knowledgeBases.value.length > 0) {
      selectKb(knowledgeBases.value[0].id)
    }
  } catch (e: unknown) {
    // 加载知识库失败
    showApiError(e, t('knowledge.base.loadKbFailed'))
  }
})
</script>

<template>
  <!-- 知识库管理 / 上传企业文档自动解析切片与向量化，支持检索调试、在线预览与分享 -->
  <CudxPage :title="t('pages.kb.title')" :subtitle="t('pages.kb.subtitle')">
    <template #actions>
      <!-- 刷新 -->
      <el-button :icon="Refresh" @click="handleRefreshAll">{{ t('common.refresh') }}</el-button>
      <AuthPermission :perm="['kb:create', 'kb:manage']">
        <!-- 新建知识库 -->
        <el-button type="primary" :icon="Plus" @click="kbFormRef?.openCreate()">{{ t('knowledge.base.createKb') }}</el-button>
      </AuthPermission>
    </template>

    <CudxSplitLayout main-card :main-empty="!activeKb">
      <template #aside>
        <KbSidebar
          :knowledge-bases="knowledgeBases"
          :loading="kbsLoading"
          :active-kb-id="activeKbId"
          @select="selectKb"
          @delete="handleDeleteKb"
        />
      </template>

      <template v-if="activeKb">
        <div class="kb-summary-bar">
          <div class="kb-summary-info">
            <div class="kb-summary-title-row">
              <h3 class="kb-summary-name">{{ activeKb.name }}</h3>
              <BizDictTag
                code="kb_chunk_strategy"
                :value="activeKb.chunk_strategy || 'RECURSIVE'"
                effect="plain"
              />
              <el-tag v-if="activeKb.embedding_dim" size="small" effect="plain" type="info">
                <!-- {dim} 维向量 -->
                {{ t('knowledge.base.embeddingDimTag', { dim: activeKb.embedding_dim }) }}
              </el-tag>
            </div>
            <p v-if="activeKb.description" class="kb-summary-desc">{{ activeKb.description }}</p>
          </div>
          <div class="kb-summary-metrics">
            <div class="kb-metric-pill">
              <!-- 文档总数 -->
              <span class="kb-metric-label">{{ t('knowledge.base.totalDocs') }}</span>
              <strong class="kb-metric-val">{{ activeKb.doc_count }}</strong>
            </div>
            <div class="kb-metric-pill">
              <!-- 切片总数 -->
              <span class="kb-metric-label">{{ t('knowledge.base.totalChunks') }}</span>
              <strong class="kb-metric-val">{{ activeKb.total_chunks }}</strong>
            </div>
            <div class="kb-metric-pill">
              <!-- 切块规格 -->
              <span class="kb-metric-label">{{ t('knowledge.base.chunkSpec') }}</span>
              <strong class="kb-metric-val">{{ chunkConfig.chunkSize }} / {{ chunkConfig.chunkOverlap }}</strong>
            </div>
          </div>
        </div>

        <el-tabs v-model="activeTab" class="kb-tabs">
          <el-tab-pane name="docs">
            <template #label>
              <span class="kb-tab-label">
                <el-icon><Document /></el-icon>
                <!-- 文档管理 -->
                <span>{{ t('knowledge.base.tabDocs') }}</span>
              </span>
            </template>
            <KbDocumentPanel
              ref="docPanelRef"
              :kb-id="activeKb.id"
              :chunk-config="chunkConfig"
              @view-chunks="handleViewChunks"
              @preview-doc="handlePreviewDoc"
              @stats-changed="refreshKbs"
            />
          </el-tab-pane>

          <el-tab-pane name="debug">
            <template #label>
              <span class="kb-tab-label">
                <el-icon><Search /></el-icon>
                <!-- 检索调试 -->
                <span>{{ t('knowledge.base.tabDebug') }}</span>
              </span>
            </template>
            <KbRagDebugPanel
              :active-kb-id="activeKb.id"
              :default-vector-weight="chunkConfig.vectorWeight"
              :default-min-score-threshold="chunkConfig.minScoreThreshold"
              :default-adjacent-window="chunkConfig.adjacentWindow"
              :default-enable-rerank="chunkConfig.defaultEnableRerank"
            />
          </el-tab-pane>

          <el-tab-pane name="config">
            <template #label>
              <span class="kb-tab-label">
                <el-icon><Setting /></el-icon>
                <!-- 策略与模型配置 -->
                <span>{{ t('knowledge.base.tabConfig') }}</span>
              </span>
            </template>
            <KbStrategyConfigPanel
              :config="chunkConfig"
              :embedding-models="embeddingModels"
              :rerank-models="rerankModels"
              :chat-models="chatModels"
              :saving="savingConfig"
              @save="handleSaveKbChunkConfig"
            />
          </el-tab-pane>
        </el-tabs>
      </template>

      <!-- 请从左侧选择一个知识库，或点击右上角「新建知识库」开始使用 -->
      <el-empty v-else :description="t('knowledge.base.emptySelectKb')" :image-size="80" />
    </CudxSplitLayout>

    <ChunkDrawer ref="chunkDrawerRef" />
    <CudxFilePreview ref="filePreviewRef" />
    <KbForm
      ref="kbFormRef"
      :embedding-models="embeddingModels"
      :rerank-models="rerankModels"
      :chat-models="chatModels"
      @created="handleKbCreated"
    />
  </CudxPage>
</template>

<style scoped>
.kb-summary-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--cudx-border-lighter);
  flex-shrink: 0;
  flex-wrap: wrap;
}

.kb-summary-info {
  min-width: 0;
  flex: 1;
}

.kb-summary-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.kb-summary-name {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--cudx-text-primary);
}

.kb-summary-desc {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--cudx-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.kb-summary-metrics {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.kb-metric-pill {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  padding: 5px 12px;
  border-radius: 8px;
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  min-width: 78px;
}

.kb-metric-label {
  font-size: 11px;
  color: var(--cudx-text-muted);
}

.kb-metric-val {
  font-size: 14px;
  font-weight: 600;
  color: var(--cudx-text-primary);
  font-variant-numeric: tabular-nums;
}

.kb-tabs {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  margin-top: 6px;
  overflow: hidden;
}

.kb-tabs :deep(.el-tabs__header) {
  margin-bottom: 12px;
  flex-shrink: 0;
}

.kb-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.kb-tabs :deep(.el-tab-pane) {
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.kb-tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
</style>
