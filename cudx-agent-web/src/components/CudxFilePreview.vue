<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import {
  CopyDocument,
  Document,
  Download,
  FullScreen,
  InfoFilled,
  Link,
  RefreshRight
} from '@element-plus/icons-vue'
import { XMarkdown } from 'vue-element-plus-x'
import { fileApi, type FileObjectItem } from '@/api/file'
import { useClipboard } from '@/composables/useClipboard'
import { isAbortError, showApiError } from '@/utils/http'
import {
  buildTabularSheet,
  extractFileExtension,
  formatFileBytes,
  formatJsonPretty,
  fromFileObjectItem,
  MAX_TABLE_PREVIEW_ROWS,
  MAX_TEXT_PREVIEW_CHARS,
  parseCsvMatrix,
  PREVIEW_SIZE_LIMITS,
  resolveFilePreviewKind,
  type FilePreviewKind,
  type FilePreviewTarget,
  type TabularPreviewSheet
} from '@/utils/filePreview'
import { i18n } from '@/locales'
import CudxDrawer from '@/components/CudxDrawer.vue'

defineOptions({ name: 'CudxFilePreview' })

const t = i18n.global.t

const visible = ref(false)
const fullscreen = ref(false)
const showMeta = ref(false)
const loading = shallowRef(false)
const downloading = shallowRef(false)
const errorMessage = shallowRef('')
const oversizedReason = shallowRef('')

const target = ref<FilePreviewTarget | null>(null)
const previewKind = ref<FilePreviewKind>('unsupported')
const blobUrl = ref('')
const textContent = ref('')
const textTruncated = shallowRef(false)
const jsonInvalid = shallowRef(false)
const markdownMode = ref<'render' | 'source'>('render')
const csvMode = ref<'table' | 'source'>('table')
const sheets = ref<TabularPreviewSheet[]>([])
const activeSheet = ref('')
const docxContainerRef = ref<HTMLElement | null>(null)

let activeAbortController: AbortController | null = null
let requestSeq = 0

const drawerSize = computed(() => (fullscreen.value ? '100%' : '900px'))

const extBadge = computed(() => {
  const ext = extractFileExtension(target.value?.fileName, target.value?.extension)
  return ext ? ext.toUpperCase() : 'FILE'
})

const hasMetaInfo = computed(() => {
  const current = target.value
  if (!current) return false
  return Boolean(current.sizeBytes || current.contentType || current.objectKey || current.sha256 || current.publicUrl)
})

const canCopyText = computed(
  () =>
    !loading.value &&
    !errorMessage.value &&
    (previewKind.value === 'text' ||
      previewKind.value === 'json' ||
      previewKind.value === 'markdown' ||
      previewKind.value === 'csv') &&
    textContent.value.length > 0
)

function revokeBlobUrl() {
  if (blobUrl.value) {
    URL.revokeObjectURL(blobUrl.value)
    blobUrl.value = ''
  }
}

function abortActiveRequest() {
  if (activeAbortController) {
    activeAbortController.abort()
    activeAbortController = null
  }
}

function resetPreviewContent() {
  abortActiveRequest()
  revokeBlobUrl()
  errorMessage.value = ''
  oversizedReason.value = ''
  textContent.value = ''
  textTruncated.value = false
  jsonInvalid.value = false
  sheets.value = []
  activeSheet.value = ''
  markdownMode.value = 'render'
  csvMode.value = 'table'
  if (docxContainerRef.value) {
    docxContainerRef.value.innerHTML = ''
  }
}

async function loadPreview() {
  const current = target.value
  if (!current) return

  resetPreviewContent()
  const seq = ++requestSeq
  const kind = resolveFilePreviewKind(current.fileName, current.contentType, current.extension)
  previewKind.value = kind

  if (kind === 'unsupported') {
    return
  }

  const limit = PREVIEW_SIZE_LIMITS[kind]
  if (current.sizeBytes && current.sizeBytes > limit) {
    // 当前文件体积为 {size}，超过在线预览上限（{limit}），请直接下载到本地查看。
    oversizedReason.value = t('components.filePreview.oversizedReason', {
      size: formatFileBytes(current.sizeBytes),
      limit: formatFileBytes(limit)
    })
    return
  }

  loading.value = true
  const controller = new AbortController()
  activeAbortController = controller

  try {
    const { blob, contentType } = await fileApi.fetchPreviewBlob(current.fileId, controller.signal)
    if (seq !== requestSeq) return

    const finalKind = resolveFilePreviewKind(current.fileName, contentType || current.contentType, current.extension)
    previewKind.value = finalKind

    if (finalKind === 'unsupported') {
      return
    }

    if (finalKind === 'image' || finalKind === 'pdf' || finalKind === 'audio' || finalKind === 'video') {
      const typedBlob =
        finalKind === 'pdf' && blob.type !== 'application/pdf'
          ? new Blob([blob], { type: 'application/pdf' })
          : blob
      blobUrl.value = URL.createObjectURL(typedBlob)
      return
    }

    if (finalKind === 'docx') {
      const { renderAsync } = await import('docx-preview')
      if (seq !== requestSeq) return
      // 先关闭 loading 确保 DOM 容器已挂载
      loading.value = false
      await nextTick()
      if (seq !== requestSeq || !docxContainerRef.value) return
      docxContainerRef.value.innerHTML = ''
      await renderAsync(blob, docxContainerRef.value, undefined, {
        inWrapper: true,
        ignoreWidth: false,
        ignoreHeight: false,
        breakPages: true,
        useBase64URL: true
      })
      return
    }

    if (finalKind === 'xlsx') {
      const { default: readXlsxFile } = await import('read-excel-file/browser')
      if (seq !== requestSeq) return
      const parsedSheets = await readXlsxFile(blob)
      if (seq !== requestSeq) return
      const built = parsedSheets.map((item, index) =>
        buildTabularSheet(item.sheet || `Sheet ${index + 1}`, item.data, MAX_TABLE_PREVIEW_ROWS)
      )
      sheets.value = built
      activeSheet.value = built[0]?.name || ''
      return
    }

    const rawText = await blob.text()
    if (seq !== requestSeq) return

    if (finalKind === 'csv') {
      const clipped = rawText.length > MAX_TEXT_PREVIEW_CHARS
      textTruncated.value = clipped
      textContent.value = clipped ? rawText.slice(0, MAX_TEXT_PREVIEW_CHARS) : rawText
      const matrix = parseCsvMatrix(rawText)
      // CSV 数据
      const csvSheet = buildTabularSheet(t('components.filePreview.csvSheetName'), matrix, MAX_TABLE_PREVIEW_ROWS)
      sheets.value = [csvSheet]
      activeSheet.value = csvSheet.name
      return
    }

    if (finalKind === 'json') {
      const clipped = rawText.length > MAX_TEXT_PREVIEW_CHARS
      textTruncated.value = clipped
      if (clipped) {
        textContent.value = rawText.slice(0, MAX_TEXT_PREVIEW_CHARS)
      } else {
        const res = formatJsonPretty(rawText)
        textContent.value = res.formatted
        jsonInvalid.value = !res.valid
      }
      return
    }

    // markdown / text
    const clipped = rawText.length > MAX_TEXT_PREVIEW_CHARS
    textTruncated.value = clipped
    textContent.value = clipped ? rawText.slice(0, MAX_TEXT_PREVIEW_CHARS) : rawText
  } catch (err: unknown) {
    if (seq !== requestSeq || isAbortError(err)) return
    // 加载文件预览失败，请稍后重试
    errorMessage.value = err instanceof Error && err.message ? err.message : t('components.filePreview.loadFailed')
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }
}

/**
 * 打开文件预览抽屉（支持传入 {@link FileObjectItem} 或轻量的 {@link FilePreviewTarget}）。
 */
async function open(input: FileObjectItem | FilePreviewTarget) {
  target.value = 'id' in input ? fromFileObjectItem(input) : { ...input }
  showMeta.value = false
  visible.value = true
  await nextTick()
  await loadPreview()
}

function handleClosed() {
  requestSeq++
  resetPreviewContent()
  target.value = null
  fullscreen.value = false
}

async function handleDownload() {
  if (!target.value) return
  downloading.value = true
  try {
    await fileApi.downloadFile(target.value.fileId, target.value.fileName)
  } catch (err) {
    // 下载文件失败
    showApiError(err, t('components.filePreview.downloadFailed'))
  } finally {
    downloading.value = false
  }
}

const { copy: copyToClipboard } = useClipboard({ notify: false })

async function handleCopyText() {
  if (!textContent.value) return
  const ok = await copyToClipboard(textContent.value)
  if (ok) {
    // 内容已复制到剪贴板
    ElMessage.success(t('components.filePreview.copySuccess'))
  } else {
    // 复制失败，请手动选中复制
    ElMessage.warning(t('components.filePreview.copyFailed'))
  }
}

async function handleCopyAccessLink() {
  if (!target.value) return
  try {
    if (target.value.publicUrl) {
      const fullUrl = target.value.publicUrl.startsWith('http')
        ? target.value.publicUrl
        : `${window.location.origin}${target.value.publicUrl}`
      const ok = await copyToClipboard(fullUrl)
      if (ok) {
        // 公开访问链接已复制到剪贴板（长期有效）
        ElMessage.success(t('components.filePreview.publicLinkCopied'))
      } else {
        // 复制失败，请手动选中复制
        ElMessage.warning(t('components.filePreview.copyFailed'))
      }
      return
    }
    const res = await fileApi.createShareLink(target.value.fileId)
    const fullUrl = res.shareUrl.startsWith('http')
      ? res.shareUrl
      : `${window.location.origin}${res.shareUrl}`
    const ok = await copyToClipboard(fullUrl)
    const minutes = Math.max(1, Math.round(res.expirySeconds / 60))
    if (ok) {
      // 临时分享链接已复制到剪贴板（{minutes} 分钟内有效，无需登录）
      ElMessage.success(t('components.filePreview.tempLinkCopied', { minutes }))
    } else {
      // 复制失败，请手动选中复制
      ElMessage.warning(t('components.filePreview.copyFailed'))
    }
  } catch (err) {
    // 生成分享链接失败
    showApiError(err, t('components.filePreview.shareLinkFailed'))
  }
}

function openBlobInNewTab() {
  if (!blobUrl.value) return
  window.open(blobUrl.value, '_blank', 'noopener,noreferrer')
}

onBeforeUnmount(() => {
  requestSeq++
  abortActiveRequest()
  revokeBlobUrl()
})

defineExpose({ open })
</script>

<template>
  <!-- 文件预览 -->
  <CudxDrawer
    v-model="visible"
    :class="['cudx-file-preview-drawer', { 'is-fullscreen': fullscreen }]"
    :title="target ? target.fileName : t('components.filePreview.defaultTitle')"
    :size="drawerSize"
    @closed="handleClosed"
  >
    <div class="preview-shell">
      <div class="preview-toolbar">
        <div class="toolbar-left">
          <el-tag size="small" effect="plain" type="info">{{ extBadge }}</el-tag>
          <span v-if="target?.sizeBytes" class="meta-chip">{{ formatFileBytes(target.sizeBytes) }}</span>

          <el-radio-group
            v-if="previewKind === 'markdown' && !loading && !errorMessage"
            v-model="markdownMode"
            size="small"
          >
            <!-- 排版视图 -->
            <el-radio-button value="render">{{ t('components.filePreview.markdownRender') }}</el-radio-button>
            <!-- 源码 -->
            <el-radio-button value="source">{{ t('components.filePreview.markdownSource') }}</el-radio-button>
          </el-radio-group>

          <el-radio-group
            v-if="previewKind === 'csv' && !loading && !errorMessage"
            v-model="csvMode"
            size="small"
          >
            <!-- 表格视图 -->
            <el-radio-button value="table">{{ t('components.filePreview.csvTable') }}</el-radio-button>
            <!-- 原文 -->
            <el-radio-button value="source">{{ t('components.filePreview.csvSource') }}</el-radio-button>
          </el-radio-group>
        </div>

        <div class="toolbar-right">
          <el-button v-if="canCopyText" size="small" :icon="CopyDocument" @click="handleCopyText">
            <!-- 复制内容 -->
            {{ t('components.filePreview.copyContent') }}
          </el-button>
          <el-button
            v-if="previewKind === 'pdf' && blobUrl && !loading"
            size="small"
            :icon="Link"
            @click="openBlobInNewTab"
          >
            <!-- 新窗口打开 -->
            {{ t('components.filePreview.openInNewTab') }}
          </el-button>
          <el-button size="small" :icon="Link" @click="handleCopyAccessLink">
            <!-- 复制链接 -->
            {{ t('components.filePreview.copyLink') }}
          </el-button>
          <el-button
            v-if="hasMetaInfo"
            size="small"
            :type="showMeta ? 'primary' : 'default'"
            plain
            :icon="InfoFilled"
            @click="showMeta = !showMeta"
          >
            <!-- 文件信息 -->
            {{ t('components.filePreview.fileInfo') }}
          </el-button>
          <el-button size="small" :icon="FullScreen" @click="fullscreen = !fullscreen">
            <!-- 还原 / 全屏 -->
            {{ fullscreen ? t('components.filePreview.restore') : t('components.filePreview.fullscreen') }}
          </el-button>
          <el-button
            size="small"
            type="primary"
            :icon="Download"
            :loading="downloading"
            @click="handleDownload"
          >
            <!-- 下载 -->
            {{ t('common.download') }}
          </el-button>
        </div>
      </div>

      <el-descriptions v-if="showMeta && target" :column="2" border size="small" class="meta-panel">
        <!-- 文件名 -->
        <el-descriptions-item :label="t('components.filePreview.metaFileName')" :span="2">
          {{ target.fileName }}
        </el-descriptions-item>
        <!-- 大小 -->
        <el-descriptions-item :label="t('components.filePreview.metaSize')">
          {{ formatFileBytes(target.sizeBytes) }}
        </el-descriptions-item>
        <!-- 类型 -->
        <el-descriptions-item :label="t('components.filePreview.metaType')">
          {{ target.contentType || extBadge }}
        </el-descriptions-item>
        <!-- 对象键 -->
        <el-descriptions-item v-if="target.objectKey" :label="t('components.filePreview.metaObjectKey')" :span="2">
          <span class="mono-text">{{ target.objectKey }}</span>
        </el-descriptions-item>
        <el-descriptions-item v-if="target.sha256" label="SHA-256" :span="2">
          <span class="mono-text">{{ target.sha256 }}</span>
        </el-descriptions-item>
      </el-descriptions>

      <!-- 正在加载文件内容... -->
      <div v-loading="loading" :element-loading-text="t('components.filePreview.loadingText')" class="preview-stage">
        <div v-if="errorMessage" class="preview-fallback">
          <!-- 文件预览加载失败 -->
          <el-result icon="error" :title="t('components.filePreview.errorTitle')" :sub-title="errorMessage">
            <template #extra>
              <!-- 重试 -->
              <el-button :icon="RefreshRight" @click="loadPreview">{{ t('components.filePreview.retry') }}</el-button>
              <el-button type="primary" :icon="Download" :loading="downloading" @click="handleDownload">
                <!-- 直接下载 -->
                {{ t('components.filePreview.directDownload') }}
              </el-button>
            </template>
          </el-result>
        </div>

        <div v-else-if="oversizedReason" class="preview-fallback">
          <el-empty :description="oversizedReason" :image-size="72">
            <el-button type="primary" :icon="Download" :loading="downloading" @click="handleDownload">
              <!-- 下载到本地查看 -->
              {{ t('components.filePreview.downloadLocal') }}
            </el-button>
          </el-empty>
        </div>

        <div v-else-if="previewKind === 'unsupported'" class="preview-fallback">
          <!-- 当前文件格式暂不支持在线预览，您可以下载原文件后使用本地应用打开 -->
          <el-empty
            :description="t('components.filePreview.unsupportedDesc')"
            :image-size="72"
          >
            <el-button type="primary" :icon="Download" :loading="downloading" @click="handleDownload">
              <!-- 下载原文件 -->
              {{ t('components.filePreview.downloadOriginal') }}
            </el-button>
          </el-empty>
        </div>

        <!-- 图片 -->
        <div v-else-if="previewKind === 'image' && blobUrl" class="preview-image-stage">
          <el-image
            :src="blobUrl"
            :preview-src-list="[blobUrl]"
            preview-teleported
            fit="contain"
            class="preview-image"
          />
          <!-- 点击图片可全屏缩放与旋转查看 -->
          <span class="image-tip">{{ t('components.filePreview.imageTip') }}</span>
        </div>

        <!-- PDF -->
        <!-- PDF 在线预览 -->
        <iframe
          v-else-if="previewKind === 'pdf' && blobUrl"
          :src="blobUrl"
          :title="t('components.filePreview.pdfFrameTitle')"
          class="preview-pdf-frame"
        />

        <!-- Word (.docx) -->
        <div v-else-if="previewKind === 'docx'" class="preview-docx-stage">
          <div ref="docxContainerRef" class="docx-host" />
        </div>

        <!-- Excel (.xlsx) & CSV 表格 -->
        <div
          v-else-if="(previewKind === 'xlsx' || (previewKind === 'csv' && csvMode === 'table')) && sheets.length > 0"
          class="preview-sheet-stage"
        >
          <el-tabs v-if="sheets.length > 1" v-model="activeSheet" type="card" class="sheet-tabs">
            <el-tab-pane v-for="sheet in sheets" :key="sheet.name" :label="sheet.name" :name="sheet.name" />
          </el-tabs>

          <template v-for="sheet in sheets" :key="sheet.name">
            <div v-if="sheet.name === activeSheet" class="sheet-table-wrap">
              <!-- 当前工作表共 {totalRows} 行，为保障流畅度仅展示前 {maxRows} 行，完整内容请下载查看 -->
              <el-alert
                v-if="sheet.truncated"
                type="info"
                show-icon
                :closable="false"
                :title="
                  t('components.filePreview.sheetTruncated', {
                    totalRows: sheet.totalRows,
                    maxRows: MAX_TABLE_PREVIEW_ROWS
                  })
                "
                class="stage-alert"
              />
              <!-- 该工作表为空 -->
              <el-empty
                v-if="sheet.columns.length === 0"
                :description="t('components.filePreview.sheetEmpty')"
                :image-size="60"
              />
              <el-table
                v-else
                :data="sheet.rows"
                border
                stripe
                size="small"
                height="100%"
                style="width: 100%"
              >
                <el-table-column type="index" label="#" width="54" align="center" fixed="left" />
                <el-table-column
                  v-for="col in sheet.columns"
                  :key="col.key"
                  :prop="col.key"
                  :label="col.label"
                  min-width="140"
                  show-overflow-tooltip
                />
              </el-table>
            </div>
          </template>
        </div>

        <!-- Markdown -->
        <div v-else-if="previewKind === 'markdown'" class="preview-doc-stage">
          <!-- 文档内容较长，在线预览已截断展示前 300,000 字符，完整内容请下载查看 -->
          <el-alert
            v-if="textTruncated"
            type="info"
            show-icon
            :closable="false"
            :title="t('components.filePreview.docTruncated')"
            class="stage-alert"
          />
          <div v-if="markdownMode === 'render'" class="markdown-body">
            <XMarkdown :markdown="textContent" />
          </div>
          <pre v-else class="preview-code-block">{{ textContent }}</pre>
        </div>

        <!-- JSON / CSV 原文 / 纯文本与代码 -->
        <div
          v-else-if="previewKind === 'json' || previewKind === 'text' || (previewKind === 'csv' && csvMode === 'source')"
          class="preview-doc-stage"
        >
          <!-- JSON 格式解析未通过，已自动回退为原始文本展示 -->
          <el-alert
            v-if="jsonInvalid"
            type="warning"
            show-icon
            :closable="false"
            :title="t('components.filePreview.jsonInvalidFallback')"
            class="stage-alert"
          />
          <!-- 文件内容较长，在线预览已截断展示前 300,000 字符，完整内容请下载查看 -->
          <el-alert
            v-if="textTruncated"
            type="info"
            show-icon
            :closable="false"
            :title="t('components.filePreview.textTruncated')"
            class="stage-alert"
          />
          <pre class="preview-code-block">{{ textContent }}</pre>
        </div>

        <!-- 音频 -->
        <div v-else-if="previewKind === 'audio' && blobUrl" class="preview-media-stage">
          <el-icon :size="48" color="#6366f1"><Document /></el-icon>
          <p class="media-filename">{{ target?.fileName }}</p>
          <audio :src="blobUrl" controls class="preview-audio" />
        </div>

        <!-- 视频 -->
        <div v-else-if="previewKind === 'video' && blobUrl" class="preview-media-stage">
          <video :src="blobUrl" controls class="preview-video" />
        </div>
      </div>
    </div>

    <template #footer>
      <!-- 关闭 -->
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.preview-shell {
  display: flex;
  flex-direction: column;
  gap: 12px;
  flex: 1;
  min-height: 0;
  height: 100%;
  overflow: hidden;
}

.preview-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.meta-chip {
  font-size: 12.5px;
  color: var(--el-text-color-secondary);
}

.meta-panel {
  flex-shrink: 0;
}

.mono-text {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 12px;
  word-break: break-all;
}

.preview-stage {
  flex: 1;
  min-height: 0;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.preview-fallback {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: var(--cudx-bg-surface);
}

.preview-image-stage {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 16px;
}

.preview-image {
  max-width: 100%;
  max-height: calc(100% - 28px);
}

.image-tip {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.preview-pdf-frame {
  flex: 1;
  width: 100%;
  height: 100%;
  border: none;
  background: #525659;
}

.preview-docx-stage {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 16px;
  background: var(--cudx-bg-canvas);
}

.docx-host :deep(.docx-wrapper) {
  background: transparent;
  padding: 0;
}

.docx-host :deep(.docx-wrapper > section.docx) {
  margin: 0 auto 16px;
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.08);
  border-radius: 4px;
}

.preview-sheet-stage {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--cudx-bg-surface);
  padding: 10px;
}

.sheet-tabs {
  flex-shrink: 0;
}

.sheet-tabs :deep(.el-tabs__header) {
  margin-bottom: 8px;
}

.sheet-table-wrap {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.preview-doc-stage {
  flex: 1;
  min-height: 0;
  overflow: auto;
  background: var(--cudx-bg-surface);
  padding: 16px 20px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.stage-alert {
  flex-shrink: 0;
}

.markdown-body {
  font-size: 14px;
  line-height: 1.7;
  color: var(--el-text-color-primary);
}

.preview-code-block {
  margin: 0;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--cudx-text-heading);
}

.preview-media-stage {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 14px;
  padding: 24px;
  background: var(--cudx-bg-surface);
}

.media-filename {
  margin: 0;
  font-size: 14px;
  font-weight: 500;
  color: var(--el-text-color-primary);
}

.preview-audio {
  width: min(480px, 100%);
}

.preview-video {
  max-width: 100%;
  max-height: 100%;
  border-radius: 6px;
  background: #000;
}
</style>

<style>
.cudx-file-preview-drawer.is-fullscreen {
  max-width: 100vw;
}

.cudx-file-preview-drawer .el-drawer__body {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  padding: 14px 20px;
}
</style>
