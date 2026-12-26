<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import type { FileAccessLevel, FileObjectItem } from '@/api/file'
import CudxDialog from '@/components/CudxDialog.vue'
import CudxUpload from '@/components/CudxUpload.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'

const emit = defineEmits<{
  (e: 'uploaded', file: FileObjectItem): void
}>()

const { t } = useI18n()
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
  ElMessage.success(t('system.file.uploadSuccess', { name: file.originalName }))
  emit('uploaded', file)
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="t('system.file.upload')" width="540px">
    <el-form label-width="100px" style="margin-bottom: 12px">
      <el-form-item :label="t('system.file.uploadMode')">
        <el-radio-group v-model="config.mode">
          <el-radio value="proxy">{{ t('system.file.modeProxy') }}</el-radio>
          <el-radio value="presign">{{ t('system.file.modePresign') }}</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item :label="t('system.file.bizType')">
        <BizDictSelect v-model="config.bizType" code="file_biz_type" :clearable="false" />
      </el-form-item>
      <el-form-item :label="t('system.file.accessLevel')">
        <BizDictRadio v-model="config.accessLevel" code="file_access_level" />
      </el-form-item>
      <el-form-item :label="t('common.remark')">
        <el-input v-model="config.remark" :placeholder="t('system.file.remarkPlaceholder')" clearable />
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
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
    </template>
  </CudxDialog>
</template>
