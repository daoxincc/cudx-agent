<script setup lang="ts">
import { computed, nextTick, ref, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import { CopyDocument, Download, FullScreen, InfoFilled, Link } from '@element-plus/icons-vue'
import { fileApi, type FileObjectItem } from '@/api/file'
import { useClipboard } from '@/composables/useClipboard'
import { showApiError } from '@/utils/http'
import {
  extractFileExtension,
  formatFileBytes,
  fromFileObjectItem,
  type FilePreviewTarget
} from '@/utils/filePreview'
import { i18n } from '@/locales'
import CudxDrawer from '@/components/CudxDrawer.vue'
import FilePreviewStage from './file-preview/FilePreviewStage.vue'
import { useFilePreviewLoader } from './file-preview/useFilePreviewLoader'

defineOptions({ name: 'CudxFilePreview' })

const t = i18n.global.t

const visible = shallowRef(false)
const fullscreen = shallowRef(false)
const showMeta = shallowRef(false)
const downloading = shallowRef(false)
const target = ref<FilePreviewTarget | null>(null)
const stageRef = ref<InstanceType<typeof FilePreviewStage> | null>(null)

const {
  loading,
  errorMessage,
  oversizedReason,
  previewKind,
  blobUrl,
  textContent,
  textTruncated,
  jsonInvalid,
  markdownMode,
  csvMode,
  sheets,
  activeSheet,
  loadPreview,
  invalidateAndReset
} = useFilePreviewLoader({
  target,
  getDocxContainer: () => stageRef.value?.getDocxContainer() ?? null
})

const drawerSize = computed(() => (fullscreen.value ? '100%' : '900px'))

const extBadge = computed(() => {
  const ext = extractFileExtension(target.value?.fileName, target.value?.extension)
  return ext ? ext.toUpperCase() : 'FILE'
})

const hasMetaInfo = computed(() => {
  const current = target.value
  if (!current) return false
  return Boolean(
    current.sizeBytes || current.contentType || current.objectKey || current.sha256 || current.publicUrl
  )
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
  invalidateAndReset()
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

      <FilePreviewStage
        ref="stageRef"
        v-model:active-sheet="activeSheet"
        :loading="loading"
        :downloading="downloading"
        :error-message="errorMessage"
        :oversized-reason="oversizedReason"
        :preview-kind="previewKind"
        :blob-url="blobUrl"
        :text-content="textContent"
        :text-truncated="textTruncated"
        :json-invalid="jsonInvalid"
        :markdown-mode="markdownMode"
        :csv-mode="csvMode"
        :sheets="sheets"
        :file-name="target?.fileName"
        @retry="loadPreview"
        @download="handleDownload"
      />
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
  font-family: var(--cudx-font-mono);
  font-size: 12px;
  word-break: break-all;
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
