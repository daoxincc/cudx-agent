<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { fileApi, type FileObjectItem } from '../../../api/file'
import { showApiError } from '../../../utils/http'
import CudxDrawer from '../../../components/CudxDrawer.vue'

const visible = ref(false)
const loading = ref(false)
const previewFile = ref<FileObjectItem | null>(null)
const previewUrl = ref('')

function formatBytes(bytes?: number) {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  const idx = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1)
  const value = bytes / Math.pow(1024, idx)
  return `${value >= 100 || idx === 0 ? value.toFixed(0) : value.toFixed(2)} ${units[idx]}`
}

function isImage(file: FileObjectItem | null) {
  if (!file) return false
  return (file.contentType || '').toLowerCase().startsWith('image/')
}

async function open(row: FileObjectItem) {
  previewFile.value = row
  previewUrl.value = ''
  visible.value = true
  if (row.publicUrl) {
    previewUrl.value = row.publicUrl
    return
  }
  loading.value = true
  try {
    const res = await fileApi.getPresignedDownloadUrl(row.id)
    previewUrl.value = res.downloadUrl
  } catch (err) {
    showApiError(err, '获取预览链接失败')
  } finally {
    loading.value = false
  }
}

async function copyPreviewUrl() {
  if (!previewUrl.value) return
  try {
    const fullUrl = previewUrl.value.startsWith('http')
      ? previewUrl.value
      : `${window.location.origin}${previewUrl.value}`
    await navigator.clipboard.writeText(fullUrl)
    ElMessage.success('访问链接已复制到剪贴板')
  } catch {
    ElMessage.warning('复制失败，请手动复制输入框中的链接')
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="previewFile ? `文件预览 - ${previewFile.originalName}` : '文件预览'"
    size="620px"
  >
    <div v-loading="loading" class="preview-body">
      <div v-if="previewUrl && isImage(previewFile)" class="preview-image-wrap">
        <el-image :src="previewUrl" fit="contain" style="max-height: 360px; width: 100%" />
      </div>
      <el-descriptions v-if="previewFile" :column="2" border size="small">
        <el-descriptions-item label="存储桶">{{ previewFile.bucketName }}</el-descriptions-item>
        <el-descriptions-item label="大小">{{ formatBytes(previewFile.sizeBytes) }}</el-descriptions-item>
        <el-descriptions-item label="对象键" :span="2">{{ previewFile.objectKey }}</el-descriptions-item>
        <el-descriptions-item v-if="previewFile.sha256" label="SHA-256" :span="2">
          <span class="mono-text">{{ previewFile.sha256 }}</span>
        </el-descriptions-item>
      </el-descriptions>
      <div v-if="previewUrl" class="preview-link-row">
        <el-input :model-value="previewUrl" readonly />
        <el-button type="primary" @click="copyPreviewUrl">复制链接</el-button>
      </div>
    </div>
    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.preview-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-height: 120px;
}

.preview-image-wrap {
  display: flex;
  justify-content: center;
  align-items: center;
  background: #f9fafb;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  padding: 12px;
}

.preview-link-row {
  display: flex;
  gap: 8px;
}

.mono-text {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 12px;
  word-break: break-all;
}
</style>
