<script setup lang="ts">
import { nextTick, reactive, ref } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'
import BizI18nLabelsInput from '@/components/BizI18nLabelsInput.vue'
import {
  dictApi,
  type DictItemEntity,
  type DictItemSavePayload,
  type DictTypeItem
} from '@/api/dict'
import { useDictStore } from '@/stores/dict'
import { showApiError } from '@/utils/http'

const emit = defineEmits<{
  (e: 'submitted', dictCode: string): void
}>()

const dictStore = useDictStore()
const visible = ref(false)
const isEdit = ref(false)
const editingId = ref('')
const currentType = ref<DictTypeItem | null>(null)
const submitting = ref(false)
const formRef = ref<FormInstance | null>(null)

const form = reactive<DictItemSavePayload>({
  itemLabel: '',
  i18nLabels: {},
  itemValue: '',
  tagType: '',
  cssClass: '',
  isDefault: false,
  sortOrder: 10,
  status: 'ACTIVE',
  remark: ''
})

function parseI18nLabels(raw?: Record<string, string> | string | null): Record<string, string> {
  if (!raw) return {}
  if (typeof raw === 'string') {
    try {
      const parsed = JSON.parse(raw)
      return parsed && typeof parsed === 'object' ? { ...parsed } : {}
    } catch {
      return {}
    }
  }
  return { ...raw }
}

const rules: FormRules = {
  itemLabel: [{ required: true, message: '请输入字典标签', trigger: 'blur' }],
  itemValue: [{ required: true, message: '请输入字典键值', trigger: 'blur' }]
}

const tagTypeOptions = [
  { label: '默认（无色）', value: '' },
  { label: '主色 (primary)', value: 'primary' },
  { label: '成功 (success)', value: 'success' },
  { label: '警告 (warning)', value: 'warning' },
  { label: '危险 (danger)', value: 'danger' },
  { label: '信息 (info)', value: 'info' }
]

function resolveTagType(val?: string) {
  if (val === 'primary' || val === 'success' || val === 'warning' || val === 'danger' || val === 'info') {
    return val
  }
  return undefined
}

function openCreate(dictType: DictTypeItem, nextSort = 10) {
  currentType.value = dictType
  isEdit.value = false
  editingId.value = ''
  Object.assign(form, {
    itemLabel: '',
    i18nLabels: {},
    itemValue: '',
    tagType: '',
    cssClass: '',
    isDefault: false,
    sortOrder: nextSort,
    status: 'ACTIVE',
    remark: ''
  })
  visible.value = true
  void nextTick(() => formRef.value?.clearValidate())
}

function openEdit(dictType: DictTypeItem, row: DictItemEntity) {
  currentType.value = dictType
  isEdit.value = true
  editingId.value = row.id
  Object.assign(form, {
    itemLabel: row.itemLabel,
    i18nLabels: parseI18nLabels(row.i18nLabels),
    itemValue: row.itemValue,
    tagType: row.tagType || '',
    cssClass: row.cssClass || '',
    isDefault: Boolean(row.isDefault),
    sortOrder: row.sortOrder ?? 0,
    status: row.status || 'ACTIVE',
    remark: row.remark || ''
  })
  visible.value = true
  void nextTick(() => formRef.value?.clearValidate())
}

async function handleSubmit() {
  if (!formRef.value || !currentType.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    if (isEdit.value) {
      await dictApi.updateItem(editingId.value, { ...form })
      ElMessage.success('字典项更新成功')
    } else {
      await dictApi.createItem(currentType.value.dictCode, { ...form })
      ElMessage.success('字典项新增成功')
    }
    dictStore.invalidate(currentType.value.dictCode)
    visible.value = false
    emit('submitted', currentType.value.dictCode)
  } catch (e: any) {
    showApiError(e, isEdit.value ? '更新字典项失败' : '新增字典项失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog
    v-model="visible"
    :title="isEdit ? '编辑字典项' : '新增字典项'"
    width="520px"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="115px">
      <el-form-item label="所属字典">
        <el-input
          :model-value="currentType ? `${currentType.dictName} (${currentType.dictCode})` : ''"
          disabled
        />
      </el-form-item>
      <el-form-item label="字典标签" prop="itemLabel">
        <el-input v-model="form.itemLabel" placeholder="前端展示名称，例如：启用" />
      </el-form-item>
      <BizI18nLabelsInput v-model="form.i18nLabels" label-width="115px" />
      <el-form-item label="字典键值" prop="itemValue">
        <el-input v-model="form.itemValue" placeholder="实际存储值，例如：ACTIVE" />
      </el-form-item>
      <el-form-item label="标签样式" prop="tagType">
        <div class="tag-style-row">
          <el-select v-model="form.tagType" placeholder="选择 Tag 颜色" style="flex: 1">
            <el-option
              v-for="opt in tagTypeOptions"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <el-tag :type="resolveTagType(form.tagType)" size="small">
            {{ form.itemLabel || '样式预览' }}
          </el-tag>
        </div>
      </el-form-item>
      <el-form-item label="扩展样式类" prop="cssClass">
        <el-input v-model="form.cssClass" placeholder="可选自定义 CSS 类名" />
      </el-form-item>
      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item label="排序号" prop="sortOrder">
            <el-input-number v-model="form.sortOrder" :min="0" :max="9999" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="设为默认" prop="isDefault">
            <el-switch v-model="form.isDefault" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-form-item label="状态" prop="status">
        <BizDictRadio v-model="form.status" code="sys_common_status" />
      </el-form-item>
      <el-form-item label="备注" prop="remark">
        <el-input v-model="form.remark" type="textarea" :rows="2" placeholder="可选备注信息" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">保存</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.tag-style-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
}
</style>
