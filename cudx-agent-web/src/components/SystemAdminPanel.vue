<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type ElTree } from 'element-plus'
import {
  api,
  type MenuTreeNode,
  type PermissionItem,
  type RoleItem,
  type SkillSummary,
  type SystemUserItem
} from '../api/client'

const props = defineProps<{
  section: 'users' | 'roles'
}>()

const emit = defineEmits<{
  (e: 'rbac-changed'): void
}>()

const SECTION_META: Record<'users' | 'roles', { title: string; subtitle: string }> = {
  users: {
    title: '用户管理',
    subtitle: '维护平台登录账号、状态、密码重置与用户角色绑定'
  },
  roles: {
    title: '角色授权',
    subtitle: '维护角色及其可访问的动态菜单、按钮权限与 Agent 技能白名单'
  }
}

const currentMeta = computed(() => SECTION_META[props.section])
const loading = ref(false)
const users = ref<SystemUserItem[]>([])
const roles = ref<RoleItem[]>([])
const permissions = ref<PermissionItem[]>([])
const menuTree = ref<MenuTreeNode[]>([])
const allSkills = ref<SkillSummary[]>([])

// 用户新增/编辑弹窗
const userDialogVisible = ref(false)
const userDialogMode = ref<'create' | 'edit'>('create')
const userSubmitting = ref(false)
const userForm = reactive({
  id: '',
  username: '',
  password: '',
  nickname: '',
  email: '',
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED',
  roleCodes: ['DEVELOPER'] as string[]
})

// 角色新增弹窗
const roleDialogVisible = ref(false)
const roleSubmitting = ref(false)
const roleForm = reactive({
  roleCode: '',
  roleName: '',
  description: ''
})

// 角色权限与技能授权弹窗（菜单+按钮权限使用树形勾选）
const authDialogVisible = ref(false)
const authSubmitting = ref(false)
const permTreeRef = ref<InstanceType<typeof ElTree> | null>(null)
const authForm = reactive({
  roleCode: '',
  roleName: '',
  isAdmin: false,
  permCodes: [] as string[],
  skillNames: [] as string[]
})

const roleNameMap = computed(() => {
  const m: Record<string, string> = {}
  for (const r of roles.value) {
    m[r.roleCode] = r.roleName
  }
  return m
})

const permNameMap = computed(() => {
  const m: Record<string, string> = {}
  for (const p of permissions.value) {
    m[p.permCode] = p.permName
  }
  return m
})

async function loadAll() {
  loading.value = true
  try {
    if (props.section === 'users') {
      const [uList, rList] = await Promise.all([
        api.listUsers().catch(() => []),
        api.listRoles().catch(() => [])
      ])
      users.value = uList
      roles.value = rList
    } else if (props.section === 'roles') {
      const [rList, pList] = await Promise.all([
        api.listRoles().catch(() => []),
        api.listPermissions().catch(() => [])
      ])
      roles.value = rList
      permissions.value = pList
    }
  } finally {
    loading.value = false
  }
}

function openCreateUser() {
  userDialogMode.value = 'create'
  userForm.id = ''
  userForm.username = ''
  userForm.password = ''
  userForm.nickname = ''
  userForm.email = ''
  userForm.status = 'ACTIVE'
  userForm.roleCodes = ['DEVELOPER']
  userDialogVisible.value = true
}

function openEditUser(u: SystemUserItem) {
  userDialogMode.value = 'edit'
  userForm.id = u.id
  userForm.username = u.username
  userForm.password = ''
  userForm.nickname = u.nickname
  userForm.email = u.email
  userForm.status = u.status
  userForm.roleCodes = [...u.roleCodes]
  userDialogVisible.value = true
}

async function handleSubmitUser() {
  if (!userForm.nickname.trim()) {
    return ElMessage.warning('请填写用户昵称')
  }
  if (userDialogMode.value === 'create') {
    if (!userForm.username.trim() || !userForm.password) {
      return ElMessage.warning('请填写用户名与初始密码')
    }
  }
  userSubmitting.value = true
  try {
    if (userDialogMode.value === 'create') {
      await api.createUser({
        username: userForm.username.trim(),
        password: userForm.password,
        nickname: userForm.nickname.trim(),
        email: userForm.email.trim(),
        roleCodes: userForm.roleCodes
      })
      ElMessage.success('用户创建成功')
    } else {
      await api.updateUser(userForm.id, {
        nickname: userForm.nickname.trim(),
        email: userForm.email.trim(),
        status: userForm.status,
        newPassword: userForm.password || undefined
      })
      await api.updateUserRoles(userForm.id, userForm.roleCodes)
      emit('rbac-changed')
      ElMessage.success('用户信息与角色已更新')
    }
    userDialogVisible.value = false
    await loadAll()
  } catch (err: any) {
    ElMessage.error(`${userDialogMode.value === 'create' ? '创建' : '更新'}用户失败: ${err.message}`)
  } finally {
    userSubmitting.value = false
  }
}

async function handleDeleteUser(user: SystemUserItem) {
  try {
    await ElMessageBox.confirm(`确定删除用户「${user.nickname} (${user.username})」吗？`, '删除用户', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await api.deleteUser(user.id)
    await loadAll()
    ElMessage.success('用户已删除')
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      ElMessage.error(`删除失败: ${err.message || err}`)
    }
  }
}

function openCreateRole() {
  roleForm.roleCode = ''
  roleForm.roleName = ''
  roleForm.description = ''
  roleDialogVisible.value = true
}

async function handleSubmitRole() {
  if (!roleForm.roleCode.trim() || !roleForm.roleName.trim()) {
    return ElMessage.warning('请填写角色编码与角色名称')
  }
  roleSubmitting.value = true
  try {
    await api.createRole({
      roleCode: roleForm.roleCode.trim(),
      roleName: roleForm.roleName.trim(),
      description: roleForm.description.trim()
    })
    roleDialogVisible.value = false
    await loadAll()
    emit('rbac-changed')
    ElMessage.success('角色创建成功')
  } catch (err: any) {
    ElMessage.error(`创建角色失败: ${err.message}`)
  } finally {
    roleSubmitting.value = false
  }
}

async function openRoleAuthDialog(role: RoleItem) {
  authForm.roleCode = role.roleCode
  authForm.roleName = role.roleName
  authForm.isAdmin = role.isAdmin
  authForm.permCodes = [...role.permCodes]
  authForm.skillNames = [...role.skillNames]
  authDialogVisible.value = true
  // 菜单树与全量技能仅在打开角色授权弹窗时按需加载
  const [mTree, sList] = await Promise.all([
    api.listMenuTree().catch(() => []),
    api.listAdminAllSkills().catch(() => [])
  ])
  menuTree.value = mTree
  allSkills.value = sList
  await nextTick()
  permTreeRef.value?.setCheckedKeys(authForm.permCodes, false)
}

async function handleSubmitRoleAuth() {
  authSubmitting.value = true
  try {
    const checkedKeys = (permTreeRef.value?.getCheckedKeys(false) as string[]) || authForm.permCodes
    await Promise.all([
      api.updateRolePermissions(authForm.roleCode, checkedKeys),
      api.updateRoleSkills(authForm.roleCode, authForm.skillNames)
    ])
    authDialogVisible.value = false
    await loadAll()
    emit('rbac-changed')
    ElMessage.success(`已保存角色「${authForm.roleName}」的菜单/按钮权限与技能白名单`)
  } catch (err: any) {
    ElMessage.error(`保存授权失败: ${err.message}`)
  } finally {
    authSubmitting.value = false
  }
}

async function handleDeleteRole(role: RoleItem) {
  try {
    await ElMessageBox.confirm(`确定删除角色「${role.roleName} (${role.roleCode})」？`, '删除角色', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await api.deleteRole(role.roleCode)
    await loadAll()
    emit('rbac-changed')
    ElMessage.success('角色已删除')
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      ElMessage.error(`删除角色失败: ${err.message || err}`)
    }
  }
}

onMounted(loadAll)
watch(
  () => props.section,
  () => {
    loadAll()
  }
)
</script>

<template>
  <main class="system-main">
    <div class="system-header">
      <div>
        <h2 style="margin: 0">{{ currentMeta.title }}</h2>
        <div class="system-subtitle">{{ currentMeta.subtitle }}</div>
      </div>
      <div class="system-actions">
        <AuthPermission v-if="section === 'users'" perm="sys:user:create">
          <el-button type="primary" @click="openCreateUser">+ 新增用户</el-button>
        </AuthPermission>
        <AuthPermission v-else-if="section === 'roles'" perm="sys:role:create">
          <el-button type="primary" @click="openCreateRole">+ 新增角色</el-button>
        </AuthPermission>
        <el-button :loading="loading" @click="loadAll">刷新</el-button>
      </div>
    </div>

    <!-- 用户管理 -->
    <div v-if="section === 'users'" class="section-body">
      <el-table :data="users" border>
        <el-table-column prop="username" label="用户名" width="140" />
        <el-table-column prop="nickname" label="昵称" width="140" />
        <el-table-column prop="email" label="邮箱" min-width="180" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'danger'" size="small">
              {{ row.status === 'ACTIVE' ? '启用' : '禁用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="已绑定角色" min-width="200">
          <template #default="{ row }">
            <div class="tag-list">
              <el-tag v-for="rc in row.roleCodes" :key="rc" size="small" effect="plain">
                {{ roleNameMap[rc] ? `${roleNameMap[rc]} (${rc})` : rc }}
              </el-tag>
              <span v-if="!row.roleCodes || row.roleCodes.length === 0" class="muted-text">未分配</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <AuthPermission perm="sys:user:edit">
              <el-button size="small" type="primary" text @click="openEditUser(row)">编辑</el-button>
            </AuthPermission>
            <AuthPermission v-if="row.username !== 'admin'" perm="sys:user:delete">
              <el-button size="small" type="danger" text @click="handleDeleteUser(row)">删除</el-button>
            </AuthPermission>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <!-- 角色授权 -->
    <div v-else class="section-body">
      <el-table :data="roles" border>
        <el-table-column prop="roleCode" label="角色编码" width="140" />
        <el-table-column prop="roleName" label="角色名称" width="130" />
        <el-table-column prop="description" label="描述" min-width="180" />
        <el-table-column label="菜单与按钮权限" min-width="240">
          <template #default="{ row }">
            <div class="tag-list">
              <el-tag v-for="pc in row.permCodes" :key="pc" size="small" type="info" effect="plain">
                {{ permNameMap[pc] || pc }}
              </el-tag>
              <span v-if="!row.permCodes || row.permCodes.length === 0" class="muted-text">未配置</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="Agent 技能白名单" min-width="200">
          <template #default="{ row }">
            <div class="tag-list">
              <el-tag v-for="sk in row.skillNames" :key="sk" size="small" type="success" effect="plain">
                {{ sk }}
              </el-tag>
              <span v-if="!row.skillNames || row.skillNames.length === 0" class="muted-text">无可用技能</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="{ row }">
            <AuthPermission :perm="['sys:role:edit', 'sys:role:auth', 'sys:role:manage', 'sys:skill:grant']">
              <el-button size="small" type="primary" text @click="openRoleAuthDialog(row)">编辑授权</el-button>
            </AuthPermission>
            <AuthPermission v-if="!row.isAdmin" perm="sys:role:delete">
              <el-button size="small" type="danger" text @click="handleDeleteRole(row)">删除</el-button>
            </AuthPermission>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <!-- 新增 / 编辑用户弹窗 -->
    <el-dialog
      v-model="userDialogVisible"
      :title="userDialogMode === 'create' ? '新增用户' : `编辑用户：${userForm.username}`"
      width="480px"
    >
      <el-form :model="userForm" label-width="88px">
        <el-form-item label="用户名" required>
          <el-input
            v-model="userForm.username"
            :disabled="userDialogMode === 'edit'"
            placeholder="3-64位字母、数字、点、下划线或短横线"
          />
        </el-form-item>
        <el-form-item :label="userDialogMode === 'create' ? '初始密码' : '重置密码'" :required="userDialogMode === 'create'">
          <el-input
            v-model="userForm.password"
            type="password"
            show-password
            :placeholder="userDialogMode === 'create' ? '至少 6 位' : '留空表示不修改密码'"
          />
        </el-form-item>
        <el-form-item label="昵称" required>
          <el-input v-model="userForm.nickname" placeholder="如 张三" />
        </el-form-item>
        <el-form-item label="邮箱">
          <el-input v-model="userForm.email" placeholder="可选，如 alice@company.com" />
        </el-form-item>
        <el-form-item v-if="userDialogMode === 'edit'" label="账号状态">
          <el-radio-group v-model="userForm.status" :disabled="userForm.username === 'admin'">
            <el-radio value="ACTIVE">启用</el-radio>
            <el-radio value="DISABLED">禁用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="分配角色">
          <el-select v-model="userForm.roleCodes" multiple style="width: 100%" placeholder="选择角色">
            <el-option
              v-for="r in roles"
              :key="r.roleCode"
              :label="`${r.roleName} (${r.roleCode})`"
              :value="r.roleCode"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="userDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="userSubmitting" @click="handleSubmitUser">确定</el-button>
      </template>
    </el-dialog>

    <!-- 新增角色弹窗 -->
    <el-dialog v-model="roleDialogVisible" title="新增角色" width="460px">
      <el-form :model="roleForm" label-width="88px">
        <el-form-item label="角色编码" required>
          <el-input v-model="roleForm.roleCode" placeholder="如 ANALYST（大写字母/数字/下划线）" />
        </el-form-item>
        <el-form-item label="角色名称" required>
          <el-input v-model="roleForm.roleName" placeholder="如 数据分析师" />
        </el-form-item>
        <el-form-item label="角色描述">
          <el-input v-model="roleForm.description" type="textarea" :rows="3" placeholder="角色职责说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="roleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="roleSubmitting" @click="handleSubmitRole">创建</el-button>
      </template>
    </el-dialog>

    <!-- 编辑角色菜单/按钮权限与技能授权弹窗 -->
    <el-dialog v-model="authDialogVisible" :title="`编辑角色授权：${authForm.roleName} (${authForm.roleCode})`" width="600px">
      <el-form :model="authForm" label-width="112px">
        <el-form-item label="菜单与按钮权限">
          <div class="perm-tree-box">
            <el-tree
              ref="permTreeRef"
              :data="menuTree"
              node-key="permCode"
              show-checkbox
              check-strictly
              default-expand-all
              :props="{ label: 'permName', children: 'children' }"
            >
              <template #default="{ data }">
                <span class="tree-node-row">
                  <span>{{ data.permName }}</span>
                  <el-tag
                    size="small"
                    :type="data.permType === 'DIR' ? 'warning' : data.permType === 'MENU' ? 'primary' : 'info'"
                    style="margin-left: 6px"
                  >
                    {{ data.permType === 'DIR' ? '目录' : data.permType === 'MENU' ? '菜单' : '按钮' }}
                  </el-tag>
                  <span class="tree-node-code">{{ data.permCode }}</span>
                </span>
              </template>
            </el-tree>
          </div>
        </el-form-item>
        <el-form-item label="Agent 技能白名单">
          <el-select
            v-model="authForm.skillNames"
            multiple
            filterable
            clearable
            style="width: 100%"
            placeholder="选择允许该角色在对话中使用的技能"
          >
            <el-option v-for="sk in allSkills" :key="sk.name" :label="sk.name" :value="sk.name" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="authDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="authSubmitting" @click="handleSubmitRoleAuth">保存授权</el-button>
      </template>
    </el-dialog>
  </main>
</template>

<style scoped>
.system-main {
  flex: 1;
  min-height: 0;
  max-height: calc(100% - 32px);
  margin: 16px;
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  overflow-y: auto;
  overflow-x: hidden;
  background: #ffffff;
  border-radius: 4px;
  box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06);
}

.system-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 18px;
  flex-shrink: 0;
}

.system-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.system-subtitle {
  font-size: 13px;
  color: #64748b;
  margin-top: 4px;
}

.section-body {
  flex: 1;
  min-height: 0;
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.muted-text {
  color: #94a3b8;
  font-size: 12px;
}

.perm-tree-box {
  width: 100%;
  max-height: 280px;
  overflow-y: auto;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  padding: 8px;
}

.tree-node-row {
  display: inline-flex;
  align-items: center;
  font-size: 13px;
}

.tree-node-code {
  margin-left: 8px;
  font-size: 11.5px;
  color: #94a3b8;
}
</style>
