<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Document, Loading, Refresh, Upload, View } from '@element-plus/icons-vue'
import { fileApi } from '@/api/file'
import { kbApi, type DocumentFile } from '@/api/kb'
import { showApiError } from '@/utils/http'
import { logWarn } from '@/utils/errorLog'
import { formatDateTime } from '@/utils/date'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import type { KbChunkConfigState } from './KbStrategyConfigPanel.vue'

const props = defineProps<{
  kbId: string
  chunkConfig: KbChunkConfigState
}>()

const emit = defineEmits<{
  'view-chunks': [doc: DocumentFile]
  'preview-doc': [doc: DocumentFile]
  'stats-changed': []
}>()

const { t } = useI18n()

const ACCEPT_FILE_TYPES = '.pdf,.docx,.xlsx,.pptx,.md,.txt,.html,.json,.csv,.yaml,.yml,.java,.py,.ts'

const tableRef = ref<CudxTableInstance<DocumentFile> | null>(null)
const fileInputRef = ref<HTMLInputElement | null>(null)
const uploading = shallowRef(false)
const uploadProgressText = shallowRef('')
const currentPageDocs = ref<DocumentFile[]>([])

const query = reactive({
  keyword: '',
  parseStatus: '',
  fileType: ''
})

let pollTimer: ReturnType<typeof setInterval> | null = null

const parsingCount = computed(
  () => currentPageDocs.value.filter((d) => d.parse_status === 'PENDING' || d.parse_status === 'PARSING').length
)

function stopPoll() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function syncPollState(docs: DocumentFile[]) {
  currentPageDocs.value = docs
  const hasParsing = docs.some((d) => d.parse_status === 'PENDING' || d.parse_status === 'PARSING')
  if (!hasParsing) {
    if (pollTimer) {
      stopPoll()
      emit('stats-changed')
    }
    return
  }
  if (pollTimer) return
  pollTimer = setInterval(async () => {
    try {
      await tableRef.value?.reload(false)
    } catch (err: unknown) {
      logWarn('KbDocumentPanel', '轮询文档解析状态失败，已暂停自动轮询', err)
      stopPoll()
    }
  }, 3000)
}

async function fetchDocuments(params: { pageNum: number; pageSize: number }) {
  return kbApi.pageKbDocs(props.kbId, {
    keyword: query.keyword,
    parseStatus: query.parseStatus,
    fileType: query.fileType,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

function handleLoaded(records: DocumentFile[]) {
  syncPollState(records)
}

watch(
  () => props.kbId,
  () => {
    stopPoll()
    query.keyword = ''
    query.parseStatus = ''
    query.fileType = ''
    void tableRef.value?.reload(true)
  }
)

function triggerUpload() {
  fileInputRef.value?.click()
}

async function handleFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const files = input.files ? Array.from(input.files) : []
  input.value = ''
  if (files.length === 0) return

  uploading.value = true
  let successCount = 0
  let failCount = 0
  try {
    for (let i = 0; i < files.length; i++) {
      const file = files[i]
      uploadProgressText.value =
        files.length > 1
          // 上传中 ({current}/{total})
          ? t('knowledge.base.uploadingProgress', { current: i + 1, total: files.length })
          // 上传中...
          : t('knowledge.base.uploading')
      try {
        const uploaded = await fileApi.uploadFile(file, {
          bizType: 'KB_DOC',
          accessLevel: 'PRIVATE'
        })
        await kbApi.ingestFromFileObject({
          fileObjectId: uploaded.id,
          kbId: props.kbId,
          chunkStrategy: props.chunkConfig.chunkStrategy,
          chunkSize: props.chunkConfig.chunkSize,
          chunkOverlap: props.chunkConfig.chunkOverlap,
          chunkDelimiter: props.chunkConfig.chunkDelimiter
        })
        successCount++
      } catch (err: unknown) {
        failCount++
        if (files.length === 1) {
          // 文档「{name}」上传失败
          showApiError(err, t('knowledge.base.uploadDocFailed', { name: file.name }))
        }
      }
    }
    if (successCount > 0) {
      const msg =
        files.length === 1
          // 「{name}」已加入异步解析队列，系统正在后台结构化解析与建索
          ? t('knowledge.base.uploadSingleQueued', { name: files[0].name })
          : failCount === 0
            // 已批量上传 {count} 个文档至解析队列
            ? t('knowledge.base.uploadBatchQueued', { count: successCount })
            // 批量上传完成：成功 {success} 个，失败 {fail} 个
            : t('knowledge.base.uploadBatchPartial', { success: successCount, fail: failCount })
      ElMessage.success(msg)
      emit('stats-changed')
      await tableRef.value?.reload(true)
    } else if (files.length > 1 && failCount > 0) {
      // 批量上传失败（{count} 个文件均未成功）
      ElMessage.error(t('knowledge.base.uploadBatchFailed', { count: failCount }))
    }
  } finally {
    uploading.value = false
    uploadProgressText.value = ''
  }
}

async function handleDeleteDoc(row: DocumentFile) {
  try {
    await ElMessageBox.confirm(
      // 确认删除文档「{name}」及其全部切片吗？
      t('knowledge.base.deleteDocConfirm', { name: row.file_name }),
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
    await kbApi.deleteDoc(row.id)
    // 文档已删除
    ElMessage.success(t('knowledge.base.docDeleted'))
    emit('stats-changed')
    await tableRef.value?.removeAndReload(1)
  } catch (err: unknown) {
    if (err !== 'cancel' && err !== 'close') {
      // 删除文档失败
      showApiError(err, t('knowledge.base.deleteDocFailed'))
    }
  }
}

function formatFileSize(bytes?: number | null): string {
  if (!bytes || bytes <= 0) return '-'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

function getFileExtClass(ext?: string): string {
  const normalized = (ext || '').toLowerCase()
  if (normalized === 'pdf') return 'ext-pdf'
  if (normalized === 'doc' || normalized === 'docx') return 'ext-word'
  if (normalized === 'xls' || normalized === 'xlsx' || normalized === 'csv') return 'ext-excel'
  if (normalized === 'ppt' || normalized === 'pptx') return 'ext-ppt'
  if (normalized === 'md' || normalized === 'markdown') return 'ext-md'
  return 'ext-default'
}

function reload(resetPage = false) {
  return tableRef.value?.reload(resetPage)
}

onBeforeUnmount(stopPoll)

defineExpose({
  triggerUpload,
  reload
})
</script>

<template>
  <div class="kb-doc-panel">
    <input
      ref="fileInputRef"
      type="file"
      multiple
      :accept="ACCEPT_FILE_TYPES"
      style="display: none"
      @change="handleFileChange"
    />

    <!-- i18n(error-message): 加载知识库文档失败 -->
    <CudxTable
      ref="tableRef"
      :request="fetchDocuments"
      :query="query"
      :default-page-size="10"
      :page-sizes="[10, 20, 50, 100]"
      row-key="id"
      :error-message="t('knowledge.base.loadDocsFailed')"
      @loaded="handleLoaded"
    >
      <template #search="{ search }">
        <!-- 搜索文件名 -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('knowledge.base.searchFileNamePlaceholder')"
          clearable
          style="width: 240px"
          @keyup.enter="search"
        />
        <!-- 全部解析状态 -->
        <BizDictSelect
          v-model="query.parseStatus"
          code="kb_doc_parse_status"
          :placeholder="t('knowledge.base.allParseStatusPlaceholder')"
          style="width: 150px"
          @change="search"
        />
        <!-- 全部文件类型 -->
        <BizDictSelect
          v-model="query.fileType"
          code="kb_doc_file_type"
          :placeholder="t('knowledge.base.allFileTypePlaceholder')"
          style="width: 150px"
          @change="search"
        />
      </template>

      <template #toolbar="{ reload: reloadTable }">
        <div class="kb-doc-toolbar-left">
          <div v-if="parsingCount > 0" class="parsing-banner">
            <el-icon class="is-loading"><Loading /></el-icon>
            <!-- 当前页有 {count} 个文档正在后台解析建索，状态将自动刷新 -->
            <span>{{ t('knowledge.base.parsingBanner', { count: parsingCount }) }}</span>
          </div>
        </div>
        <div class="kb-doc-toolbar-right">
          <!-- 刷新 -->
          <el-button :icon="Refresh" @click="reloadTable(false)">{{ t('common.refresh') }}</el-button>
          <AuthPermission :perm="['kb:manage', 'kb:create']">
            <el-button type="primary" :icon="Upload" :loading="uploading" @click="triggerUpload">
              <!-- 上传文档 -->
              {{ uploading ? uploadProgressText : t('knowledge.base.uploadDocBtn') }}
            </el-button>
          </AuthPermission>
        </div>
      </template>

      <!-- 文档名称 -->
      <el-table-column :label="t('knowledge.base.colDocName')" min-width="260" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="doc-name-cell">
            <span class="doc-ext-badge" :class="getFileExtClass(row.file_type)">
              {{ (row.file_type || 'txt').toUpperCase() }}
            </span>
            <div class="doc-name-meta">
              <span class="doc-file-name">{{ row.file_name }}</span>
              <span class="doc-file-size">{{ formatFileSize(row.file_size) }}</span>
            </div>
          </div>
        </template>
      </el-table-column>

      <!-- 解析状态 -->
      <el-table-column :label="t('knowledge.base.colParseStatus')" width="116" align="center">
        <template #default="{ row }">
          <el-tooltip :disabled="!row.error_message" :content="row.error_message" placement="top">
            <BizDictTag code="kb_doc_parse_status" :value="row.parse_status" effect="light" />
          </el-tooltip>
        </template>
      </el-table-column>

      <!-- 切片数 -->
      <el-table-column :label="t('knowledge.base.colChunkCount')" width="96" align="right">
        <template #default="{ row }">
          <span class="doc-chunk-count">
            {{ row.chunk_count > 0 ? row.chunk_count : '-' }}
          </span>
        </template>
      </el-table-column>

      <!-- 上传时间 -->
      <el-table-column :label="t('knowledge.base.colUploadTime')" width="170">
        <template #default="{ row }">{{ formatDateTime(row.created_at) }}</template>
      </el-table-column>

      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="248" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:file:download">
            <el-button
              size="small"
              type="primary"
              link
              :icon="Document"
              :disabled="!row.file_object_id"
              @click="emit('preview-doc', row)"
            >
              <!-- 预览原件 -->
              {{ t('knowledge.base.previewSourceBtn') }}
            </el-button>
          </AuthPermission>
          <el-button
            size="small"
            type="primary"
            link
            :icon="View"
            :disabled="row.parse_status !== 'READY' && row.chunk_count <= 0"
            @click="emit('view-chunks', row)"
          >
            <!-- 查看切片 -->
            {{ t('knowledge.base.viewChunksBtn') }}
          </el-button>
          <AuthPermission :perm="['kb:delete', 'kb:manage']">
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteDoc(row)">
              <!-- 删除 -->
              {{ t('common.delete') }}
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>

      <template #empty>
        <!-- 当前知识库暂无匹配的文档，可点击「上传文档」导入资料 -->
        <el-empty :description="t('knowledge.base.emptyDocs')" :image-size="68" />
      </template>
    </CudxTable>
  </div>
</template>

<style scoped>
.kb-doc-panel {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.kb-doc-toolbar-left {
  display: flex;
  align-items: center;
  min-height: 32px;
}

.kb-doc-toolbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.parsing-banner {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 6px;
  background: var(--cudx-warning-bg);
  border: 1px solid var(--cudx-warning-border);
  color: var(--cudx-warning-text);
  font-size: 12.5px;
}

.doc-name-cell {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.doc-ext-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 40px;
  height: 24px;
  padding: 0 6px;
  border-radius: 5px;
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.02em;
  flex-shrink: 0;
}

.ext-pdf {
  background: var(--cudx-danger-bg);
  color: var(--cudx-danger-text);
}

.ext-word {
  background: var(--cudx-accent-bg);
  color: var(--cudx-accent-text);
}

.ext-excel {
  background: var(--cudx-success-bg);
  color: var(--cudx-success-text);
}

.ext-ppt {
  background: var(--cudx-warning-bg);
  color: var(--cudx-warning-text);
}

.ext-md {
  background: var(--cudx-purple-bg);
  color: var(--cudx-purple-text);
}

.ext-default {
  background: var(--cudx-bg-muted);
  color: var(--cudx-text-secondary);
}

.doc-name-meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
  line-height: 1.35;
}

.doc-file-name {
  font-size: 13.5px;
  font-weight: 500;
  color: var(--cudx-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.doc-file-size {
  font-size: 11.5px;
  color: var(--cudx-text-placeholder);
}

.doc-chunk-count {
  font-variant-numeric: tabular-nums;
  font-weight: 500;
  color: var(--cudx-text-regular);
}
</style>
