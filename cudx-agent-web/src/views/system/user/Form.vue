<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  systemApi,
  type OrgTreeNode,
  type RoleItem,
  type SystemUserItem,
  type UserAssignmentCommand
} from '../../../api/system'
import { useAuthStore } from '../../../stores/auth'
import { showApiError } from '../../../utils/http'
import CudxDialog from '../../../components/CudxDialog.vue'

interface AssignmentDraft {
  orgId: string
  roleCode: string
  positionTitle: string
  primary: boolean
}

const props = defineProps<{
  roles: RoleItem[]
  orgTree: OrgTreeNode[]
}>()

const emit = defineEmits<{
  (e: 'submitted', roleUpdated: boolean): void
}>()

const authStore = useAuthStore()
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
  assignments: [] as AssignmentDraft[]
})

function findFirstOrgId(nodes: OrgTreeNode[]): string {
  return nodes.length > 0 ? nodes[0].id : ''
}

function addAssignmentRow() {
  const defaultOrgId = authStore.activeOrgId || findFirstOrgId(props.orgTree)
  const defaultRole = props.roles.find((r) => r.roleCode === 'DEVELOPER')?.roleCode || props.roles[0]?.roleCode || ''
  form.assignments.push({
    orgId: defaultOrgId,
    roleCode: defaultRole,
    positionTitle: '',
    primary: form.assignments.length === 0
  })
}

function removeAssignmentRow(index: number) {
  if (mode.value === 'create' && form.assignments.length <= 1) {
    return ElMessage.warning('新建用户时请至少配置一条组织任职关系')
  }
  const removed = form.assignments.splice(index, 1)[0]
  if (removed?.primary && form.assignments.length > 0) {
    form.assignments[0].primary = true
  }
}

function markPrimaryRow(index: number) {
  const targetOrgId = form.assignments[index]?.orgId
  form.assignments.forEach((row, i) => {
    row.primary = i === index || (Boolean(targetOrgId) && row.orgId === targetOrgId)
  })
}

function openCreate() {
  mode.value = 'create'
  form.id = ''
  form.username = ''
  form.password = ''
  form.nickname = ''
  form.email = ''
  form.status = 'ACTIVE'
  form.assignments = []
  addAssignmentRow()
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
  if (user.assignments && user.assignments.length > 0) {
    form.assignments = user.assignments.map((a) => ({
      orgId: a.orgId,
      roleCode: a.roleCode,
      positionTitle: a.positionTitle || '',
      primary: Boolean(a.primary)
    }))
  } else {
    form.assignments = []
  }
  visible.value = true
}

function validateAssignments(): UserAssignmentCommand[] | null {
  if (form.assignments.length === 0) {
    if (mode.value === 'create') {
      ElMessage.warning('请至少配置一条组织任职关系')
      return null
    }
    return []
  }
  for (let i = 0; i < form.assignments.length; i++) {
    const row = form.assignments[i]
    if (!row.orgId) {
      ElMessage.warning(`第 ${i + 1} 条任职请选择所属组织`)
      return null
    }
    if (!row.roleCode) {
      ElMessage.warning(`第 ${i + 1} 条任职请选择角色`)
      return null
    }
  }
  const hasPrimary = form.assignments.some((r) => r.primary)
  return form.assignments.map((row, idx) => ({
    orgId: row.orgId,
    roleCode: row.roleCode,
    positionTitle: row.positionTitle.trim(),
    primary: hasPrimary ? row.primary : idx === 0
  }))
}

async function handleSubmit() {
  if (!form.nickname.trim()) {
    return ElMessage.warning('请填写用户昵称')
  }
  if (mode.value === 'create' && (!form.username.trim() || !form.password)) {
    return ElMessage.warning('请填写用户名与初始密码')
  }
  const assignments = validateAssignments()
  if (!assignments) return

  submitting.value = true
  try {
    if (mode.value === 'create') {
      await systemApi.createUser({
        username: form.username.trim(),
        password: form.password,
        nickname: form.nickname.trim(),
        email: form.email.trim(),
        assignments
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
      await systemApi.updateUserAssignments(form.id, assignments)
      ElMessage.success('用户信息与组织任职已更新')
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
    width="720px"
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
      <el-form-item label="组织任职" required>
        <div class="assignments-box">
          <div v-for="(row, index) in form.assignments" :key="index" class="assignment-row">
            <el-tree-select
              v-model="row.orgId"
              :data="props.orgTree"
              node-key="id"
              :props="{ label: 'orgName', children: 'children' }"
              check-strictly
              default-expand-all
              filterable
              placeholder="选择组织"
              style="width: 190px"
            />
            <el-select v-model="row.roleCode" filterable placeholder="选择角色" style="width: 155px">
              <el-option
                v-for="r in props.roles"
                :key="r.roleCode"
                :label="`${r.roleName} (${r.roleCode})`"
                :value="r.roleCode"
              />
            </el-select>
            <el-input v-model="row.positionTitle" placeholder="岗位名称(可选)" style="width: 135px" />
            <el-checkbox :model-value="row.primary" @change="markPrimaryRow(index)">主组织</el-checkbox>
            <el-button type="danger" link size="small" @click="removeAssignmentRow(index)">移除</el-button>
          </div>
          <el-button type="primary" link size="small" @click="addAssignmentRow">+ 添加兼职组织 / 角色</el-button>
        </div>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">确定</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.assignments-box {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.assignment-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
