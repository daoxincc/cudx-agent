<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit } from '@element-plus/icons-vue'
import { systemApi, type OrgTreeNode, type RoleItem, type SystemUserItem } from '@/api/system'
import { showApiError } from '@/utils/http'
import { useAuthStore } from '@/stores/auth'
import { registerDynamicRoutes } from '@/router'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import UserForm from './Form.vue'

const authStore = useAuthStore()

const roles = ref<RoleItem[]>([])
const orgTree = ref<OrgTreeNode[]>([])
const tableRef = ref<CudxTableInstance<SystemUserItem> | null>(null)
const formRef = ref<InstanceType<typeof UserForm> | null>(null)

const query = reactive({
  keyword: '',
  status: '' as '' | 'ACTIVE' | 'DISABLED',
  roleCode: '',
  orgId: ''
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
  const [roleList, orgs] = await Promise.all([
    systemApi.listRoles().catch(() => []),
    systemApi.listOrgTree().catch(() => [])
  ])
  roles.value = roleList
  orgTree.value = orgs
})
const { t } = useI18n()
</script>

<template>
  <CudxPage :title="t('system.user.title')" :subtitle="t('system.user.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:user:create">
        <el-button type="primary" @click="formRef?.openCreate()">+ {{ t('system.user.create') }}</el-button>
      </AuthPermission>
      <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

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
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          placeholder="账号状态"
          style="width: 130px"
          @change="search"
        />
        <el-tree-select
          v-model="query.orgId"
          :data="orgTree"
          node-key="id"
          :props="{ label: 'orgName', children: 'children' }"
          check-strictly
          default-expand-all
          clearable
          filterable
          placeholder="所属组织"
          style="width: 190px"
          @change="search"
        />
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
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="组织与任职" min-width="260">
        <template #default="{ row }">
          <div class="tag-list">
            <el-tag
              v-for="a in row.assignments || []"
              :key="`${a.orgId}-${a.roleCode}`"
              size="small"
              :type="a.primary ? 'primary' : 'info'"
              effect="plain"
            >
              {{ a.orgName }} · {{ roleNameMap[a.roleCode] || a.roleCode }}{{ a.primary ? ' (主)' : '' }}
            </el-tag>
            <span v-if="!row.assignments || row.assignments.length === 0" class="muted-text">未分配</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:user:edit">
            <el-button size="small" type="primary" link :icon="Edit" @click="formRef?.openEdit(row)">编辑</el-button>
          </AuthPermission>
          <AuthPermission v-if="row.username !== 'admin'" perm="sys:user:delete">
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteUser(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <UserForm ref="formRef" :roles="roles" :org-tree="orgTree" @submitted="handleFormSubmitted" />
  </CudxPage>
</template>

<style scoped>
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
