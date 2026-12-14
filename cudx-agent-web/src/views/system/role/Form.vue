<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { systemApi } from '../../../api/system'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const visible = ref(false)
const submitting = ref(false)
const form = reactive({
  roleCode: '',
  roleName: '',
  description: ''
})

function openCreate() {
  form.roleCode = ''
  form.roleName = ''
  form.description = ''
  visible.value = true
}

async function handleSubmit() {
  if (!form.roleCode.trim() || !form.roleName.trim()) {
    return ElMessage.warning('请填写角色编码与角色名称')
  }
  submitting.value = true
  try {
    await systemApi.createRole({
      roleCode: form.roleCode.trim(),
      roleName: form.roleName.trim(),
      description: form.description.trim()
    })
    visible.value = false
    ElMessage.success('角色创建成功')
    emit('submitted')
  } catch (err: any) {
    showApiError(err, '创建角色失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate })
</script>

<template>
  <CudxDialog v-model="visible" title="新增角色" width="460px">
    <el-form :model="form" label-width="88px">
      <el-form-item label="角色编码" required>
        <el-input v-model="form.roleCode" placeholder="如 ANALYST（大写字母/数字/下划线）" />
      </el-form-item>
      <el-form-item label="角色名称" required>
        <el-input v-model="form.roleName" placeholder="如 数据分析师" />
      </el-form-item>
      <el-form-item label="角色描述">
        <el-input v-model="form.description" type="textarea" :rows="3" placeholder="角色职责说明" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">创建</el-button>
    </template>
  </CudxDialog>
</template>
