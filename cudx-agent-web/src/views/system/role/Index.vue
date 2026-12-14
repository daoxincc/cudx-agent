<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { systemApi, type PermissionItem, type RoleItem } from '../../../api/system'
import { showApiError } from '../../../api/http'
import { useAuthStore } from '../../../stores/auth'
import { registerDynamicRoutes } from '../../../router'
import CudxTable from '../../../components/CudxTable.vue'
import RoleForm from './Form.vue'
import RoleAuthForm from './AuthForm.vue'

const authStore = useAuthStore()

const permissions = ref<PermissionItem[]>([])
const tableRef = ref<InstanceType<typeof CudxTable<RoleItem>> | null>(null)
const roleFormRef = ref<InstanceType<typeof RoleForm> | null>(null)
const authFormRef = ref<InstanceType<typeof RoleAuthForm> | null>(null)

const permNameMap = computed(() => {
  const m: Record<string, string> = {}
  for (const p of permissions.value) {
    m[p.permCode] = p.permName
  }
  return m
})

async function syncCurrentUserSession() {
  try {
    const profile = await authStore.fetchCurrentUser()
    registerDynamicRoutes(profile.menus || [])
    authStore.markRoutesLoaded(true)
  } catch {
    // ignore
  }
}

async function loadPermissions() {
  permissions.value = await systemApi.listPermissions().catch(() => [])
}

async function handleRefresh() {
  await Promise.all([loadPermissions(), tableRef.value?.reload()])
}

async function handleSubmitted() {
  await handleRefresh()
  await syncCurrentUserSession()
}

async function handleDeleteRole(role: RoleItem) {
  try {
    await ElMessageBox.confirm(`确定删除角色「${role.roleName} (${role.roleCode})」？`, '删除角色', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await systemApi.deleteRole(role.roleCode)
    await handleSubmitted()
    ElMessage.success('角色已删除')
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '删除角色失败')
    }
  }
}

onMounted(loadPermissions)
</script>

<template>
  <main class="system-main">
    <div class="system-header">
      <div>
        <h2 style="margin: 0">角色授权</h2>
        <div class="system-subtitle">维护角色及其可访问的动态菜单、按钮权限与 Agent 技能白名单</div>
      </div>
      <div class="system-actions">
        <AuthPermission perm="sys:role:create">
          <el-button type="primary" @click="roleFormRef?.openCreate()">+ 新增角色</el-button>
        </AuthPermission>
        <el-button :loading="tableRef?.loading" @click="handleRefresh">刷新</el-button>
      </div>
    </div>

    <CudxTable
      ref="tableRef"
      :request="systemApi.listRoles"
      :pagination="false"
      row-key="id"
      error-message="加载角色列表失败"
    >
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
            <el-button size="small" type="primary" link @click="authFormRef?.open(row)">编辑授权</el-button>
          </AuthPermission>
          <AuthPermission v-if="!row.isAdmin" perm="sys:role:delete">
            <el-button size="small" type="danger" link @click="handleDeleteRole(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <RoleForm ref="roleFormRef" @submitted="handleSubmitted" />
    <RoleAuthForm ref="authFormRef" @submitted="handleSubmitted" />
  </main>
</template>

<style scoped>
.system-main { flex: 1; min-height: 0; max-height: calc(100% - 32px); margin: 16px; padding: 20px 24px; display: flex; flex-direction: column; overflow: hidden; background: #ffffff; border-radius: 4px; box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06); }
.system-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 18px; flex-shrink: 0; }
.system-actions { display: flex; align-items: center; gap: 8px; }
.system-subtitle { font-size: 13px; color: #64748b; margin-top: 4px; }
.tag-list { display: flex; flex-wrap: wrap; gap: 4px; }
.muted-text { color: #94a3b8; font-size: 12px; }
</style>
