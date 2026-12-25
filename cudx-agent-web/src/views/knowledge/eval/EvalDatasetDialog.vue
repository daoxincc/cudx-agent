<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Upload } from '@element-plus/icons-vue'
import CudxDialog from '@/components/CudxDialog.vue'
import { ragEvalApi, type ImportQueryPayload, type RagEvalDataset } from '@/api/ragEval'
import type { KnowledgeBase } from '@/api/kb'
import { showApiError } from '@/utils/http'

defineOptions({
  name: 'EvalDatasetDialog'
})

const props = defineProps<{
  modelValue: boolean
  mode: 'create' | 'import'
  kbs: KnowledgeBase[]
  dataset?: RagEvalDataset | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'saved', datasetId: string): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const title = computed(() => (props.mode === 'create' ? '新建评测集' : `导入评测条目 - ${props.dataset?.name || ''}`))

const formRef = ref<FormInstance>()
const submitting = ref(false)
const createForm = reactive({
  kbId: '',
  name: '',
  description: ''
})

const createRules: FormRules = {
  kbId: [{ required: true, message: '请选择关联知识库', trigger: 'change' }],
  name: [{ required: true, message: '请输入评测集名称', trigger: 'blur' }]
}

const rawText = ref('')
const replaceExisting = ref(false)
const parsedItems = ref<ImportQueryPayload[]>([])
const parseError = ref('')
const fileInputRef = ref<HTMLInputElement | null>(null)

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    if (props.mode === 'create') {
      createForm.kbId = props.kbs[0]?.id || ''
      createForm.name = ''
      createForm.description = ''
      formRef.value?.clearValidate()
    } else {
      rawText.value = ''
      replaceExisting.value = false
      parsedItems.value = []
      parseError.value = ''
    }
  }
)

function normalizeStringArray(val: unknown): string[] {
  if (!val) return []
  if (Array.isArray(val)) {
    return val.map((x) => String(x).trim()).filter(Boolean)
  }
  if (typeof val === 'object') {
    return Object.entries(val as Record<string, unknown>)
      .filter(([, score]) => Number(score) > 0)
      .map(([k]) => String(k).trim())
      .filter(Boolean)
  }
  return [String(val).trim()].filter(Boolean)
}

function mapRawRecord(obj: Record<string, unknown>): ImportQueryPayload | null {
  const queryText = String(obj.queryText ?? obj.query ?? obj.question ?? obj.text ?? '').trim()
  if (!queryText) return null
  const ood = Boolean(obj.ood ?? obj.isOod ?? obj.is_ood ?? false)
  const goldDocIds = normalizeStringArray(obj.goldDocIds ?? obj.gold_doc_ids ?? obj.goldPids)
  const goldDocNames = normalizeStringArray(obj.goldDocNames ?? obj.gold_doc_names ?? obj.goldFiles ?? obj.qrels)
  const goldChunkIds = normalizeStringArray(obj.goldChunkIds ?? obj.gold_chunk_ids)
  const tags = normalizeStringArray(obj.tags)
  const remark = obj.remark ? String(obj.remark) : ''
  return { queryText, ood, goldDocIds, goldDocNames, goldChunkIds, tags, remark }
}

function parseInputText() {
  parseError.value = ''
  parsedItems.value = []
  const text = rawText.value.trim()
  if (!text) return

  try {
    let rawList: unknown[] = []
    if (text.startsWith('[') || text.startsWith('{')) {
      try {
        const parsed = JSON.parse(text)
        if (Array.isArray(parsed)) {
          rawList = parsed
        } else if (parsed && typeof parsed === 'object') {
          const obj = parsed as Record<string, unknown>
          if (Array.isArray(obj.queries)) rawList = obj.queries
          else if (Array.isArray(obj.items)) rawList = obj.items
          else rawList = [obj]
        }
      } catch {
        rawList = text
          .split(/\r?\n/)
          .map((line) => line.trim())
          .filter(Boolean)
          .map((line) => JSON.parse(line))
      }
    } else {
      rawList = text
        .split(/\r?\n/)
        .map((line) => line.trim())
        .filter(Boolean)
        .map((line) => JSON.parse(line))
    }

    const items: ImportQueryPayload[] = []
    for (const entry of rawList) {
      if (entry && typeof entry === 'object') {
        const mapped = mapRawRecord(entry as Record<string, unknown>)
        if (mapped) items.push(mapped)
      }
    }
    if (items.length === 0) {
      parseError.value = '未解析到有效问句，请确认字段包含 query / queryText'
      return
    }
    parsedItems.value = items
  } catch (err) {
    parseError.value = `格式解析失败：${err instanceof Error ? err.message : '请检查 JSON / JSONL 语法'}`
  }
}

function triggerFileSelect() {
  fileInputRef.value?.click()
}

function handleFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  const reader = new FileReader()
  reader.onload = () => {
    rawText.value = typeof reader.result === 'string' ? reader.result : ''
    parseInputText()
  }
  reader.readAsText(file, 'utf-8')
  input.value = ''
}

async function handleConfirm() {
  if (props.mode === 'create') {
    const valid = await formRef.value?.validate().catch(() => false)
    if (!valid) return
    submitting.value = true
    try {
      const created = await ragEvalApi.createDataset({
        kbId: createForm.kbId,
        name: createForm.name.trim(),
        description: createForm.description.trim()
      })
      ElMessage.success('评测集创建成功')
      visible.value = false
      emit('saved', created.id)
    } catch (err) {
      showApiError(err, '创建评测集失败')
    } finally {
      submitting.value = false
    }
    return
  }

  if (!props.dataset) return
  parseInputText()
  if (parseError.value || parsedItems.value.length === 0) {
    ElMessage.warning(parseError.value || '请先输入或上传有效的评测集数据')
    return
  }
  submitting.value = true
  try {
    const res = await ragEvalApi.importQueries(props.dataset.id, {
      replaceExisting: replaceExisting.value,
      items: parsedItems.value
    })
    ElMessage.success(`成功导入 ${res.importedCount} 条评测 Query（当前共 ${res.queryCount} 条）`)
    visible.value = false
    emit('saved', props.dataset.id)
  } catch (err) {
    showApiError(err, '导入评测条目失败')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <CudxDialog
    v-model="visible"
    :title="title"
    :width="mode === 'create' ? '520px' : '720px'"
  >
    <el-form
      v-if="mode === 'create'"
      ref="formRef"
      :model="createForm"
      :rules="createRules"
      label-width="115px"
      label-position="right"
    >
      <el-form-item label="关联知识库" prop="kbId">
        <el-select v-model="createForm.kbId" placeholder="请选择目标知识库" filterable style="width: 100%">
          <el-option v-for="kb in kbs" :key="kb.id" :label="kb.name" :value="kb.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="评测集名称" prop="name">
        <el-input v-model="createForm.name" placeholder="例如：核心制度问答回归集 v1" maxlength="128" show-word-limit />
      </el-form-item>
      <el-form-item label="描述说明">
        <el-input v-model="createForm.description" type="textarea" :rows="3" placeholder="可选：记录数据来源与评测目标" />
      </el-form-item>
    </el-form>

    <div v-else class="import-panel">
      <div class="import-toolbar">
        <el-button :icon="Upload" @click="triggerFileSelect">从 JSON / JSONL 文件导入</el-button>
        <input
          ref="fileInputRef"
          type="file"
          accept=".json,.jsonl,.ndjson,.txt"
          style="display: none"
          @change="handleFileChange"
        />
        <el-checkbox v-model="replaceExisting">覆盖清空原有条目</el-checkbox>
        <span v-if="parsedItems.length > 0" class="parse-ok">
          已解析 {{ parsedItems.length }} 条（域外拒答题 {{ parsedItems.filter((i) => i.ood).length }} 条）
        </span>
      </div>

      <el-alert
        type="info"
        :closable="false"
        title="支持 JSON 数组、JSONL 或含 queries 字段的对象；每条需包含 query/queryText，可选 goldDocNames / goldDocIds / ood。"
      />

      <el-input
        v-model="rawText"
        type="textarea"
        :rows="11"
        placeholder='示例 JSONL：
{"query": "差旅住宿报销标准是多少？", "goldDocNames": ["差旅管理办法.md"], "ood": false}
{"query": "今天火星气温是多少？", "ood": true}'
        @blur="parseInputText"
      />

      <el-alert v-if="parseError" type="error" :closable="false" :title="parseError" />
    </div>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleConfirm">
        {{ mode === 'create' ? '创建' : '确认导入' }}
      </el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.import-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.import-toolbar {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}

.parse-ok {
  margin-left: auto;
  font-size: 13px;
  color: var(--el-color-success);
  font-weight: 500;
}
</style>
