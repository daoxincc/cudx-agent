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
    await ElMessageBox.confirm(
      t('system.user.deleteConfirm', { nickname: user.nickname, username: user.username }),
      t('system.user.deleteTitle'),
      {
        type: 'warning',
        confirmButtonText: t('common.delete'),
        cancelButtonText: t('common.cancel')
      }
    )
    await systemApi.deleteUser(user.id)
    await tableRef.value?.removeAndReload()
    ElMessage.success(t('system.user.deleteSuccess'))
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, t('system.user.deleteFailed'))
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
      :error-message="t('system.user.loadFailed')"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.keyword"
          :placeholder="t('system.user.searchPlaceholder')"
          clearable
          style="width: 240px"
          @keyup.enter="search"
          @clear="search"
        />
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          :placeholder="t('system.user.accountStatus')"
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
          :placeholder="t('system.user.belongOrg')"
          style="width: 190px"
          @change="search"
        />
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

      <el-table-column prop="username" :label="t('system.user.username')" width="140" />
      <el-table-column prop="nickname" :label="t('system.user.nickname')" width="140" />
      <el-table-column prop="email" :label="t('system.user.email')" min-width="180" />
      <el-table-column :label="t('common.status')" width="90" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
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
              {{ a.orgName }} · {{ roleNameMap[a.roleCode] || a.roleCode }}{{ a.primary ? t('system.user.primarySuffix') : '' }}
            </el-tag>
            <span v-if="!row.assignments || row.assignments.length === 0" class="muted-text">{{ t('system.user.unassigned') }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.actions')" width="160" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:user:edit">
            <el-button size="small" type="primary" link :icon="Edit" @click="formRef?.openEdit(row)">{{ t('common.edit') }}</el-button>
          </AuthPermission>
          <AuthPermission v-if="row.username !== 'admin'" perm="sys:user:delete">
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
