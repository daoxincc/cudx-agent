<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import CudxDrawer from '@/components/CudxDrawer.vue'
import { kbApi, type DocumentChunkItem, type DocumentFile } from '@/api/kb'
import { showApiError } from '@/utils/http'

const { t } = useI18n()

const visible = ref(false)
const title = ref('')
const loading = ref(false)
const chunks = ref<DocumentChunkItem[]>([])
const highlightChunkId = ref<string | null>(null)

async function openByDocId(docId: string, docName: string, targetChunkId?: string | null, chunkCount?: number) {
  title.value =
    chunkCount !== undefined
      // {name}（共 {count} 个切片）
      ? t('knowledge.base.chunkDrawerTitleWithCount', { name: docName, count: chunkCount })
      // {name} - 切片详情
      : t('knowledge.base.chunkDrawerTitle', { name: docName })
  highlightChunkId.value = targetChunkId || null
  visible.value = true
  loading.value = true
  chunks.value = []
  try {
    const list = await kbApi.listDocChunks(docId)
    chunks.value = list
    if (chunkCount === undefined) {
      // {name}（共 {count} 个切片）
      title.value = t('knowledge.base.chunkDrawerTitleWithCount', { name: docName, count: list.length })
    }
    if (highlightChunkId.value) {
      await nextTick()
      const el = document.querySelector(`[data-chunk-id="${highlightChunkId.value}"]`)
      if (el instanceof HTMLElement) {
        el.scrollIntoView({ behavior: 'smooth', block: 'center' })
      }
    }
  } catch (err: any) {
    // 加载切片失败
    showApiError(err, t('knowledge.base.loadChunksFailed'))
  } finally {
    loading.value = false
  }
}

async function open(doc: DocumentFile) {
  await openByDocId(doc.id, doc.file_name, null, doc.chunk_count)
}

defineExpose({ open, openByDocId })
</script>

<template>
  <CudxDrawer v-model="visible" :title="title" size="52%">
    <!-- 正在加载切片详情... -->
    <div v-if="loading" style="color: #64748b">{{ t('knowledge.base.loadingChunks') }}</div>
    <!-- 该文档暂无切片 -->
    <div v-else-if="chunks.length === 0" style="color: #94a3b8">{{ t('knowledge.base.noChunks') }}</div>
    <div v-else class="chunk-drawer-list">
      <div
        v-for="c in chunks"
        :key="c.id"
        :data-chunk-id="c.id"
        class="chunk-card"
        :class="{ 'is-highlighted': highlightChunkId && c.id === highlightChunkId }"
      >
        <div class="chunk-card-head">
          <div class="chunk-title-row">
            <!-- 切片 #{index} -->
            <strong>{{ t('knowledge.base.chunkIndexTitle', { index: c.chunk_index + 1 }) }}</strong>
            <el-tag v-if="highlightChunkId && c.id === highlightChunkId" size="small" type="primary" effect="dark">
              <!-- 当前命中切片 -->
              {{ t('knowledge.base.currentMatchedChunk') }}
            </el-tag>
            <span v-if="c.page_no" class="score-pill page-tag">P{{ c.page_no }}</span>
            <span
              v-if="c.chunk_mode === 'PARENT_CHILD' && c.parent_index !== null && c.parent_index !== undefined"
              class="score-pill parent-tag"
            >
              <!-- 所属父块 #{index} -->
              {{ t('knowledge.base.parentChunkTag', { index: c.parent_index + 1 }) }}
            </span>
            <span v-if="c.heading_path" class="score-pill heading-tag">{{ c.heading_path }}</span>
          </div>
          <div class="chunk-meta-row">
            <!-- {count} 字 -->
            <span class="score-pill">{{ t('knowledge.base.charCountUnit', { count: c.char_count }) }}</span>
            <span v-if="c.token_count" class="score-pill">~{{ c.token_count }} tok</span>
            <span class="score-pill" :class="c.has_embedding ? 'primary' : ''">
              <!-- 已向量化 ({dim}d) / 已向量化 / 仅词法索引 -->
              {{
                c.has_embedding
                  ? c.embedding_dim
                    ? t('knowledge.base.vectorizedWithDim', { dim: c.embedding_dim })
                    : t('knowledge.base.vectorized')
                  : t('knowledge.base.lexicalOnly')
              }}
            </span>
          </div>
        </div>
        <div class="chunk-card-body">{{ c.content }}</div>
        <details v-if="c.index_content && c.index_content !== c.content" class="parent-preview">
          <!-- 查看上下文增强建索文本 -->
          <summary>{{ t('knowledge.base.viewEnhancedIndexText') }}</summary>
          <div class="parent-preview-body">{{ c.index_content }}</div>
        </details>
        <details v-if="c.chunk_mode === 'PARENT_CHILD' && c.parent_content" class="parent-preview">
          <!-- 查看所属父块全文（{count} 字） -->
          <summary>{{ t('knowledge.base.viewParentFullText', { count: c.parent_content.length }) }}</summary>
          <div class="parent-preview-body">{{ c.parent_content }}</div>
        </details>
      </div>
    </div>
    <template #footer>
      <!-- 关闭 -->
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.chunk-drawer-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.chunk-card {
  padding: 12px;
  border-radius: 8px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
}

.chunk-card.is-highlighted {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  box-shadow: 0 0 0 2px rgba(64, 158, 255, 0.16);
}

.chunk-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
  font-size: 13px;
  color: var(--cudx-text-heading);
}

.chunk-title-row,
.chunk-meta-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.chunk-card-body {
  font-size: 13px;
  color: var(--cudx-text-regular);
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.65;
}

.score-pill {
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 11.5px;
  background: var(--cudx-bg-muted);
  color: var(--cudx-text-secondary);
}

.score-pill.primary {
  background: var(--cudx-success-bg);
  color: var(--cudx-success-text);
  font-weight: 600;
}

.score-pill.parent-tag {
  background: var(--cudx-warning-bg);
  color: var(--cudx-warning-text);
  font-weight: 600;
}

.score-pill.page-tag {
  background: var(--cudx-accent-bg);
  color: var(--cudx-accent-text);
  font-weight: 600;
}

.score-pill.heading-tag {
  background: var(--cudx-purple-bg);
  color: var(--cudx-purple-text);
  max-width: 280px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.parent-preview {
  margin-top: 8px;
  font-size: 12px;
  color: var(--cudx-text-secondary);
}

.parent-preview summary {
  cursor: pointer;
  color: var(--cudx-accent-text);
  font-weight: 500;
  user-select: none;
}

.parent-preview-body {
  margin-top: 6px;
  padding: 8px 10px;
  border-radius: 6px;
  background: var(--cudx-bg-surface);
  border: 1px solid var(--cudx-border-color);
  white-space: pre-wrap;
  line-height: 1.6;
}
</style>
