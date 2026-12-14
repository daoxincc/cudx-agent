<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { systemApi, type RoleItem, type SystemUserItem } from '../../../api/system'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

const props = defineProps<{
  roles: RoleItem[]
}>()

const emit = defineEmits<{
  (e: 'submitted', roleUpdated: boolean): void
}>()

const visible = ref(false)
const mode = ref<'create' | 'edit'>('create')
const submitting = ref(false)

const form = reactive({
  id: '',
  username: '',
  password: '',
  nickname: '',
  email: '',
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED',
  roleCodes: ['DEVELOPER'] as string[]
})

function openCreate() {
  mode.value = 'create'
  form.id = ''
  form.username = ''
  form.password = ''
  form.nickname = ''
  form.email = ''
  form.status = 'ACTIVE'
  form.roleCodes = ['DEVELOPER']
  visible.value = true
}

function openEdit(user: SystemUserItem) {
  mode.value = 'edit'
  form.id = user.id
  form.username = user.username
  form.password = ''
  form.nickname = user.nickname
  form.email = user.email
  form.status = user.status
  form.roleCodes = [...user.roleCodes]
  visible.value = true
}

async function handleSubmit() {
  if (!form.nickname.trim()) {
    return ElMessage.warning('请填写用户昵称')
  }
  if (mode.value === 'create' && (!form.username.trim() || !form.password)) {
    return ElMessage.warning('请填写用户名与初始密码')
  }
  submitting.value = true
  try {
    if (mode.value === 'create') {
      await systemApi.createUser({
        username: form.username.trim(),
        password: form.password,
        nickname: form.nickname.trim(),
        email: form.email.trim(),
        roleCodes: form.roleCodes
      })
      ElMessage.success('用户创建成功')
      visible.value = false
      emit('submitted', false)
    } else {
      await systemApi.updateUser(form.id, {
        nickname: form.nickname.trim(),
        email: form.email.trim(),
        status: form.status,
        newPassword: form.password || undefined
      })
      await systemApi.updateUserRoles(form.id, form.roleCodes)
      ElMessage.success('用户信息与角色已更新')
      visible.value = false
      emit('submitted', true)
    }
  } catch (err: any) {
    showApiError(err, `${mode.value === 'create' ? '创建' : '更新'}用户失败`)
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog
    v-model="visible"
    :title="mode === 'create' ? '新增用户' : `编辑用户：${form.username}`"
    width="480px"
  >
    <el-form :model="form" label-width="88px">
      <el-form-item label="用户名" required>
        <el-input
          v-model="form.username"
          :disabled="mode === 'edit'"
          placeholder="3-64位字母、数字、点、下划线或短横线"
        />
      </el-form-item>
      <el-form-item :label="mode === 'create' ? '初始密码' : '重置密码'" :required="mode === 'create'">
        <el-input
          v-model="form.password"
          type="password"
          show-password
          :placeholder="mode === 'create' ? '至少 6 位' : '留空表示不修改密码'"
        />
      </el-form-item>
      <el-form-item label="昵称" required>
        <el-input v-model="form.nickname" placeholder="如 张三" />
      </el-form-item>
      <el-form-item label="邮箱">
        <el-input v-model="form.email" placeholder="可选，如 alice@company.com" />
      </el-form-item>
      <el-form-item v-if="mode === 'edit'" label="账号状态">
        <el-radio-group v-model="form.status" :disabled="form.username === 'admin'">
          <el-radio value="ACTIVE">启用</el-radio>
          <el-radio value="DISABLED">禁用</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="分配角色">
        <el-select v-model="form.roleCodes" multiple style="width: 100%" placeholder="选择角色">
          <el-option
            v-for="r in props.roles"
            :key="r.roleCode"
            :label="`${r.roleName} (${r.roleCode})`"
            :value="r.roleCode"
          />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">确定</el-button>
    </template>
  </CudxDialog>
</template>
