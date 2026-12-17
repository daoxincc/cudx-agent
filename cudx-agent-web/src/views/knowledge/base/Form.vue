<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { kbApi } from '../../../api/kb'
import type { ModelDefinition } from '../../../api/model'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

const props = defineProps<{
  chunkStrategyOptions: Array<{ label: string; value: string }>
  embeddingModels: ModelDefinition[]
  rerankModels: ModelDefinition[]
}>()

const emit = defineEmits<{
  (e: 'created', id: string): void
}>()

const visible = ref(false)
const submitting = ref(false)

const form = reactive({
  name: '',
  description: '',
  embeddingModelId: '',
  rerankModelId: '',
  chunkStrategy: 'RECURSIVE',
  chunkDelimiter: '',
  chunkSize: 800,
  chunkOverlap: 120
})

function openCreate() {
  form.name = ''
  form.description = ''
  form.embeddingModelId = ''
  form.rerankModelId = ''
  form.chunkStrategy = 'RECURSIVE'
  form.chunkDelimiter = ''
  form.chunkSize = 800
  form.chunkOverlap = 120
  visible.value = true
}

async function handleSubmit() {
  if (!form.name.trim()) {
    return ElMessage.warning('请输入知识库名称')
  }
  submitting.value = true
  try {
    const created = await kbApi.createKb({
      name: form.name.trim(),
      description: form.description.trim(),
      embeddingModelId: form.embeddingModelId || null,
      rerankModelId: form.rerankModelId || null,
      chunkStrategy: form.chunkStrategy,
      chunkDelimiter: form.chunkDelimiter,
      chunkSize: form.chunkSize,
      chunkOverlap: form.chunkOverlap
    })
    visible.value = false
    ElMessage.success('知识库已创建')
    emit('created', created.id)
  } catch (err: any) {
    showApiError(err, '创建失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate })
</script>

<template>
  <CudxDialog v-model="visible" title="新建知识库" width="520px">
    <el-form :model="form" label-width="102px">
      <el-form-item label="知识库名称" required>
        <el-input v-model="form.name" placeholder="如 产品文档 / 技术规范" />
      </el-form-item>
      <el-form-item label="描述">
        <el-input v-model="form.description" placeholder="可选，简要说明知识库用途" />
      </el-form-item>
      <el-form-item label="向量模型">
        <el-select v-model="form.embeddingModelId" clearable placeholder="默认使用租户默认向量模型" style="width: 100%">
          <el-option v-for="m in props.embeddingModels" :key="m.id" :label="m.display_name" :value="m.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="精排模型">
        <el-select v-model="form.rerankModelId" clearable placeholder="可选，检索精排模型" style="width: 100%">
          <el-option v-for="m in props.rerankModels" :key="m.id" :label="m.display_name" :value="m.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="切块方案">
        <el-select v-model="form.chunkStrategy" style="width: 100%">
          <el-option v-for="opt in props.chunkStrategyOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="块大小">
        <el-input-number v-model="form.chunkSize" :min="150" :max="4000" :step="100" style="width: 160px" />
      </el-form-item>
      <el-form-item label="重叠字符">
        <el-input-number v-model="form.chunkOverlap" :min="0" :max="800" :step="20" style="width: 160px" />
      </el-form-item>
      <el-form-item v-if="form.chunkStrategy === 'PARAGRAPH'" label="自定义分隔符">
        <el-input v-model="form.chunkDelimiter" placeholder="默认空行，如 ---" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">创建</el-button>
    </template>
  </CudxDialog>
</template>
