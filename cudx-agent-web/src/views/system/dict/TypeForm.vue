<script setup lang="ts">
import { computed, nextTick, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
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

const form = reactive<DictTypeSavePayload>({
  dictCode: '',
  dictName: '',
  status: 'ACTIVE',
  remark: ''
})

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
  visible.value = true
  void nextTick(() => formRef.value?.clearValidate())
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
  visible.value = true
  void nextTick(() => formRef.value?.clearValidate())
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
      // 字典类型更新成功
      ElMessage.success(t('system.dict.updateTypeSuccess'))
    } else {
      saved = await dictApi.createType({ ...form })
      // 字典类型新增成功
      ElMessage.success(t('system.dict.createTypeSuccess'))
    }
    dictStore.invalidate()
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
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="100px">
      <!-- 字典编码 -->
      <el-form-item :label="t('system.dict.dictCode')" prop="dictCode">
        <!-- 例如：sys_order_status -->
        <el-input
          v-model="form.dictCode"
          :disabled="isEdit && editingBuiltIn"
          :placeholder="t('system.dict.dictCodePlaceholder')"
        />
      </el-form-item>
      <!-- 字典名称 -->
      <el-form-item :label="t('system.dict.dictName')" prop="dictName">
        <!-- 例如：订单状态 -->
        <el-input v-model="form.dictName" :placeholder="t('system.dict.dictNamePlaceholder')" />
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
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 保存 -->
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.save') }}</el-button>
    </template>
  </CudxDialog>
</template>
