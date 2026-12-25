<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Plus, Upload } from '@element-plus/icons-vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import CudxDialog from '@/components/CudxDialog.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import AuthPermission from '@/components/AuthPermission.vue'
import { ragEvalApi, type RagEvalDataset, type RagEvalQueryItem } from '@/api/ragEval'
import { formatDateTime } from '@/utils/date'
import { showApiError } from '@/utils/http'

defineOptions({
  name: 'EvalDatasetDrawer'
})

const props = defineProps<{
  modelValue: boolean
  dataset: RagEvalDataset | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'open-import'): void
  (e: 'changed'): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const tableRef = ref<CudxTableInstance<RagEvalQueryItem> | null>(null)
const queryParams = reactive<{
  keyword: string
  ood?: boolean
}>({
  keyword: '',
  ood: undefined
})

// 单条新增弹窗
const addDialogVisible = ref(false)
const adding = ref(false)
const addForm = reactive({
  queryText: '',
  ood: false,
  goldDocNamesText: '',
  tagsText: '',
  remark: ''
})

watch(
  () => [props.modelValue, props.dataset?.id] as const,
  ([open, id]) => {
    if (open && id) {
      tableRef.value?.reload(true)
    }
  }
)

function fetchQueries(params: Record<string, unknown>) {
  if (!props.dataset?.id) {
    return Promise.resolve({ records: [], total: 0, pageNum: 1, pageSize: 20 })
  }
  return ragEvalApi.pageQueries(props.dataset.id, params)
}

function openAddDialog() {
  addForm.queryText = ''
  addForm.ood = false
  addForm.goldDocNamesText = ''
  addForm.tagsText = ''
  addForm.remark = ''
  addDialogVisible.value = true
}

function splitLinesOrCommas(raw: string): string[] {
  return raw
    .split(/[\r\n,，]+/)
    .map((s) => s.trim())
    .filter(Boolean)
}

async function handleAddSingle() {
  if (!props.dataset) return
  if (!addForm.queryText.trim()) {
    ElMessage.warning('请输入评测问句')
    return
  }
  adding.value = true
  try {
    await ragEvalApi.importQueries(props.dataset.id, {
      replaceExisting: false,
      items: [
        {
          queryText: addForm.queryText.trim(),
          ood: addForm.ood,
          goldDocNames: addForm.ood ? [] : splitLinesOrCommas(addForm.goldDocNamesText),
          tags: splitLinesOrCommas(addForm.tagsText),
          remark: addForm.remark.trim()
        }
      ]
    })
    ElMessage.success('已添加评测 Query')
    addDialogVisible.value = false
    tableRef.value?.reload(true)
    emit('changed')
  } catch (err) {
    showApiError(err, '添加评测 Query 失败')
  } finally {
    adding.value = false
  }
}

async function handleDeleteQuery(row: RagEvalQueryItem) {
  if (!props.dataset) return
  try {
    await ElMessageBox.confirm('确认删除该条评测 Query？', '删除确认', { type: 'warning' })
    await ragEvalApi.deleteQuery(props.dataset.id, row.id)
    ElMessage.success('已删除评测条目')
    tableRef.value?.removeAndReload(1)
    emit('changed')
  } catch (err) {
    if (err !== 'cancel') showApiError(err, '删除评测条目失败')
  }
}

defineExpose({
  reload: () => tableRef.value?.reload(true)
})
</script>

<template>
  <CudxDrawer v-model="visible" :title="`评测集管理 - ${dataset?.name || ''}`" size="78%">
    <div v-if="dataset" class="dataset-drawer">
      <div class="dataset-meta">
        <div class="meta-info">
          <span>关联知识库：<strong>{{ dataset.kbName || '-' }}</strong></span>
          <span>条目总数：<strong>{{ dataset.queryCount }}</strong></span>
          <span>域外拒答题：<strong>{{ dataset.oodCount }}</strong></span>
          <span v-if="dataset.description" class="meta-desc">说明：{{ dataset.description }}</span>
        </div>
        <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
          <div class="meta-actions">
            <el-button :icon="Plus" type="primary" @click="openAddDialog">新增单条 Query</el-button>
            <el-button :icon="Upload" @click="emit('open-import')">批量导入</el-button>
          </div>
        </AuthPermission>
      </div>

      <div class="drawer-table-wrap">
        <CudxTable
          ref="tableRef"
          :request="fetchQueries"
          :query="queryParams"
          row-key="id"
          :default-page-size="20"
        >
          <template #search>
            <el-form-item label="问句关键词">
              <el-input v-model="queryParams.keyword" placeholder="搜索评测问句" clearable style="width: 220px" />
            </el-form-item>
            <el-form-item label="题目类型">
              <el-select v-model="queryParams.ood" placeholder="全部" clearable style="width: 130px">
                <el-option label="常规检索题" :value="false" />
                <el-option label="域外拒答题" :value="true" />
              </el-select>
            </el-form-item>
          </template>

          <el-table-column prop="queryText" label="评测问句" min-width="280" show-overflow-tooltip />
          <el-table-column label="类型" width="96" align="center">
            <template #default="{ row }">
              <el-tag size="small" :type="row.ood ? 'warning' : 'info'">{{ row.ood ? '域外题' : '常规题' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="标注正例文档（Gold）" min-width="220">
            <template #default="{ row }">
              <div v-if="row.ood" class="muted-text">域外题无需正例</div>
              <div v-else class="gold-tags">
                <el-tag
                  v-for="name in [...(row.goldDocNames || []), ...(row.goldDocIds || [])]"
                  :key="name"
                  size="small"
                  type="success"
                  effect="plain"
                >
                  {{ name }}
                </el-tag>
                <span v-if="!(row.goldDocNames?.length || row.goldDocIds?.length)" class="muted-text">-</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="标签" width="140">
            <template #default="{ row }">
              <div class="gold-tags">
                <el-tag v-for="t in row.tags || []" :key="t" size="small" effect="light">{{ t }}</el-tag>
                <span v-if="!row.tags?.length" class="muted-text">-</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="创建时间" width="165" align="center">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="90" fixed="right" align="center">
            <template #default="{ row }">
              <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
                <el-button link size="small" type="danger" :icon="Delete" @click="handleDeleteQuery(row)">
                  删除
                </el-button>
              </AuthPermission>
            </template>
          </el-table-column>
        </CudxTable>
      </div>
    </div>

    <CudxDialog v-model="addDialogVisible" title="新增单条评测 Query" width="560px">
      <el-form :model="addForm" label-width="120px" label-position="right">
        <el-form-item label="评测问句" required>
          <el-input v-model="addForm.queryText" type="textarea" :rows="3" placeholder="请输入待评测的自然语言问句" />
        </el-form-item>
        <el-form-item label="域外拒答题">
          <el-switch v-model="addForm.ood" active-text="知识库中无答案，应触发拒答" />
        </el-form-item>
        <el-form-item v-if="!addForm.ood" label="正例文档名">
          <el-input
            v-model="addForm.goldDocNamesText"
            type="textarea"
            :rows="2"
            placeholder="多个文档名用换行或逗号分隔，需与知识库文档文件名一致"
          />
        </el-form-item>
        <el-form-item label="自定义标签">
          <el-input v-model="addForm.tagsText" placeholder="可选，多个标签用逗号分隔，例如：多跳,制度" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="addForm.remark" placeholder="可选：记录来源或预期要点" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="addDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="adding" @click="handleAddSingle">保存</el-button>
      </template>
    </CudxDialog>
  </CudxDrawer>
</template>

<style scoped>
.dataset-drawer {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow: hidden;
}

.dataset-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-radius: 6px;
  background: var(--el-fill-color-light);
  flex-shrink: 0;
}

.meta-info {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  font-size: 13px;
  color: var(--el-text-color-regular);
}

.meta-desc {
  color: var(--el-text-color-secondary);
}

.meta-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.drawer-table-wrap {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.gold-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.muted-text {
  color: var(--el-text-color-placeholder);
  font-size: 12px;
}
</style>
