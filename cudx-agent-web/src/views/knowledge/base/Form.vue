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
  chunkOverlap: 120,
  enableContextPrefix: true,
  preserveTableHeader: true,
  stripPdfHeaderFooter: true,
  vectorWeight: 0.65,
  minScoreThreshold: 0,
  adjacentWindow: 0,
  enableRerank: false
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
  form.enableContextPrefix = true
  form.preserveTableHeader = true
  form.stripPdfHeaderFooter = true
  form.vectorWeight = 0.65
  form.minScoreThreshold = 0
  form.adjacentWindow = 0
  form.enableRerank = false
  visible.value = true
}

async function handleSubmit() {
  if (!form.name.trim()) {
    return ElMessage.warning('请输入知识库名称')
  }
  submitting.value = true
  try {
    const vectorWeight = Number(form.vectorWeight.toFixed(2))
    const keywordWeight = Number((1 - vectorWeight).toFixed(2))
    const created = await kbApi.createKb({
      name: form.name.trim(),
      description: form.description.trim(),
      embeddingModelId: form.embeddingModelId || null,
      rerankModelId: form.rerankModelId || null,
      chunkStrategy: form.chunkStrategy,
      chunkDelimiter: form.chunkDelimiter,
      chunkSize: form.chunkSize,
      chunkOverlap: form.chunkOverlap,
      ingestionConfig: {
        parseMode: 'STANDARD',
        enableContextPrefix: form.enableContextPrefix,
        preserveTableHeader: form.preserveTableHeader,
        stripPdfHeaderFooter: form.stripPdfHeaderFooter
      },
      retrievalConfig: {
        vectorWeight,
        keywordWeight,
        minScoreThreshold: form.minScoreThreshold,
        adjacentWindow: form.adjacentWindow,
        enableRerank: form.enableRerank
      }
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
  <CudxDialog v-model="visible" title="新建知识库" width="580px">
    <el-form :model="form" label-width="116px">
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
      <el-form-item label="块大小 / 重叠">
        <div style="display: flex; gap: 10px; align-items: center">
          <el-input-number v-model="form.chunkSize" :min="150" :max="4000" :step="100" style="width: 145px" />
          <span style="font-size: 12px; color: #64748b">字 / 重叠</span>
          <el-input-number v-model="form.chunkOverlap" :min="0" :max="800" :step="20" style="width: 130px" />
        </div>
      </el-form-item>
      <el-form-item v-if="form.chunkStrategy === 'PARAGRAPH'" label="自定义分隔符">
        <el-input v-model="form.chunkDelimiter" placeholder="默认空行，如 ---" />
      </el-form-item>
      <el-divider content-position="left">解析与召回增强</el-divider>
      <el-form-item label="文档解析增强">
        <div style="display: flex; flex-wrap: wrap; gap: 14px">
          <el-checkbox v-model="form.enableContextPrefix">上下文锚点增强</el-checkbox>
          <el-checkbox v-model="form.preserveTableHeader">表格表头复写保护</el-checkbox>
          <el-checkbox v-model="form.stripPdfHeaderFooter">PDF 页眉页脚去噪</el-checkbox>
        </div>
      </el-form-item>
      <el-form-item label="语义/词法权重">
        <div style="width: 100%; display: flex; align-items: center; gap: 12px">
          <el-slider v-model="form.vectorWeight" :min="0" :max="1" :step="0.05" style="flex: 1" />
          <span style="font-size: 12px; color: #475569; min-width: 125px">
            语义 {{ Math.round(form.vectorWeight * 100) }}% / 词法 {{ Math.round((1 - form.vectorWeight) * 100) }}%
          </span>
        </div>
      </el-form-item>
      <el-form-item label="相关性阈值">
        <div style="display: flex; gap: 12px; align-items: center">
          <el-input-number v-model="form.minScoreThreshold" :min="0" :max="1" :step="0.05" :precision="2" style="width: 130px" />
          <span style="font-size: 12px; color: #64748b">邻接窗口</span>
          <el-select v-model="form.adjacentWindow" style="width: 110px">
            <el-option :value="0" label="关闭" />
            <el-option :value="1" label="前后各 1 块" />
            <el-option :value="2" label="前后各 2 块" />
          </el-select>
        </div>
      </el-form-item>
      <el-form-item label="默认开启精排">
        <el-switch v-model="form.enableRerank" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">创建</el-button>
    </template>
  </CudxDialog>
</template>
