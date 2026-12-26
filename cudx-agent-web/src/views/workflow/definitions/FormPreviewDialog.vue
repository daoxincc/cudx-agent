<script setup lang="ts">
import { reactive, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { buildInitialFormData, type FormSchemaV2 } from '@/utils/workflowForm'
import CudxDialog from '@/components/CudxDialog.vue'
import WorkflowFormRenderer from '@/components/workflow/WorkflowFormRenderer.vue'

const props = defineProps<{
  schema: FormSchemaV2
}>()

const { t } = useI18n()

const visible = shallowRef(false)
const previewData = reactive<Record<string, unknown>>({})
const rendererRef = ref<InstanceType<typeof WorkflowFormRenderer> | null>(null)

function open() {
  for (const key of Object.keys(previewData)) {
    delete previewData[key]
  }
  Object.assign(previewData, buildInitialFormData(props.schema))
  visible.value = true
}

async function testValidate() {
  const ok = await rendererRef.value?.validate()
  if (ok) {
    ElMessage.success(t('workflow.formDesigner.preview.validatePassed'))
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="t('workflow.formDesigner.preview.title')" width="760px">
    <WorkflowFormRenderer ref="rendererRef" :schema="schema" :model-value="previewData" />
    <template #footer>
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
      <el-button type="primary" @click="testValidate">{{ t('workflow.formDesigner.preview.testValidate') }}</el-button>
    </template>
  </CudxDialog>
</template>
