<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { FileAccessLevel, FileObjectItem } from '../../../api/file'
import CudxDialog from '../../../components/CudxDialog.vue'
import CudxUpload from '../../../components/CudxUpload.vue'

defineProps<{
  bizTypeOptions: Array<{ label: string; value: string }>
}>()

const emit = defineEmits<{
  (e: 'uploaded', file: FileObjectItem): void
}>()

const visible = ref(false)
const config = reactive({
  mode: 'proxy' as 'proxy' | 'presign',
  bizType: 'GENERAL',
  accessLevel: 'PRIVATE' as FileAccessLevel,
  remark: ''
})

function open() {
  config.remark = ''
  visible.value = true
}

function handleUploaded(file: FileObjectItem) {
  ElMessage.success(`文件「${file.originalName}」上传成功`)
  emit('uploaded', file)
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" title="上传文件" width="540px">
    <el-form label-width="88px" style="margin-bottom: 12px">
      <el-form-item label="上传模式">
        <el-radio-group v-model="config.mode">
          <el-radio value="proxy">服务端中转</el-radio>
          <el-radio value="presign">预签名直传（支持秒传）</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="业务分类">
        <el-select v-model="config.bizType" style="width: 100%">
          <el-option
            v-for="item in bizTypeOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="访问级别">
        <el-radio-group v-model="config.accessLevel">
          <el-radio value="PRIVATE">私有（需鉴权/临时链接）</el-radio>
          <el-radio value="PUBLIC">公开（免登录预览）</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="config.remark" placeholder="可选：记录文件用途" clearable />
      </el-form-item>
    </el-form>

    <CudxUpload
      :mode="config.mode"
      :biz-type="config.bizType"
      :access-level="config.accessLevel"
      :remark="config.remark"
      multiple
      @uploaded="handleUploaded"
    />

    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
    </template>
  </CudxDialog>
</template>
