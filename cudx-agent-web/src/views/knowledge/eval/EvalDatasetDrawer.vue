<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Upload } from '@element-plus/icons-vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import CudxDialog from '@/components/CudxDialog.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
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

const { t } = useI18n()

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
    // 请输入评测问句
    ElMessage.warning(t('knowledge.eval.queryTextRequired'))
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
    // 已添加评测 Query
    ElMessage.success(t('knowledge.eval.queryAdded'))
    addDialogVisible.value = false
    tableRef.value?.reload(true)
    emit('changed')
  } catch (err) {
    // 添加评测 Query 失败
    showApiError(err, t('knowledge.eval.addQueryFailed'))
  } finally {
    adding.value = false
  }
}

async function handleDeleteQuery(row: RagEvalQueryItem) {
  if (!props.dataset) return
  try {
    // 确认删除该条评测 Query？ / 删除确认
    await ElMessageBox.confirm(t('knowledge.eval.deleteQueryConfirm'), t('knowledge.eval.deleteConfirmTitle'), {
      type: 'warning'
    })
    await ragEvalApi.deleteQuery(props.dataset.id, row.id)
    // 已删除评测条目
    ElMessage.success(t('knowledge.eval.queryDeleted'))
    tableRef.value?.removeAndReload(1)
    emit('changed')
  } catch (err) {
    // 删除评测条目失败
    if (err !== 'cancel') showApiError(err, t('knowledge.eval.deleteQueryFailed'))
  }
}

defineExpose({
  reload: () => tableRef.value?.reload(true)
})
</script>

<template>
  <!-- 评测集管理 - {name} -->
  <CudxDrawer v-model="visible" :title="t('knowledge.eval.datasetDrawerTitle', { name: dataset?.name || '' })" size="78%">
    <div v-if="dataset" class="dataset-drawer">
      <div class="dataset-meta">
        <div class="meta-info">
          <!-- 关联知识库： -->
          <span>{{ t('knowledge.eval.metaLinkedKb') }}<strong>{{ dataset.kbName || '-' }}</strong></span>
          <!-- 条目总数： -->
          <span>{{ t('knowledge.eval.metaTotalQueries') }}<strong>{{ dataset.queryCount }}</strong></span>
          <!-- 域外拒答题： -->
          <span>{{ t('knowledge.eval.metaOodQueries') }}<strong>{{ dataset.oodCount }}</strong></span>
          <span v-if="dataset.description" class="meta-desc">
            <!-- 说明：{desc} -->
            {{ t('knowledge.eval.metaDesc', { desc: dataset.description }) }}
          </span>
        </div>
        <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
          <div class="meta-actions">
            <!-- 新增单条 Query -->
            <el-button :icon="Plus" type="primary" @click="openAddDialog">{{ t('knowledge.eval.addSingleQueryBtn') }}</el-button>
            <!-- 批量导入 -->
            <el-button :icon="Upload" @click="emit('open-import')">{{ t('knowledge.eval.batchImportBtn') }}</el-button>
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
            <!-- 问句关键词 -->
            <el-form-item :label="t('knowledge.eval.queryKeywordLabel')">
              <!-- 搜索评测问句 -->
              <el-input
                v-model="queryParams.keyword"
                :placeholder="t('knowledge.eval.searchQueryPlaceholder')"
                clearable
                style="width: 220px"
              />
            </el-form-item>
            <!-- 题目类型 -->
            <el-form-item :label="t('knowledge.eval.queryTypeLabel')">
              <!-- 全部 -->
              <el-select v-model="queryParams.ood" :placeholder="t('common.all')" clearable style="width: 130px">
                <!-- 常规检索题 -->
                <el-option :label="t('knowledge.eval.normalQueryOption')" :value="false" />
                <!-- 域外拒答题 -->
                <el-option :label="t('knowledge.eval.oodQueryOption')" :value="true" />
              </el-select>
            </el-form-item>
          </template>

          <!-- 评测问句 -->
          <el-table-column prop="queryText" :label="t('knowledge.eval.colQueryText')" min-width="280" show-overflow-tooltip />
          <!-- 类型 -->
          <el-table-column :label="t('knowledge.eval.colType')" width="96" align="center">
            <template #default="{ row }">
              <el-tag size="small" :type="row.ood ? 'warning' : 'info'">
                <!-- 域外题 / 常规题 -->
                {{ row.ood ? t('knowledge.eval.oodShortTag') : t('knowledge.eval.normalShortTag') }}
              </el-tag>
            </template>
          </el-table-column>
          <!-- 标注正例文档（Gold） -->
          <el-table-column :label="t('knowledge.eval.colGoldDocs')" min-width="220">
            <template #default="{ row }">
              <!-- 域外题无需正例 -->
              <div v-if="row.ood" class="muted-text">{{ t('knowledge.eval.oodNoGoldNeeded') }}</div>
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
          <!-- 标签 -->
          <el-table-column :label="t('knowledge.eval.colTags')" width="140">
            <template #default="{ row }">
              <div class="gold-tags">
                <el-tag v-for="tag in row.tags || []" :key="tag" size="small" effect="light">{{ tag }}</el-tag>
                <span v-if="!row.tags?.length" class="muted-text">-</span>
              </div>
            </template>
          </el-table-column>
          <!-- 创建时间 -->
          <el-table-column :label="t('common.createdAt')" width="165" align="center">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
          <!-- 操作 -->
          <el-table-column :label="t('common.actions')" width="90" fixed="right" align="center">
            <template #default="{ row }">
              <CudxLinkButton
                preset="delete"
                :perm="['kb:eval:manage', 'kb:manage']"
                @click="handleDeleteQuery(row)"
              >
                <!-- 删除 -->
                {{ t('common.delete') }}
              </CudxLinkButton>
            </template>
          </el-table-column>
        </CudxTable>
      </div>
    </div>

    <!-- 新增单条评测 Query -->
    <CudxDialog v-model="addDialogVisible" :title="t('knowledge.eval.addSingleDialogTitle')" width="560px">
      <el-form :model="addForm" label-width="120px" label-position="right">
        <!-- 评测问句 -->
        <el-form-item :label="t('knowledge.eval.colQueryText')" required>
          <!-- 请输入待评测的自然语言问句 -->
          <el-input
            v-model="addForm.queryText"
            type="textarea"
            :rows="3"
            :placeholder="t('knowledge.eval.queryTextPlaceholder')"
          />
        </el-form-item>
        <!-- 域外拒答题 -->
        <el-form-item :label="t('knowledge.eval.oodQueryOption')">
          <!-- 知识库中无答案，应触发拒答 -->
          <el-switch v-model="addForm.ood" :active-text="t('knowledge.eval.oodSwitchText')" />
        </el-form-item>
        <!-- 正例文档名 -->
        <el-form-item v-if="!addForm.ood" :label="t('knowledge.eval.goldDocNamesLabel')">
          <!-- 多个文档名用换行或逗号分隔，需与知识库文档文件名一致 -->
          <el-input
            v-model="addForm.goldDocNamesText"
            type="textarea"
            :rows="2"
            :placeholder="t('knowledge.eval.goldDocNamesPlaceholder')"
          />
        </el-form-item>
        <!-- 自定义标签 -->
        <el-form-item :label="t('knowledge.eval.customTagsLabel')">
          <!-- 可选，多个标签用逗号分隔，例如：多跳,制度 -->
          <el-input v-model="addForm.tagsText" :placeholder="t('knowledge.eval.customTagsPlaceholder')" />
        </el-form-item>
        <!-- 备注 -->
        <el-form-item :label="t('common.remark')">
          <!-- 可选：记录来源或预期要点 -->
          <el-input v-model="addForm.remark" :placeholder="t('knowledge.eval.queryRemarkPlaceholder')" />
        </el-form-item>
      </el-form>
      <template #footer>
        <!-- 取消 -->
        <el-button @click="addDialogVisible = false">{{ t('common.cancel') }}</el-button>
        <!-- 保存 -->
        <el-button type="primary" :loading="adding" @click="handleAddSingle">{{ t('common.save') }}</el-button>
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
