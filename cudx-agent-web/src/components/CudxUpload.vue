<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage, type UploadRequestOptions } from 'element-plus'
import { UploadFilled } from '@element-plus/icons-vue'
import { fileApi, type FileAccessLevel, type FileObjectItem } from '../api/file'
import { showApiError } from '../utils/http'

defineOptions({
  name: 'CudxUpload'
})

const props = withDefaults(
  defineProps<{
    /** 上传模式：proxy（服务端中转，适合中小文件） / presign（MinIO 预签名直传，支持秒传） */
    mode?: 'proxy' | 'presign'
    /** 业务分类标识 */
    bizType?: string
    /** 关联业务单据 ID */
    bizId?: string
    /** 访问级别 */
    accessLevel?: FileAccessLevel
    /** 备注信息 */
    remark?: string
    /** 允许的文件类型（同 input accept） */
    accept?: string
    /** 是否支持多选 */
    multiple?: boolean
    /** 单文件最大体积（MB） */
    maxSizeMb?: number
    /** 拖拽区提示语 */
    tip?: string
    /** 是否禁用 */
    disabled?: boolean
  }>(),
  {
    mode: 'proxy',
    bizType: 'GENERAL',
    accessLevel: 'PRIVATE',
    multiple: false,
    maxSizeMb: 100,
    disabled: false
  }
)

const emit = defineEmits<{
  (e: 'uploaded', file: FileObjectItem): void
  (e: 'error', err: unknown): void
}>()

const uploadingCount = ref(0)

function beforeUpload(rawFile: File) {
  if (props.maxSizeMb > 0 && rawFile.size > props.maxSizeMb * 1024 * 1024) {
    ElMessage.warning(`文件「${rawFile.name}」超过大小限制（最大 ${props.maxSizeMb} MB）`)
    return false
  }
  return true
}

async function handleHttpRequest(options: UploadRequestOptions) {
  const rawFile = options.file as File
  uploadingCount.value += 1
  try {
    const uploadOpts = {
      bizType: props.bizType,
      bizId: props.bizId,
      accessLevel: props.accessLevel,
      remark: props.remark
    }
    const result =
      props.mode === 'presign'
        ? await fileApi.uploadViaPresign(rawFile, uploadOpts)
        : await fileApi.uploadFile(rawFile, uploadOpts)
    emit('uploaded', result)
    options.onSuccess?.(result)
  } catch (err: any) {
    showApiError(err, `上传「${rawFile.name}」失败`)
    emit('error', err)
    options.onError?.(err)
  } finally {
    uploadingCount.value = Math.max(0, uploadingCount.value - 1)
  }
}

defineExpose({
  uploadingCount
})
</script>

<template>
  <el-upload
    drag
    action="#"
    :accept="accept"
    :multiple="multiple"
    :disabled="disabled"
    :show-file-list="false"
    :before-upload="beforeUpload"
    :http-request="handleHttpRequest"
  >
    <el-icon class="el-icon--upload"><UploadFilled /></el-icon>
    <div class="el-upload__text">
      将文件拖拽到此处，或 <em>点击选择文件</em>
    </div>
    <template #tip>
      <div class="el-upload__tip cudx-upload-tip">
        <span>
          {{
            tip ||
            `当前模式：${mode === 'presign' ? 'MinIO 预签名直传（支持 SHA-256 秒传）' : '服务端中转上传'}，单文件上限 ${maxSizeMb} MB`
          }}
        </span>
        <span v-if="uploadingCount > 0" class="cudx-upload-status">
          正在上传 {{ uploadingCount }} 个文件...
        </span>
      </div>
    </template>
  </el-upload>
</template>

<style scoped>
.cudx-upload-tip {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.cudx-upload-status {
  color: var(--el-color-primary);
  font-weight: 500;
}
</style>
