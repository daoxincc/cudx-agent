<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Key } from '@element-plus/icons-vue'
import { systemApi, type PermissionItem, type RoleItem } from '../../../api/system'
import { showApiError } from '../../../utils/http'
import { useAuthStore } from '../../../stores/auth'
import { registerDynamicRoutes } from '../../../router'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import RoleForm from './Form.vue'
import RoleAuthForm from './AuthForm.vue'

const DATA_SCOPE_LABEL: Record<string, { text: string; type: 'danger' | 'primary' | 'warning' | 'success' | 'info' }> = {
  ALL: { text: '全部数据', type: 'danger' },
  ORG_AND_CHILD: { text: '本组织及下级', type: 'primary' },
  CUSTOM: { text: '自定义组织', type: 'warning' },
  ORG: { text: '仅本组织', type: 'success' },
  SELF: { text: '仅本人', type: 'info' }
}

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
  <CudxPage title="角色授权" subtitle="维护角色及其可访问的动态菜单、按钮权限与 Agent 技能白名单">
    <template #actions>
      <AuthPermission perm="sys:role:create">
        <el-button type="primary" @click="roleFormRef?.openCreate()">+ 新增角色</el-button>
      </AuthPermission>
      <el-button :loading="tableRef?.loading" @click="handleRefresh">刷新</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="systemApi.listRoles"
      :pagination="false"
      row-key="id"
      error-message="加载角色列表失败"
    >
      <el-table-column prop="roleCode" label="角色编码" width="130" />
      <el-table-column prop="roleName" label="角色名称" width="120" />
      <el-table-column label="数据权限" width="130" align="center">
        <template #default="{ row }">
          <el-tag
            size="small"
            :type="(DATA_SCOPE_LABEL[row.dataScope] || DATA_SCOPE_LABEL.SELF).type"
            effect="plain"
          >
            {{ (DATA_SCOPE_LABEL[row.dataScope] || DATA_SCOPE_LABEL.SELF).text }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="description" label="描述" min-width="160" />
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
      <el-table-column label="操作" width="185" fixed="right">
        <template #default="{ row }">
          <AuthPermission :perm="['sys:role:edit', 'sys:role:auth', 'sys:role:manage', 'sys:skill:grant']">
            <el-button size="small" type="primary" link :icon="Key" @click="authFormRef?.open(row)">编辑授权</el-button>
          </AuthPermission>
          <AuthPermission v-if="!row.isAdmin" perm="sys:role:delete">
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteRole(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <RoleForm ref="roleFormRef" @submitted="handleSubmitted" />
    <RoleAuthForm ref="authFormRef" @submitted="handleSubmitted" />
  </CudxPage>
</template>

<style scoped>
.tag-list { display: flex; flex-wrap: wrap; gap: 4px; }
.muted-text { color: #94a3b8; font-size: 12px; }
</style>
