<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { workflowApi, type WorkflowCategory, type WorkflowDefinition } from '@/api/workflow'
import { systemApi, type OrgTreeNode } from '@/api/system'
import { showApiError } from '@/utils/http'
import { logWarn } from '@/utils/errorLog'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const { t } = useI18n()

const visible = ref(false)
const mode = ref<'create' | 'edit'>('create')
const submitting = ref(false)
const orgTree = ref<OrgTreeNode[]>([])

const form = reactive({
  id: '',
  flowCode: '',
  flowName: '',
  category: 'HYBRID' as WorkflowCategory,
  costOrgId: '' as string,
  description: ''
})

async function loadOrgTree() {
  try {
    orgTree.value = (await systemApi.listOrgTree({ status: 'ACTIVE' })) || []
  } catch (err: unknown) {
    logWarn('WorkflowDefForm', '加载组织机构树失败，已降级为空列表', err)
    orgTree.value = []
  }
}

function openCreate() {
  mode.value = 'create'
  form.id = ''
  form.flowCode = ''
  form.flowName = ''
  form.category = 'HYBRID'
  form.costOrgId = ''
  form.description = ''
  visible.value = true
  void loadOrgTree()
}

function openEdit(row: WorkflowDefinition) {
  mode.value = 'edit'
  form.id = row.id
  form.flowCode = row.flowCode
  form.flowName = row.flowName
  form.category = row.category || 'HYBRID'
  form.costOrgId = row.costOrgId || ''
  form.description = row.description || ''
  visible.value = true
  void loadOrgTree()
}

async function handleSubmit() {
  if (mode.value === 'create' && !form.flowCode.trim()) {
    // 请填写流程编码
    return ElMessage.warning(t('workflow.definitions.flowCodeRequired'))
  }
  if (!form.flowName.trim()) {
    // 请填写流程名称
    return ElMessage.warning(t('workflow.definitions.flowNameRequired'))
  }
  submitting.value = true
  try {
    const costOrgId = form.costOrgId || null
    if (mode.value === 'create') {
      await workflowApi.createDefinition({
        flowCode: form.flowCode.trim(),
        flowName: form.flowName.trim(),
        category: form.category,
        description: form.description.trim(),
        costOrgId
      })
      // 流程创建成功，请点击「设计画布」配置节点
      ElMessage.success(t('workflow.definitions.createSuccess'))
    } else {
      await workflowApi.updateDefinition(form.id, {
        flowName: form.flowName.trim(),
        category: form.category,
        description: form.description.trim(),
        costOrgId
      })
      // 更新成功
      ElMessage.success(t('workflow.definitions.updateSuccess'))
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    // 保存失败
    showApiError(err, t('workflow.definitions.saveFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <!-- 新建工作流 / 编辑：{name} -->
  <CudxDialog
    v-model="visible"
    :title="mode === 'create' ? t('workflow.definitions.formCreateTitle') : t('workflow.definitions.formEditTitle', { name: form.flowName })"
    width="500px"
  >
    <el-form :model="form" label-width="115px">
      <!-- 流程编码 -->
      <el-form-item :label="t('workflow.definitions.flowCode')" required>
        <!-- 如 leave_approval / ai_contract_review -->
        <el-input v-model="form.flowCode" :disabled="mode === 'edit'" :placeholder="t('workflow.definitions.flowCodePlaceholder')" />
      </el-form-item>
      <!-- 流程名称 -->
      <el-form-item :label="t('workflow.definitions.flowName')" required>
        <!-- 如 采购智能审批流 -->
        <el-input v-model="form.flowName" :placeholder="t('workflow.definitions.flowNamePlaceholder')" />
      </el-form-item>
      <!-- 流程分类 -->
      <el-form-item :label="t('workflow.definitions.flowCategory')" required>
        <BizDictRadio v-model="form.category" code="wf_category" />
      </el-form-item>
      <!-- AI 成本组织 -->
      <el-form-item :label="t('workflow.definitions.costOrg')">
        <!-- 选填，留空时默认归属流程发起人组织 -->
        <el-tree-select
          v-model="form.costOrgId"
          :data="orgTree"
          :props="{ label: 'orgName', value: 'id', children: 'children' }"
          check-strictly
          clearable
          filterable
          :placeholder="t('workflow.definitions.costOrgPlaceholder')"
          style="width: 100%"
        />
      </el-form-item>
      <!-- 流程描述 -->
      <el-form-item :label="t('workflow.definitions.flowDescription')">
        <!-- 说明该流程的业务场景与自动化规则 -->
        <el-input v-model="form.description" type="textarea" :rows="3" :placeholder="t('workflow.definitions.flowDescriptionPlaceholder')" />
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
