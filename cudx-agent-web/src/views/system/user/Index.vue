<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { systemApi, type RoleItem, type SystemUserItem } from '../../../api/system'
import { showApiError } from '../../../api/http'
import { useAuthStore } from '../../../stores/auth'
import { registerDynamicRoutes } from '../../../router'
import CudxTable from '../../../components/CudxTable.vue'
import UserForm from './Form.vue'

const authStore = useAuthStore()

const roles = ref<RoleItem[]>([])
const tableRef = ref<InstanceType<typeof CudxTable<SystemUserItem>> | null>(null)
const formRef = ref<InstanceType<typeof UserForm> | null>(null)

const query = reactive({
  keyword: '',
  status: '' as '' | 'ACTIVE' | 'DISABLED',
  roleCode: ''
})

const roleNameMap = computed(() => {
  const m: Record<string, string> = {}
  for (const r of roles.value) {
    m[r.roleCode] = r.roleName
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

async function handleFormSubmitted(roleUpdated: boolean) {
  await tableRef.value?.reload()
  if (roleUpdated) {
    await syncCurrentUserSession()
  }
}

async function handleDeleteUser(user: SystemUserItem) {
  try {
    await ElMessageBox.confirm(`确定删除用户「${user.nickname} (${user.username})」吗？`, '删除用户', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await systemApi.deleteUser(user.id)
    await tableRef.value?.removeAndReload()
    ElMessage.success('用户已删除')
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '删除失败')
    }
  }
}

onMounted(async () => {
  roles.value = await systemApi.listRoles().catch(() => [])
})
</script>

<template>
  <main class="system-main">
    <div class="system-header">
      <div>
        <h2 style="margin: 0">用户管理</h2>
        <div class="system-subtitle">维护平台登录账号、状态、密码重置与用户角色绑定</div>
      </div>
      <div class="system-actions">
        <AuthPermission perm="sys:user:create">
          <el-button type="primary" @click="formRef?.openCreate()">+ 新增用户</el-button>
        </AuthPermission>
        <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
      </div>
    </div>

    <CudxTable
      ref="tableRef"
      :request="systemApi.listUsers"
      :query="query"
      row-key="id"
      error-message="加载用户列表失败"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.keyword"
          placeholder="搜索用户名 / 昵称 / 邮箱"
          clearable
          style="width: 240px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-select
          v-model="query.status"
          placeholder="账号状态"
          clearable
          style="width: 130px"
          @change="search"
        >
          <el-option label="启用" value="ACTIVE" />
          <el-option label="禁用" value="DISABLED" />
        </el-select>
        <el-select
          v-model="query.roleCode"
          placeholder="所属角色"
          clearable
          filterable
          style="width: 180px"
          @change="search"
        >
          <el-option
            v-for="r in roles"
            :key="r.roleCode"
            :label="`${r.roleName} (${r.roleCode})`"
            :value="r.roleCode"
          />
        </el-select>
      </template>

      <el-table-column prop="username" label="用户名" width="140" />
      <el-table-column prop="nickname" label="昵称" width="140" />
      <el-table-column prop="email" label="邮箱" min-width="180" />
      <el-table-column label="状态" width="90" align="center">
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
            <el-button size="small" type="primary" link @click="formRef?.openEdit(row)">编辑</el-button>
          </AuthPermission>
          <AuthPermission v-if="row.username !== 'admin'" perm="sys:user:delete">
            <el-button size="small" type="danger" link @click="handleDeleteUser(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <UserForm ref="formRef" :roles="roles" @submitted="handleFormSubmitted" />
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
  overflow: hidden;
  background: #ffffff;
  border-radius: 4px;
  box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06);
}

.system-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 14px;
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

.tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.muted-text {
  color: #94a3b8;
  font-size: 12px;
}
</style>
