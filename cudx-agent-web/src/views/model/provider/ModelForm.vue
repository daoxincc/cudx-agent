<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { modelApi, type ModelProvider } from '../../../api/model'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

const props = defineProps<{
  providers: ModelProvider[]
}>()

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const visible = ref(false)
const submitting = ref(false)
const form = reactive({
  providerId: '',
  modelName: '',
  displayName: '',
  modelType: 'CHAT',
  supportsToolCalling: true,
  supportsThinking: false,
  isDefault: false
})

function openCreate() {
  form.providerId = props.providers[0]?.id || ''
  form.modelName = ''
  form.displayName = ''
  form.modelType = 'CHAT'
  form.supportsToolCalling = true
  form.supportsThinking = false
  form.isDefault = false
  visible.value = true
}

async function handleSubmit() {
  if (!form.providerId || !form.modelName.trim()) {
    return ElMessage.warning('请选择供应商并填写模型名')
  }
  submitting.value = true
  try {
    await modelApi.createModel({ ...form })
    visible.value = false
    ElMessage.success('模型已添加')
    emit('submitted')
  } catch (err: any) {
    showApiError(err, '添加模型失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate })
</script>

<template>
  <CudxDialog v-model="visible" title="添加模型" width="480px">
    <el-form :model="form" label-width="92px">
      <el-form-item label="供应商" required>
        <el-select v-model="form.providerId" style="width: 100%">
          <el-option v-for="p in props.providers" :key="p.id" :label="p.name" :value="p.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="Model ID" required>
        <el-input v-model="form.modelName" placeholder="如 gpt-4o / qwen2.5:7b" />
      </el-form-item>
      <el-form-item label="显示名">
        <el-input v-model="form.displayName" placeholder="展示名称" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">确定</el-button>
    </template>
  </CudxDialog>
</template>
