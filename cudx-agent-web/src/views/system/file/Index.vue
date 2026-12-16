<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { fileApi, type FileAccessLevel, type FileObjectItem } from '../../../api/file'
import { showApiError } from '../../../utils/http'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import CudxDialog from '../../../components/CudxDialog.vue'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import CudxUpload from '../../../components/CudxUpload.vue'

const BIZ_TYPE_OPTIONS = [
  { label: '通用文件 (GENERAL)', value: 'GENERAL' },
  { label: '用户头像 (AVATAR)', value: 'AVATAR' },
  { label: '知识库文档 (KB_DOC)', value: 'KB_DOC' },
  { label: '对话附件 (CHAT_ATTACHMENT)', value: 'CHAT_ATTACHMENT' },
  { label: '审计归档 (AUDIT_ARCHIVE)', value: 'AUDIT_ARCHIVE' }
]

const tableRef = ref<InstanceType<typeof CudxTable<FileObjectItem>> | null>(null)

const query = reactive({
  keyword: '',
  bizType: '',
  accessLevel: '' as '' | FileAccessLevel
})

const uploadDialogVisible = ref(false)
const uploadConfig = reactive({
  mode: 'proxy' as 'proxy' | 'presign',
  bizType: 'GENERAL',
  accessLevel: 'PRIVATE' as FileAccessLevel,
  remark: ''
})

const previewDialogVisible = ref(false)
const previewLoading = ref(false)
const previewFile = ref<FileObjectItem | null>(null)
const previewUrl = ref('')

function formatBytes(bytes?: number) {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  const idx = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1)
  const value = bytes / Math.pow(1024, idx)
  return `${value >= 100 || idx === 0 ? value.toFixed(0) : value.toFixed(2)} ${units[idx]}`
}

function formatTime(iso?: string) {
  if (!iso) return '-'
  return new Date(iso).toLocaleString('zh-CN', { hour12: false })
}

function isImage(file: FileObjectItem | null) {
  if (!file) return false
  return (file.contentType || '').toLowerCase().startsWith('image/')
}

function openUploadDialog() {
  uploadConfig.remark = ''
  uploadDialogVisible.value = true
}

async function handleUploaded(file: FileObjectItem) {
  ElMessage.success(`文件「${file.originalName}」上传成功`)
  await tableRef.value?.reload()
}

async function handlePreview(row: FileObjectItem) {
  previewFile.value = row
  previewUrl.value = ''
  previewDialogVisible.value = true
  if (row.publicUrl) {
    previewUrl.value = row.publicUrl
    return
  }
  previewLoading.value = true
  try {
    const res = await fileApi.getPresignedDownloadUrl(row.id)
    previewUrl.value = res.downloadUrl
  } catch (err) {
    showApiError(err, '获取预览链接失败')
  } finally {
    previewLoading.value = false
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

async function handleDownload(row: FileObjectItem) {
  try {
    await fileApi.downloadFile(row.id, row.originalName)
  } catch (err) {
    showApiError(err, '下载文件失败')
  }
}

async function handleDelete(row: FileObjectItem) {
  try {
    await ElMessageBox.confirm(`确定删除文件「${row.originalName}」吗？删除后将无法恢复。`, '删除文件', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await fileApi.deleteFile(row.id)
    await tableRef.value?.removeAndReload()
    ElMessage.success('文件已删除')
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '删除文件失败')
    }
  }
}
</script>

<template>
  <CudxPage
    title="文件管理"
    subtitle="基于 MinIO 的统一对象存储中心，支持中转上传、预签名直传与文件元数据治理"
  >
    <template #actions>
      <AuthPermission perm="sys:file:upload">
        <el-button type="primary" @click="openUploadDialog">+ 上传文件</el-button>
      </AuthPermission>
      <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="fileApi.listFiles"
      :query="query"
      row-key="id"
      error-message="加载文件列表失败"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.keyword"
          placeholder="搜索文件名 / 对象路径 / 上传人"
          clearable
          style="width: 260px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-select
          v-model="query.bizType"
          placeholder="业务分类"
          clearable
          style="width: 180px"
          @change="search"
        >
          <el-option
            v-for="item in BIZ_TYPE_OPTIONS"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
        <el-select
          v-model="query.accessLevel"
          placeholder="访问级别"
          clearable
          style="width: 130px"
          @change="search"
        >
          <el-option label="私有 (PRIVATE)" value="PRIVATE" />
          <el-option label="公开 (PUBLIC)" value="PUBLIC" />
        </el-select>
      </template>

      <el-table-column prop="originalName" label="文件名" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="file-name-cell">
            <span class="file-name">{{ row.originalName }}</span>
            <span class="file-mime">{{ row.contentType }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column prop="bizType" label="业务分类" width="145">
        <template #default="{ row }">
          <el-tag size="small" effect="plain">{{ row.bizType }}</el-tag>
        </template>
      </el-table-column>

      <el-table-column prop="sizeBytes" label="大小" width="105" align="right">
        <template #default="{ row }">
          {{ formatBytes(row.sizeBytes) }}
        </template>
      </el-table-column>

      <el-table-column prop="accessLevel" label="访问级别" width="100" align="center">
        <template #default="{ row }">
          <el-tag :type="row.accessLevel === 'PUBLIC' ? 'success' : 'info'" size="small">
            {{ row.accessLevel === 'PUBLIC' ? '公开' : '私有' }}
          </el-tag>
        </template>
      </el-table-column>

      <el-table-column prop="uploadStatus" label="状态" width="95" align="center">
        <template #default="{ row }">
          <el-tag :type="row.uploadStatus === 'READY' ? 'success' : 'warning'" size="small">
            {{ row.uploadStatus === 'READY' ? '就绪' : '上传中' }}
          </el-tag>
        </template>
      </el-table-column>

      <el-table-column prop="uploaderName" label="上传人" width="110" show-overflow-tooltip />

      <el-table-column prop="createdAt" label="上传时间" width="170">
        <template #default="{ row }">
          {{ formatTime(row.createdAt) }}
        </template>
      </el-table-column>

      <el-table-column label="操作" width="190" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:file:download">
            <el-button link type="primary" :disabled="row.uploadStatus !== 'READY'" @click="handlePreview(row)">
              预览/链接
            </el-button>
            <el-button link type="primary" :disabled="row.uploadStatus !== 'READY'" @click="handleDownload(row)">
              下载
            </el-button>
          </AuthPermission>
          <AuthPermission perm="sys:file:delete">
            <el-button link type="danger" @click="handleDelete(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <CudxDialog v-model="uploadDialogVisible" title="上传文件至 MinIO" width="540px">
      <el-form label-width="88px" style="margin-bottom: 12px">
        <el-form-item label="上传模式">
          <el-radio-group v-model="uploadConfig.mode">
            <el-radio value="proxy">服务端中转</el-radio>
            <el-radio value="presign">MinIO 预签名直传（支持秒传）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="业务分类">
          <el-select v-model="uploadConfig.bizType" style="width: 100%">
            <el-option
              v-for="item in BIZ_TYPE_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="访问级别">
          <el-radio-group v-model="uploadConfig.accessLevel">
            <el-radio value="PRIVATE">私有（需鉴权/临时链接）</el-radio>
            <el-radio value="PUBLIC">公开（免登录预览）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="uploadConfig.remark" placeholder="可选：记录文件用途" clearable />
        </el-form-item>
      </el-form>

      <CudxUpload
        :mode="uploadConfig.mode"
        :biz-type="uploadConfig.bizType"
        :access-level="uploadConfig.accessLevel"
        :remark="uploadConfig.remark"
        multiple
        @uploaded="handleUploaded"
      />

      <template #footer>
        <el-button @click="uploadDialogVisible = false">关闭</el-button>
      </template>
    </CudxDialog>

    <CudxDrawer
      v-model="previewDialogVisible"
      :title="previewFile ? `文件预览 - ${previewFile.originalName}` : '文件预览'"
      size="620px"
    >
      <div v-loading="previewLoading" class="preview-body">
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
        <el-button @click="previewDialogVisible = false">关闭</el-button>
      </template>
    </CudxDrawer>
  </CudxPage>
</template>

<style scoped>
.file-name-cell {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.file-name {
  font-weight: 500;
  color: #111827;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.file-mime {
  font-size: 12px;
  color: #9ca3af;
}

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
