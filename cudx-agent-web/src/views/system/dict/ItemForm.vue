<script setup lang="ts">
import { computed, nextTick, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules, type InputInstance } from 'element-plus'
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
import { logWarn } from '@/utils/errorLog'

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
const labelInputRef = ref<InputInstance | null>(null)
const initialSnapshot = ref('')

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

function buildSnapshot(): string {
  return JSON.stringify({
    itemLabel: form.itemLabel,
    i18nLabels: form.i18nLabels,
    itemValue: form.itemValue,
    tagType: form.tagType,
    cssClass: form.cssClass,
    isDefault: form.isDefault,
    sortOrder: form.sortOrder,
    status: form.status,
    remark: form.remark
  })
}

function isDirty(): boolean {
  return buildSnapshot() !== initialSnapshot.value
}

async function confirmDiscardIfDirty(done: () => void) {
  if (submitting.value) return
  if (!isDirty()) {
    done()
    return
  }
  try {
    await ElMessageBox.confirm('当前表单有未保存的修改，放弃后内容将丢失。', '放弃未保存的修改？', {
      type: 'warning',
      confirmButtonText: '放弃修改',
      cancelButtonText: '继续编辑',
      confirmButtonClass: 'el-button--danger',
      autofocus: false
    })
    done()
  } catch {
    // 用户选择继续编辑
  }
}

function requestClose() {
  void confirmDiscardIfDirty(() => {
    visible.value = false
  })
}

function parseI18nLabels(raw?: Record<string, string> | string | null): Record<string, string> {
  if (!raw) return {}
  if (typeof raw === 'string') {
    try {
      const parsed = JSON.parse(raw)
      return parsed && typeof parsed === 'object' ? { ...parsed } : {}
    } catch (err: unknown) {
      logWarn('DictItemForm', '解析字典项多语言标签 JSON 失败，已降级为空对象', err)
      return {}
    }
  }
  return { ...raw }
}

const rules = computed<FormRules>(() => ({
  // 请输入字典标签
  itemLabel: [{ required: true, message: t('system.dict.itemLabelRequired'), trigger: 'blur' }],
  // 请输入字典键值
  itemValue: [{ required: true, message: t('system.dict.itemValueRequired'), trigger: 'blur' }]
}))

const tagTypeOptions = computed(() => [
  // 默认（无色）
  { label: t('system.dict.tagDefault'), value: '' },
  // 主色 (primary)
  { label: t('system.dict.tagPrimary'), value: 'primary' },
  // 成功 (success)
  { label: t('system.dict.tagSuccess'), value: 'success' },
  // 警告 (warning)
  { label: t('system.dict.tagWarning'), value: 'warning' },
  // 危险 (danger)
  { label: t('system.dict.tagDanger'), value: 'danger' },
  // 信息 (info)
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
  initialSnapshot.value = buildSnapshot()
  visible.value = true
  void nextTick(() => {
    formRef.value?.clearValidate()
    labelInputRef.value?.focus()
  })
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
  initialSnapshot.value = buildSnapshot()
  visible.value = true
  void nextTick(() => {
    formRef.value?.clearValidate()
    labelInputRef.value?.focus()
  })
}

async function handleSubmit() {
  if (!formRef.value || !currentType.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    if (isEdit.value) {
      await dictApi.updateItem(editingId.value, { ...form })
      ElMessage.success(`已保存字典项「${form.itemLabel}」`)
    } else {
      await dictApi.createItem(currentType.value.dictCode, { ...form })
      ElMessage.success(`已新增字典项「${form.itemLabel}」`)
    }
    dictStore.invalidate(currentType.value.dictCode)
    initialSnapshot.value = buildSnapshot()
    visible.value = false
    emit('submitted', currentType.value.dictCode)
  } catch (e: any) {
    // 更新字典项失败 / 新增字典项失败
    showApiError(e, isEdit.value ? t('system.dict.updateItemFailed') : t('system.dict.createItemFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <!-- 编辑字典项 / 新增字典项 -->
  <CudxDialog
    v-model="visible"
    :title="isEdit ? t('system.dict.editItemTitle') : t('system.dict.createItemTitle')"
    width="520px"
    :before-close="confirmDiscardIfDirty"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="115px" scroll-to-error>
      <!-- 所属字典 -->
      <el-form-item :label="t('system.dict.belongDict')">
        <el-input
          :model-value="currentType ? `${currentType.dictName} (${currentType.dictCode})` : ''"
          disabled
        />
      </el-form-item>
      <!-- 字典标签 -->
      <el-form-item :label="t('system.dict.itemLabel')" prop="itemLabel">
        <!-- 前端展示名称，例如：启用 -->
        <el-input ref="labelInputRef" v-model="form.itemLabel" :placeholder="t('system.dict.itemLabelPlaceholder')" />
      </el-form-item>
      <BizI18nLabelsInput v-model="form.i18nLabels" />
      <!-- 字典键值 -->
      <el-form-item :label="t('system.dict.itemValue')" prop="itemValue">
        <!-- 实际存储值，例如：ACTIVE -->
        <el-input v-model="form.itemValue" :placeholder="t('system.dict.itemValuePlaceholder')" />
      </el-form-item>
      <!-- 标签样式 -->
      <el-form-item :label="t('system.dict.tagStyle')" prop="tagType">
        <div class="tag-style-row">
          <!-- 选择 Tag 颜色 -->
          <el-select v-model="form.tagType" :placeholder="t('system.dict.tagStylePlaceholder')" style="flex: 1">
            <el-option
              v-for="opt in tagTypeOptions"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <el-tag :type="resolveTagType(form.tagType)" size="small">
            <!-- 样式预览 -->
            {{ form.itemLabel || t('system.dict.stylePreview') }}
          </el-tag>
        </div>
      </el-form-item>
      <!-- 扩展样式类 -->
      <el-form-item :label="t('system.dict.cssClass')" prop="cssClass">
        <!-- 可选自定义 CSS 类名 -->
        <el-input v-model="form.cssClass" :placeholder="t('system.dict.cssClassPlaceholder')" />
      </el-form-item>
      <el-row :gutter="16">
        <el-col :span="12">
          <!-- 排序号 -->
          <el-form-item :label="t('system.dict.sortOrder')" prop="sortOrder">
            <el-input-number v-model="form.sortOrder" :min="0" :max="9999" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <!-- 设为默认 -->
          <el-form-item :label="t('system.dict.setDefault')" prop="isDefault">
            <el-switch v-model="form.isDefault" />
          </el-form-item>
        </el-col>
      </el-row>
      <!-- 状态 -->
      <el-form-item :label="t('common.status')" prop="status">
        <BizDictRadio v-model="form.status" code="sys_common_status" />
      </el-form-item>
      <!-- 备注 -->
      <el-form-item :label="t('common.remark')" prop="remark">
        <!-- 可选备注信息 -->
        <el-input v-model="form.remark" type="textarea" :rows="2" :placeholder="t('system.dict.itemRemarkPlaceholder')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button :disabled="submitting" @click="requestClose">{{ t('common.cancel') }}</el-button>
      <!-- 保存 -->
      <el-button type="primary" :loading="submitting" @click="handleSubmit">
        {{ submitting ? '保存中' : t('common.save') }}
      </el-button>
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
