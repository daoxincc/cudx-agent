<script setup lang="ts">
import { ref } from 'vue'
import { Document, Download, RefreshRight } from '@element-plus/icons-vue'
import { XMarkdown } from 'vue-element-plus-x'
import { i18n } from '@/locales'
import {
  MAX_TABLE_PREVIEW_ROWS,
  type FilePreviewKind,
  type TabularPreviewSheet
} from '@/utils/filePreview'

defineProps<{
  loading: boolean
  downloading: boolean
  errorMessage: string
  oversizedReason: string
  previewKind: FilePreviewKind
  blobUrl: string
  textContent: string
  textTruncated: boolean
  jsonInvalid: boolean
  markdownMode: 'render' | 'source'
  csvMode: 'table' | 'source'
  sheets: TabularPreviewSheet[]
  fileName?: string
}>()

const activeSheet = defineModel<string>('activeSheet', { default: '' })

const emit = defineEmits<{
  retry: []
  download: []
}>()

const t = i18n.global.t
const docxContainerRef = ref<HTMLElement | null>(null)

function getDocxContainer(): HTMLElement | null {
  return docxContainerRef.value
}

defineExpose({ getDocxContainer })
</script>

<template>
  <!-- 正在加载文件内容... -->
  <div v-loading="loading" :element-loading-text="t('components.filePreview.loadingText')" class="preview-stage">
    <div v-if="errorMessage" class="preview-fallback">
      <!-- 文件预览加载失败 -->
      <el-result icon="error" :title="t('components.filePreview.errorTitle')" :sub-title="errorMessage">
        <template #extra>
          <!-- 重试 -->
          <el-button :icon="RefreshRight" @click="emit('retry')">{{ t('components.filePreview.retry') }}</el-button>
          <el-button type="primary" :icon="Download" :loading="downloading" @click="emit('download')">
            <!-- 直接下载 -->
            {{ t('components.filePreview.directDownload') }}
          </el-button>
        </template>
      </el-result>
    </div>

    <div v-else-if="oversizedReason" class="preview-fallback">
      <el-empty :description="oversizedReason" :image-size="72">
        <el-button type="primary" :icon="Download" :loading="downloading" @click="emit('download')">
          <!-- 下载到本地查看 -->
          {{ t('components.filePreview.downloadLocal') }}
        </el-button>
      </el-empty>
    </div>

    <div v-else-if="previewKind === 'unsupported'" class="preview-fallback">
      <!-- 当前文件格式暂不支持在线预览，您可以下载原文件后使用本地应用打开 -->
      <el-empty :description="t('components.filePreview.unsupportedDesc')" :image-size="72">
        <el-button type="primary" :icon="Download" :loading="downloading" @click="emit('download')">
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
      <p class="media-filename">{{ fileName }}</p>
      <audio :src="blobUrl" controls class="preview-audio" />
    </div>

    <!-- 视频 -->
    <div v-else-if="previewKind === 'video' && blobUrl" class="preview-media-stage">
      <video :src="blobUrl" controls class="preview-video" />
    </div>
  </div>
</template>

<style scoped>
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
  font-family: var(--cudx-font-mono);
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
