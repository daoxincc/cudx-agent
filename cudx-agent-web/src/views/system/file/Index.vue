<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Download, Refresh, Upload, View } from '@element-plus/icons-vue'
import { fileApi, type FileAccessLevel, type FileObjectItem } from '@/api/file'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import AuthPermission from '@/components/AuthPermission.vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import CudxFilePreview from '@/components/CudxFilePreview.vue'
import UploadForm from './UploadForm.vue'

defineOptions({ name: 'SystemFilesView' })

const tableRef = ref<CudxTableInstance<FileObjectItem> | null>(null)
const uploadFormRef = ref<InstanceType<typeof UploadForm> | null>(null)
const filePreviewRef = ref<InstanceType<typeof CudxFilePreview> | null>(null)

const query = reactive({
  keyword: '',
  bizType: '',
  accessLevel: '' as '' | FileAccessLevel
})

function formatBytes(bytes?: number) {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  const idx = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1)
  const value = bytes / Math.pow(1024, idx)
  return `${value >= 100 || idx === 0 ? value.toFixed(0) : value.toFixed(2)} ${units[idx]}`
}

async function handleUploaded() {
  await tableRef.value?.reload()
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
const { t } = useI18n()
</script>

<template>
  <CudxPage :title="t('system.file.title')" :subtitle="t('system.file.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:file:upload">
        <el-button type="primary" :icon="Upload" @click="uploadFormRef?.open()">{{ t('system.file.upload') }}</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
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
        <BizDictSelect
          v-model="query.bizType"
          code="file_biz_type"
          placeholder="业务分类"
          style="width: 160px"
          @change="search"
        />
        <BizDictSelect
          v-model="query.accessLevel"
          code="file_access_level"
          placeholder="访问级别"
          style="width: 130px"
          @change="search"
        />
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
          <BizDictTag code="file_biz_type" :value="row.bizType" effect="plain" />
        </template>
      </el-table-column>

      <el-table-column prop="sizeBytes" label="大小" width="105" align="right">
        <template #default="{ row }">
          {{ formatBytes(row.sizeBytes) }}
        </template>
      </el-table-column>

      <el-table-column prop="accessLevel" label="访问级别" width="100" align="center">
        <template #default="{ row }">
          <BizDictTag code="file_access_level" :value="row.accessLevel" />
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
          {{ formatDateTime(row.createdAt) }}
        </template>
      </el-table-column>

      <el-table-column label="操作" width="230" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:file:download">
            <el-button
              link
              size="small"
              type="primary"
              :icon="View"
              :disabled="row.uploadStatus !== 'READY'"
              @click="filePreviewRef?.open(row)"
            >
              预览
            </el-button>
            <el-button
              link
              size="small"
              type="primary"
              :icon="Download"
              :disabled="row.uploadStatus !== 'READY'"
              @click="handleDownload(row)"
            >
              下载
            </el-button>
          </AuthPermission>
          <AuthPermission perm="sys:file:delete">
            <el-button link size="small" type="danger" :icon="Delete" @click="handleDelete(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <UploadForm ref="uploadFormRef" @uploaded="handleUploaded" />
    <CudxFilePreview ref="filePreviewRef" />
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
</style>
