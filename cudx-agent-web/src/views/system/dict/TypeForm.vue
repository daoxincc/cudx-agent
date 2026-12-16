<script setup lang="ts">
import { nextTick, reactive, ref } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import CudxDialog from '../../../components/CudxDialog.vue'
import { dictApi, type DictTypeItem, type DictTypeSavePayload } from '../../../api/dict'
import { useDictStore } from '../../../stores/dict'
import { showApiError } from '../../../utils/http'

const emit = defineEmits<{
  (e: 'submitted', dictCode: string): void
}>()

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

const rules: FormRules = {
  dictCode: [
    { required: true, message: '请输入字典编码', trigger: 'blur' },
    { pattern: /^[a-zA-Z0-9_:-]+$/, message: '仅支持字母、数字、下划线、冒号和中划线', trigger: 'blur' }
  ],
  dictName: [{ required: true, message: '请输入字典名称', trigger: 'blur' }]
}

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
      ElMessage.success('字典类型更新成功')
    } else {
      saved = await dictApi.createType({ ...form })
      ElMessage.success('字典类型新增成功')
    }
    dictStore.invalidate()
    visible.value = false
    emit('submitted', saved.dictCode)
  } catch (e: any) {
    showApiError(e, isEdit.value ? '更新字典类型失败' : '新增字典类型失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog
    v-model="visible"
    :title="isEdit ? '编辑字典类型' : '新增字典类型'"
    width="480px"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="90px">
      <el-form-item label="字典编码" prop="dictCode">
        <el-input
          v-model="form.dictCode"
          :disabled="isEdit && editingBuiltIn"
          placeholder="例如：sys_order_status"
        />
      </el-form-item>
      <el-form-item label="字典名称" prop="dictName">
        <el-input v-model="form.dictName" placeholder="例如：订单状态" />
      </el-form-item>
      <el-form-item label="状态" prop="status">
        <el-radio-group v-model="form.status">
          <el-radio value="ACTIVE">启用</el-radio>
          <el-radio value="DISABLED">停用</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="备注" prop="remark">
        <el-input v-model="form.remark" type="textarea" :rows="3" placeholder="字典用途说明" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">保存</el-button>
    </template>
  </CudxDialog>
</template>
