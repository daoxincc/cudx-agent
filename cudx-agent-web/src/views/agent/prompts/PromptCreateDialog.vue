<script setup lang="ts">
import { reactive, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import { promptApi } from '../../../api/prompt'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'

const emit = defineEmits<{
  created: [id: string]
}>()

const visible = shallowRef(false)
const submitting = shallowRef(false)
const form = reactive({
  code: '',
  name: '',
  category: 'GENERAL',
  description: ''
})

function open() {
  form.code = ''
  form.name = ''
  form.category = 'GENERAL'
  form.description = ''
  visible.value = true
}

async function submit() {
  if (!form.code.trim() || !form.name.trim()) {
    ElMessage.warning('请填写模板编码和名称')
    return
  }
  submitting.value = true
  try {
    const res = await promptApi.createTemplate({ ...form })
    visible.value = false
    ElMessage.success('Prompt 模板已创建')
    emit('created', res.id)
  } catch (err: unknown) {
    showApiError(err, '创建模板失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" title="新建 Prompt 模板" width="480px">
    <el-form :model="form" label-width="92px">
      <el-form-item label="模板编码" required>
        <el-input v-model="form.code" placeholder="如 customer-support-v1" />
      </el-form-item>
      <el-form-item label="模板名称" required>
        <el-input v-model="form.name" placeholder="如 客服工单分析专家" />
      </el-form-item>
      <el-form-item label="分类">
        <BizDictSelect v-model="form.category" code="ai_prompt_category" :clearable="false" />
      </el-form-item>
      <el-form-item label="描述">
        <el-input v-model="form.description" type="textarea" :rows="2" placeholder="可选描述" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">确定</el-button>
    </template>
  </CudxDialog>
</template>
