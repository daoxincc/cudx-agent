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
    // 下载文件失败
    showApiError(err, t('system.file.downloadFailed'))
  }
}

async function handleDelete(row: FileObjectItem) {
  try {
    // 确定删除文件「{name}」吗？删除后将无法恢复。 / 删除文件
    await ElMessageBox.confirm(t('system.file.deleteConfirm', { name: row.originalName }), t('system.file.deleteTitle'), {
      type: 'warning',
      // 删除
      confirmButtonText: t('common.delete'),
      // 取消
      cancelButtonText: t('common.cancel')
    })
    await fileApi.deleteFile(row.id)
    await tableRef.value?.removeAndReload()
    // 文件已删除
    ElMessage.success(t('system.file.deleteSuccess'))
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 删除文件失败
      showApiError(err, t('system.file.deleteFailed'))
    }
  }
}
const { t } = useI18n()
</script>

<template>
  <!-- 文件管理 / 统一管理平台上传文档与多媒体文件，支持在线预览与短期分享 -->
  <CudxPage :title="t('system.file.title')" :subtitle="t('system.file.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:file:upload">
        <!-- 上传文件 -->
        <el-button type="primary" :icon="Upload" @click="uploadFormRef?.open()">{{ t('system.file.upload') }}</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载文件列表失败 -->
    <CudxTable
      ref="tableRef"
      :request="fileApi.listFiles"
      :query="query"
      row-key="id"
      :error-message="t('system.file.loadFailed')"
    >
      <template #search="{ search }">
        <!-- 搜索文件名 / 对象路径 / 上传人 -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('system.file.searchPlaceholder')"
          clearable
          style="width: 260px"
          @keyup.enter="search"
          @clear="search"
        />
        <!-- 业务分类 -->
        <BizDictSelect
          v-model="query.bizType"
          code="file_biz_type"
          :placeholder="t('system.file.bizType')"
          style="width: 160px"
          @change="search"
        />
        <!-- 访问级别 -->
        <BizDictSelect
          v-model="query.accessLevel"
          code="file_access_level"
          :placeholder="t('system.file.accessLevel')"
          style="width: 130px"
          @change="search"
        />
      </template>

      <!-- 文件名 -->
      <el-table-column prop="originalName" :label="t('system.file.fileName')" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="file-name-cell">
            <span class="file-name">{{ row.originalName }}</span>
            <span class="file-mime">{{ row.contentType }}</span>
          </div>
        </template>
      </el-table-column>

      <!-- 业务分类 -->
      <el-table-column prop="bizType" :label="t('system.file.bizType')" width="145">
        <template #default="{ row }">
          <BizDictTag code="file_biz_type" :value="row.bizType" effect="plain" />
        </template>
      </el-table-column>

      <!-- 大小 -->
      <el-table-column prop="sizeBytes" :label="t('system.file.fileSize')" width="105" align="right">
        <template #default="{ row }">
          {{ formatBytes(row.sizeBytes) }}
        </template>
      </el-table-column>

      <!-- 访问级别 -->
      <el-table-column prop="accessLevel" :label="t('system.file.accessLevel')" width="100" align="center">
        <template #default="{ row }">
          <BizDictTag code="file_access_level" :value="row.accessLevel" />
        </template>
      </el-table-column>

      <!-- 状态 -->
      <el-table-column prop="uploadStatus" :label="t('common.status')" width="95" align="center">
        <template #default="{ row }">
          <el-tag :type="row.uploadStatus === 'READY' ? 'success' : 'warning'" size="small">
            <!-- 就绪 / 上传中 -->
            {{ row.uploadStatus === 'READY' ? t('system.file.statusReady') : t('system.file.statusUploading') }}
          </el-tag>
        </template>
      </el-table-column>

      <!-- 上传人 -->
      <el-table-column prop="uploaderName" :label="t('system.file.uploader')" width="110" show-overflow-tooltip />

      <!-- 上传时间 -->
      <el-table-column prop="createdAt" :label="t('system.file.uploadedAt')" width="170">
        <template #default="{ row }">
          {{ formatDateTime(row.createdAt) }}
        </template>
      </el-table-column>

      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="230" fixed="right">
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
              <!-- 预览 -->
              {{ t('system.file.preview') }}
            </el-button>
            <el-button
              link
              size="small"
              type="primary"
              :icon="Download"
              :disabled="row.uploadStatus !== 'READY'"
              @click="handleDownload(row)"
            >
              <!-- 下载 -->
              {{ t('common.download') }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="sys:file:delete">
            <!-- 删除 -->
            <el-button link size="small" type="danger" :icon="Delete" @click="handleDelete(row)">{{ t('common.delete') }}</el-button>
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
  color: var(--cudx-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.file-mime {
  font-size: 12px;
  color: var(--cudx-text-placeholder);
}
</style>
