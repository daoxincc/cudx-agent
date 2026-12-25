<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import CudxDialog from '@/components/CudxDialog.vue'
import { ragEvalApi, type RagEvalDataset, type RagEvalRun } from '@/api/ragEval'
import type { KnowledgeBase } from '@/api/kb'
import { showApiError } from '@/utils/http'

defineOptions({
  name: 'EvalRunDialog'
})

const props = defineProps<{
  modelValue: boolean
  dataset: RagEvalDataset | null
  kbs: KnowledgeBase[]
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'started', run: RagEvalRun): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const formRef = ref<FormInstance>()
const submitting = ref(false)
const overrideParams = ref(false)

const form = reactive({
  kbId: '',
  runName: '',
  topK: 10,
  traceTopN: 20,
  enableRerank: true,
  vectorWeight: 0.7,
  keywordWeight: 0.3,
  minScoreThreshold: 0.25,
  adjacentWindow: 0,
  rerankTopN: 20,
  maxChunksPerDoc: 1
})

const rules: FormRules = {
  kbId: [{ required: true, message: '请选择目标知识库', trigger: 'change' }]
}

watch(
  () => props.modelValue,
  (open) => {
    if (!open || !props.dataset) return
    overrideParams.value = false
    form.kbId = props.dataset.kbId
    form.runName = ''
    form.topK = 10
    form.traceTopN = 20
    syncKbDefaults(form.kbId)
  }
)

function syncKbDefaults(kbId: string) {
  const kb = props.kbs.find((item) => item.id === kbId)
  const cfg = kb?.retrieval_config
  form.enableRerank = cfg?.enableRerank ?? true
  form.vectorWeight = cfg?.vectorWeight ?? 0.7
  form.keywordWeight = cfg?.keywordWeight ?? 0.3
  form.minScoreThreshold = cfg?.minScoreThreshold ?? 0.25
  form.adjacentWindow = cfg?.adjacentWindow ?? 0
  form.rerankTopN = cfg?.rerankTopN ?? 20
  form.maxChunksPerDoc = cfg?.maxChunksPerDoc ?? 1
}

async function handleConfirm() {
  if (!props.dataset) return
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return
  submitting.value = true
  try {
    const run = await ragEvalApi.startRun({
      datasetId: props.dataset.id,
      kbId: form.kbId,
      runName: form.runName.trim() || undefined,
      topK: form.topK,
      traceTopN: form.traceTopN,
      ...(overrideParams.value
        ? {
            enableRerank: form.enableRerank,
            vectorWeight: form.vectorWeight,
            keywordWeight: form.keywordWeight,
            minScoreThreshold: form.minScoreThreshold,
            adjacentWindow: form.adjacentWindow,
            rerankTopN: form.rerankTopN,
            maxChunksPerDoc: form.maxChunksPerDoc
          }
        : {})
    })
    ElMessage.success('评测实验已启动，后台正在采样计算')
    visible.value = false
    emit('started', run)
  } catch (err) {
    showApiError(err, '发起评测实验失败')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <CudxDialog
    v-model="visible"
    title="发起检索评测实验"
    width="580px"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="130px" label-position="right">
      <el-form-item label="当前评测集">
        <el-input :model-value="`${dataset?.name || ''}（共 ${dataset?.queryCount || 0} 条）`" disabled />
      </el-form-item>
      <el-form-item label="目标知识库" prop="kbId">
        <el-select v-model="form.kbId" filterable style="width: 100%" @change="syncKbDefaults">
          <el-option v-for="kb in kbs" :key="kb.id" :label="kb.name" :value="kb.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="实验名称">
        <el-input v-model="form.runName" placeholder="留空则按时间自动命名，例如：权重0.8消融实验" maxlength="128" />
      </el-form-item>
      <el-form-item label="评估截断 Top-K">
        <el-input-number v-model="form.topK" :min="1" :max="50" style="width: 100%" />
      </el-form-item>
      <el-form-item label="候选采样 Top-N">
        <el-input-number v-model="form.traceTopN" :min="5" :max="50" style="width: 100%" />
      </el-form-item>
      <el-form-item label="覆写检索参数">
        <el-switch v-model="overrideParams" active-text="本次实验临时调参（不影响线上配置）" />
      </el-form-item>

      <template v-if="overrideParams">
        <el-form-item label="启用精排模型">
          <el-switch v-model="form.enableRerank" />
        </el-form-item>
        <el-form-item label="向量路权重">
          <el-input-number v-model="form.vectorWeight" :min="0" :max="1" :step="0.05" :precision="2" style="width: 100%" />
        </el-form-item>
        <el-form-item label="词法路权重">
          <el-input-number v-model="form.keywordWeight" :min="0" :max="1" :step="0.05" :precision="2" style="width: 100%" />
        </el-form-item>
        <el-form-item label="相关性阈值">
          <el-input-number v-model="form.minScoreThreshold" :min="0" :max="1" :step="0.05" :precision="2" style="width: 100%" />
        </el-form-item>
        <el-form-item label="邻接扩展窗口">
          <el-input-number v-model="form.adjacentWindow" :min="0" :max="2" style="width: 100%" />
        </el-form-item>
        <el-form-item label="精排候选池 Top-N">
          <el-input-number v-model="form.rerankTopN" :min="0" :max="50" :step="5" style="width: 100%" />
        </el-form-item>
        <el-form-item label="单文档主切片配额">
          <el-input-number v-model="form.maxChunksPerDoc" :min="0" :max="10" :step="1" style="width: 100%" />
        </el-form-item>
      </template>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleConfirm">开始评测</el-button>
    </template>
  </CudxDialog>
</template>
