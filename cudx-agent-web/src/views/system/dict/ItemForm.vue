<script setup lang="ts">
import { computed, nextTick, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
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

const { t } = useI18n()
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

const rules = computed<FormRules>(() => ({
  itemLabel: [{ required: true, message: t('system.dict.itemLabelRequired'), trigger: 'blur' }],
  itemValue: [{ required: true, message: t('system.dict.itemValueRequired'), trigger: 'blur' }]
}))

const tagTypeOptions = computed(() => [
  { label: t('system.dict.tagDefault'), value: '' },
  { label: t('system.dict.tagPrimary'), value: 'primary' },
  { label: t('system.dict.tagSuccess'), value: 'success' },
  { label: t('system.dict.tagWarning'), value: 'warning' },
  { label: t('system.dict.tagDanger'), value: 'danger' },
  { label: t('system.dict.tagInfo'), value: 'info' }
])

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
      ElMessage.success(t('system.dict.updateItemSuccess'))
    } else {
      await dictApi.createItem(currentType.value.dictCode, { ...form })
      ElMessage.success(t('system.dict.createItemSuccess'))
    }
    dictStore.invalidate(currentType.value.dictCode)
    visible.value = false
    emit('submitted', currentType.value.dictCode)
  } catch (e: any) {
    showApiError(e, isEdit.value ? t('system.dict.updateItemFailed') : t('system.dict.createItemFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog
    v-model="visible"
    :title="isEdit ? t('system.dict.editItemTitle') : t('system.dict.createItemTitle')"
    width="520px"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="115px">
      <el-form-item :label="t('system.dict.belongDict')">
        <el-input
          :model-value="currentType ? `${currentType.dictName} (${currentType.dictCode})` : ''"
          disabled
        />
      </el-form-item>
      <el-form-item :label="t('system.dict.itemLabel')" prop="itemLabel">
        <el-input v-model="form.itemLabel" :placeholder="t('system.dict.itemLabelPlaceholder')" />
      </el-form-item>
      <BizI18nLabelsInput v-model="form.i18nLabels" label-width="115px" />
      <el-form-item :label="t('system.dict.itemValue')" prop="itemValue">
        <el-input v-model="form.itemValue" :placeholder="t('system.dict.itemValuePlaceholder')" />
      </el-form-item>
      <el-form-item :label="t('system.dict.tagStyle')" prop="tagType">
        <div class="tag-style-row">
          <el-select v-model="form.tagType" :placeholder="t('system.dict.tagStylePlaceholder')" style="flex: 1">
            <el-option
              v-for="opt in tagTypeOptions"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <el-tag :type="resolveTagType(form.tagType)" size="small">
            {{ form.itemLabel || t('system.dict.stylePreview') }}
          </el-tag>
        </div>
      </el-form-item>
      <el-form-item :label="t('system.dict.cssClass')" prop="cssClass">
        <el-input v-model="form.cssClass" :placeholder="t('system.dict.cssClassPlaceholder')" />
      </el-form-item>
      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item :label="t('system.dict.sortOrder')" prop="sortOrder">
            <el-input-number v-model="form.sortOrder" :min="0" :max="9999" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item :label="t('system.dict.setDefault')" prop="isDefault">
            <el-switch v-model="form.isDefault" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-form-item :label="t('common.status')" prop="status">
        <BizDictRadio v-model="form.status" code="sys_common_status" />
      </el-form-item>
      <el-form-item :label="t('common.remark')" prop="remark">
        <el-input v-model="form.remark" type="textarea" :rows="2" :placeholder="t('system.dict.itemRemarkPlaceholder')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.save') }}</el-button>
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
