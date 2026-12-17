<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { workflowApi, type WorkflowCategory, type WorkflowDefinition } from '../../../api/workflow'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const visible = ref(false)
const mode = ref<'create' | 'edit'>('create')
const submitting = ref(false)

const form = reactive({
  id: '',
  flowCode: '',
  flowName: '',
  category: 'HYBRID' as WorkflowCategory,
  description: ''
})

function openCreate() {
  mode.value = 'create'
  form.id = ''
  form.flowCode = ''
  form.flowName = ''
  form.category = 'HYBRID'
  form.description = ''
  visible.value = true
}

function openEdit(row: WorkflowDefinition) {
  mode.value = 'edit'
  form.id = row.id
  form.flowCode = row.flowCode
  form.flowName = row.flowName
  form.category = row.category || 'HYBRID'
  form.description = row.description || ''
  visible.value = true
}

async function handleSubmit() {
  if (mode.value === 'create' && !form.flowCode.trim()) {
    return ElMessage.warning('请填写流程编码')
  }
  if (!form.flowName.trim()) {
    return ElMessage.warning('请填写流程名称')
  }
  submitting.value = true
  try {
    if (mode.value === 'create') {
      await workflowApi.createDefinition({
        flowCode: form.flowCode.trim(),
        flowName: form.flowName.trim(),
        category: form.category,
        description: form.description.trim()
      })
      ElMessage.success('流程创建成功，请点击「设计画布」配置节点')
    } else {
      await workflowApi.updateDefinition(form.id, {
        flowName: form.flowName.trim(),
        category: form.category,
        description: form.description.trim()
      })
      ElMessage.success('更新成功')
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    showApiError(err, '保存失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog v-model="visible" :title="mode === 'create' ? '新建工作流' : `编辑：${form.flowName}`" width="500px">
    <el-form :model="form" label-width="92px">
      <el-form-item label="流程编码" required>
        <el-input v-model="form.flowCode" :disabled="mode === 'edit'" placeholder="如 leave_approval / ai_contract_review" />
      </el-form-item>
      <el-form-item label="流程名称" required>
        <el-input v-model="form.flowName" placeholder="如 采购智能审批流" />
      </el-form-item>
      <el-form-item label="流程分类" required>
        <el-radio-group v-model="form.category">
          <el-radio value="APPROVAL">业务审批</el-radio>
          <el-radio value="AI_PIPELINE">AI 编排</el-radio>
          <el-radio value="HYBRID">智能混合流</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="流程描述">
        <el-input v-model="form.description" type="textarea" :rows="3" placeholder="说明该流程的业务场景与自动化规则" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">保存</el-button>
    </template>
  </CudxDialog>
</template>
