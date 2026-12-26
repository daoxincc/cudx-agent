<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import {
  systemApi,
  type OrgTreeNode,
  type RoleItem,
  type SystemUserItem,
  type UserAssignmentCommand
} from '@/api/system'
import { useAuthStore } from '@/stores/auth'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'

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

const { t } = useI18n()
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
    // 新建用户时请至少配置一条组织任职关系
    return ElMessage.warning(t('system.user.minAssignmentOnCreate'))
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
      // 请至少配置一条组织任职关系
      ElMessage.warning(t('system.user.minAssignmentRequired'))
      return null
    }
    return []
  }
  for (let i = 0; i < form.assignments.length; i++) {
    const row = form.assignments[i]
    if (!row.orgId) {
      // 第 {index} 条任职请选择所属组织
      ElMessage.warning(t('system.user.rowOrgRequired', { index: i + 1 }))
      return null
    }
    if (!row.roleCode) {
      // 第 {index} 条任职请选择角色
      ElMessage.warning(t('system.user.rowRoleRequired', { index: i + 1 }))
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
    // 请填写用户昵称
    return ElMessage.warning(t('system.user.nicknameRequired'))
  }
  if (mode.value === 'create' && (!form.username.trim() || !form.password)) {
    // 请填写用户名与初始密码
    return ElMessage.warning(t('system.user.usernamePasswordRequired'))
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
      // 用户创建成功
      ElMessage.success(t('system.user.createSuccess'))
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
      // 用户信息与组织任职已更新
      ElMessage.success(t('system.user.updateSuccess'))
      visible.value = false
      emit('submitted', true)
    }
  } catch (err: any) {
    // 创建用户失败 / 更新用户失败
    showApiError(err, mode.value === 'create' ? t('system.user.createFailed') : t('system.user.updateFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <!-- 新增用户 / 编辑用户：{username} -->
  <CudxDialog
    v-model="visible"
    :title="mode === 'create' ? t('system.user.createTitle') : t('system.user.editTitle', { username: form.username })"
    width="720px"
  >
    <el-form :model="form" label-width="100px">
      <!-- 用户名 -->
      <el-form-item :label="t('system.user.username')" required>
        <!-- 3-64位字母、数字、点、下划线或短横线 -->
        <el-input
          v-model="form.username"
          :disabled="mode === 'edit'"
          :placeholder="t('system.user.usernamePlaceholder')"
        />
      </el-form-item>
      <!-- 初始密码 / 重置密码 -->
      <el-form-item :label="mode === 'create' ? t('system.user.initialPassword') : t('system.user.resetPassword')" :required="mode === 'create'">
        <!-- 至少 6 位 / 留空表示不修改密码 -->
        <el-input
          v-model="form.password"
          type="password"
          show-password
          :placeholder="mode === 'create' ? t('system.user.passwordCreatePlaceholder') : t('system.user.passwordEditPlaceholder')"
        />
      </el-form-item>
      <!-- 昵称 -->
      <el-form-item :label="t('system.user.nickname')" required>
        <!-- 如 张三 -->
        <el-input v-model="form.nickname" :placeholder="t('system.user.nicknamePlaceholder')" />
      </el-form-item>
      <!-- 邮箱 -->
      <el-form-item :label="t('system.user.email')">
        <!-- 可选，如 alice@company.com -->
        <el-input v-model="form.email" :placeholder="t('system.user.emailPlaceholder')" />
      </el-form-item>
      <!-- 账号状态 -->
      <el-form-item v-if="mode === 'edit'" :label="t('system.user.accountStatus')">
        <BizDictRadio v-model="form.status" code="sys_common_status" :disabled="form.username === 'admin'" />
      </el-form-item>
      <!-- 组织任职 -->
      <el-form-item :label="t('system.user.orgAssignments')" required>
        <div class="assignments-box">
          <div v-for="(row, index) in form.assignments" :key="index" class="assignment-row">
            <!-- 选择组织 -->
            <el-tree-select
              v-model="row.orgId"
              :data="props.orgTree"
              node-key="id"
              :props="{ label: 'orgName', children: 'children' }"
              check-strictly
              default-expand-all
              filterable
              :placeholder="t('system.user.selectOrg')"
              style="width: 190px"
            />
            <!-- 选择角色 -->
            <el-select v-model="row.roleCode" filterable :placeholder="t('system.user.selectRole')" style="width: 155px">
              <el-option
                v-for="r in props.roles"
                :key="r.roleCode"
                :label="`${r.roleName} (${r.roleCode})`"
                :value="r.roleCode"
              />
            </el-select>
            <!-- 岗位名称(可选) -->
            <el-input v-model="row.positionTitle" :placeholder="t('system.user.positionPlaceholder')" style="width: 135px" />
            <!-- 主组织 -->
            <el-checkbox :model-value="row.primary" @change="markPrimaryRow(index)">{{ t('system.user.primaryOrg') }}</el-checkbox>
            <!-- 移除 -->
            <el-button type="danger" link size="small" @click="removeAssignmentRow(index)">{{ t('system.user.removeAssignment') }}</el-button>
          </div>
          <!-- + 添加兼职组织 / 角色 -->
          <el-button type="primary" link size="small" @click="addAssignmentRow">{{ t('system.user.addAssignment') }}</el-button>
        </div>
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 确认 -->
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.confirm') }}</el-button>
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
