<script setup lang="ts">
import { computed, nextTick, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules, type InputInstance } from 'element-plus'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'
import { dictApi, type DictTypeItem, type DictTypeSavePayload } from '@/api/dict'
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
const editingBuiltIn = ref(false)
const submitting = ref(false)
const formRef = ref<FormInstance | null>(null)
const codeInputRef = ref<InputInstance | null>(null)
const nameInputRef = ref<InputInstance | null>(null)
const initialSnapshot = ref('')

const form = reactive<DictTypeSavePayload>({
  dictCode: '',
  dictName: '',
  status: 'ACTIVE',
  remark: ''
})

function buildSnapshot(): string {
  return JSON.stringify({
    dictCode: form.dictCode,
    dictName: form.dictName,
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

const rules = computed<FormRules>(() => ({
  dictCode: [
    // 请输入字典编码
    { required: true, message: t('system.dict.dictCodeRequired'), trigger: 'blur' },
    // 仅支持字母、数字、下划线、冒号和中划线
    { pattern: /^[a-zA-Z0-9_:-]+$/, message: t('system.dict.dictCodePattern'), trigger: 'blur' }
  ],
  // 请输入字典名称
  dictName: [{ required: true, message: t('system.dict.dictNameRequired'), trigger: 'blur' }]
}))

function openCreate() {
  isEdit.value = false
  editingId.value = ''
  editingBuiltIn.value = false
  Object.assign(form, {
    dictCode: '',
    dictName: '',
    status: 'ACTIVE',
    remark: ''
  })
  initialSnapshot.value = buildSnapshot()
  visible.value = true
  void nextTick(() => {
    formRef.value?.clearValidate()
    codeInputRef.value?.focus()
  })
}

function openEdit(row: DictTypeItem) {
  isEdit.value = true
  editingId.value = row.id
  editingBuiltIn.value = Boolean(row.systemBuiltIn)
  Object.assign(form, {
    dictCode: row.dictCode,
    dictName: row.dictName,
    status: row.status || 'ACTIVE',
    remark: row.remark || ''
  })
  initialSnapshot.value = buildSnapshot()
  visible.value = true
  void nextTick(() => {
    formRef.value?.clearValidate()
    if (editingBuiltIn.value) {
      nameInputRef.value?.focus()
    } else {
      codeInputRef.value?.focus()
    }
  })
}

async function handleSubmit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    let saved: DictTypeItem
    if (isEdit.value) {
      saved = await dictApi.updateType(editingId.value, { ...form })
      ElMessage.success(`已保存字典类型「${saved.dictName}」`)
    } else {
      saved = await dictApi.createType({ ...form })
      ElMessage.success(`已新增字典类型「${saved.dictName}」`)
    }
    dictStore.invalidate()
    initialSnapshot.value = buildSnapshot()
    visible.value = false
    emit('submitted', saved.dictCode)
  } catch (e: any) {
    // 更新字典类型失败 / 新增字典类型失败
    showApiError(e, isEdit.value ? t('system.dict.updateTypeFailed') : t('system.dict.createTypeFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <!-- 编辑字典类型 / 新增字典类型 -->
  <CudxDialog
    v-model="visible"
    :title="isEdit ? t('system.dict.editTypeTitle') : t('system.dict.createTypeTitle')"
    width="480px"
    :before-close="confirmDiscardIfDirty"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="100px" scroll-to-error>
      <!-- 字典编码 -->
      <el-form-item :label="t('system.dict.dictCode')" prop="dictCode">
        <!-- 例如：sys_order_status -->
        <el-input
          ref="codeInputRef"
          v-model="form.dictCode"
          :disabled="isEdit && editingBuiltIn"
          :placeholder="t('system.dict.dictCodePlaceholder')"
        />
      </el-form-item>
      <!-- 字典名称 -->
      <el-form-item :label="t('system.dict.dictName')" prop="dictName">
        <!-- 例如：订单状态 -->
        <el-input ref="nameInputRef" v-model="form.dictName" :placeholder="t('system.dict.dictNamePlaceholder')" />
      </el-form-item>
      <!-- 状态 -->
      <el-form-item :label="t('common.status')" prop="status">
        <BizDictRadio v-model="form.status" code="sys_common_status" />
      </el-form-item>
      <!-- 备注 -->
      <el-form-item :label="t('common.remark')" prop="remark">
        <!-- 字典用途说明 -->
        <el-input v-model="form.remark" type="textarea" :rows="3" :placeholder="t('system.dict.typeRemarkPlaceholder')" />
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
