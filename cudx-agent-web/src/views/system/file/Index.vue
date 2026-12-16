<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Download, Refresh, Upload, View } from '@element-plus/icons-vue'
import { fileApi, type FileAccessLevel, type FileObjectItem } from '../../../api/file'
import { showApiError } from '../../../utils/http'
import AuthPermission from '../../../components/AuthPermission.vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import UploadForm from './UploadForm.vue'
import PreviewDrawer from './PreviewDrawer.vue'

defineOptions({ name: 'SystemFilesView' })

const BIZ_TYPE_OPTIONS = [
  { label: '通用文件 (GENERAL)', value: 'GENERAL' },
  { label: '用户头像 (AVATAR)', value: 'AVATAR' },
  { label: '知识库文档 (KB_DOC)', value: 'KB_DOC' },
  { label: '对话附件 (CHAT_ATTACHMENT)', value: 'CHAT_ATTACHMENT' },
  { label: '审计归档 (AUDIT_ARCHIVE)', value: 'AUDIT_ARCHIVE' }
]

const tableRef = ref<InstanceType<typeof CudxTable<FileObjectItem>> | null>(null)
const uploadFormRef = ref<InstanceType<typeof UploadForm> | null>(null)
const previewDrawerRef = ref<InstanceType<typeof PreviewDrawer> | null>(null)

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

function formatTime(iso?: string) {
  if (!iso) return '-'
  return new Date(iso).toLocaleString('zh-CN', { hour12: false })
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
</script>

<template>
  <CudxPage
    title="文件管理"
    subtitle="统一对象存储与文件管理中心，支持服务端中转、预签名直传与文件元数据治理"
  >
    <template #actions>
      <AuthPermission perm="sys:file:upload">
        <el-button type="primary" :icon="Upload" @click="uploadFormRef?.open()">上传文件</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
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

      <el-table-column label="操作" width="230" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:file:download">
            <el-button
              link
              type="primary"
              :icon="View"
              :disabled="row.uploadStatus !== 'READY'"
              @click="previewDrawerRef?.open(row)"
            >
              预览/链接
            </el-button>
            <el-button
              link
              type="primary"
              :icon="Download"
              :disabled="row.uploadStatus !== 'READY'"
              @click="handleDownload(row)"
            >
              下载
            </el-button>
          </AuthPermission>
          <AuthPermission perm="sys:file:delete">
            <el-button link type="danger" :icon="Delete" @click="handleDelete(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <UploadForm
      ref="uploadFormRef"
      :biz-type-options="BIZ_TYPE_OPTIONS"
      @uploaded="handleUploaded"
    />
    <PreviewDrawer ref="previewDrawerRef" />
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
