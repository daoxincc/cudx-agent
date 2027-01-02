<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit } from '@element-plus/icons-vue'
import { systemApi, type OrgTreeNode, type RoleItem, type SystemUserItem } from '@/api/system'
import { showApiError } from '@/utils/http'
import { logWarn, withFallback } from '@/utils/errorLog'
import { useAuthStore } from '@/stores/auth'
import { registerDynamicRoutes } from '@/router'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import UserForm from './Form.vue'

defineOptions({ name: 'SystemUsersView' })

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
  } catch (err: unknown) {
    logWarn('SystemUsers', '同步当前用户权限与动态菜单失败', err)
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
    await ElMessageBox.confirm(
      // 确定删除用户「{nickname} ({username})」吗？
      t('system.user.deleteConfirm', { nickname: user.nickname, username: user.username }),
      // 删除用户
      t('system.user.deleteTitle'),
      {
        type: 'warning',
        // 删除
        confirmButtonText: t('common.delete'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    await systemApi.deleteUser(user.id)
    await tableRef.value?.removeAndReload()
    // 用户已删除
    ElMessage.success(t('system.user.deleteSuccess'))
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 删除失败
      showApiError(err, t('system.user.deleteFailed'))
    }
  }
}

onMounted(async () => {
  const [roleList, orgs] = await Promise.all([
    withFallback(systemApi.listRoles(), [], 'SystemUsers.listRoles'),
    withFallback(systemApi.listOrgTree(), [], 'SystemUsers.listOrgTree')
  ])
  roles.value = roleList
  orgTree.value = orgs
})
const { t } = useI18n()
</script>

<template>
  <!-- 用户管理 / 管理系统账号、多组织任职身份与角色授权 -->
  <CudxPage :title="t('system.user.title')" :subtitle="t('system.user.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:user:create">
        <!-- 新增用户 -->
        <el-button type="primary" @click="formRef?.openCreate()">+ {{ t('system.user.create') }}</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载用户列表失败 -->
    <CudxTable
      ref="tableRef"
      :request="systemApi.listUsers"
      :query="query"
      row-key="id"
      :error-message="t('system.user.loadFailed')"
    >
      <template #search="{ search }">
        <!-- 搜索用户名 / 昵称 / 邮箱 -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('system.user.searchPlaceholder')"
          clearable
          style="width: 240px"
          @keyup.enter="search"
          @clear="search"
        />
        <!-- 账号状态 -->
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          :placeholder="t('system.user.accountStatus')"
          style="width: 130px"
          @change="search"
        />
        <!-- 所属组织 -->
        <el-tree-select
          v-model="query.orgId"
          :data="orgTree"
          node-key="id"
          :props="{ label: 'orgName', children: 'children' }"
          check-strictly
          default-expand-all
          clearable
          filterable
          :placeholder="t('system.user.belongOrg')"
          style="width: 190px"
          @change="search"
        />
        <!-- 所属角色 -->
        <el-select
          v-model="query.roleCode"
          :placeholder="t('system.user.belongRole')"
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

      <!-- 用户名 -->
      <el-table-column prop="username" :label="t('system.user.username')" width="140" />
      <!-- 昵称 -->
      <el-table-column prop="nickname" :label="t('system.user.nickname')" width="140" />
      <!-- 邮箱 -->
      <el-table-column prop="email" :label="t('system.user.email')" min-width="180" />
      <!-- 状态 -->
      <el-table-column :label="t('common.status')" width="90" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
      <!-- 组织与任职 -->
      <el-table-column :label="t('system.user.assignments')" min-width="260">
        <template #default="{ row }">
          <div class="tag-list">
            <el-tag
              v-for="a in row.assignments || []"
              :key="`${a.orgId}-${a.roleCode}`"
              size="small"
              :type="a.primary ? 'primary' : 'info'"
              effect="plain"
            >
              <!-- (主) -->
              {{ a.orgName }} · {{ roleNameMap[a.roleCode] || a.roleCode }}{{ a.primary ? t('system.user.primarySuffix') : '' }}
            </el-tag>
            <!-- 未分配 -->
            <span v-if="!row.assignments || row.assignments.length === 0" class="muted-text">{{ t('system.user.unassigned') }}</span>
          </div>
        </template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="160" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:user:edit">
            <!-- 编辑 -->
            <el-button size="small" type="primary" link :icon="Edit" @click="formRef?.openEdit(row)">{{ t('common.edit') }}</el-button>
          </AuthPermission>
          <AuthPermission v-if="row.username !== 'admin'" perm="sys:user:delete">
            <!-- 删除 -->
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteUser(row)">{{ t('common.delete') }}</el-button>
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
  color: var(--cudx-text-placeholder);
  font-size: 12px;
}
</style>
