<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus } from '@element-plus/icons-vue'
import type { MenuTreeNode } from '@/api/auth'
import { systemApi } from '@/api/system'
import { showApiError } from '@/utils/http'
import { useAuthStore } from '@/stores/auth'
import { registerDynamicRoutes } from '@/router'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import MenuForm from './Form.vue'

const authStore = useAuthStore()

const menuTree = ref<MenuTreeNode[]>([])
const tableRef = ref<CudxTableInstance<MenuTreeNode> | null>(null)
const formRef = ref<InstanceType<typeof MenuForm> | null>(null)

async function syncCurrentUserMenus() {
  try {
    const profile = await authStore.fetchCurrentUser()
    registerDynamicRoutes(profile.menus || [])
    authStore.markRoutesLoaded(true)
  } catch {
    // ignore
  }
}

async function handleSubmitted() {
  await tableRef.value?.reload()
  await syncCurrentUserMenus()
}

async function handleDelete(row: MenuTreeNode) {
  try {
    await ElMessageBox.confirm(
      t('system.menu.deleteConfirm', { name: row.permName, code: row.permCode }),
      t('system.menu.deleteTitle'),
      {
        type: 'warning',
        confirmButtonText: t('common.delete'),
        cancelButtonText: t('common.cancel')
      }
    )
    await systemApi.deleteMenu(row.id)
    await tableRef.value?.reload()
    await syncCurrentUserMenus()
    ElMessage.success(t('system.menu.deleteSuccess'))
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, t('system.menu.deleteFailed'))
    }
  }
}
const { t } = useI18n()
</script>

<template>
  <CudxPage :title="t('system.menu.title')" :subtitle="t('system.menu.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:menu:create">
        <el-button type="primary" @click="formRef?.openCreate()">+ {{ t('system.menu.createTop') }}</el-button>
      </AuthPermission>
      <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="systemApi.listMenuTree"
      :pagination="false"
      tree
      :error-message="t('system.menu.loadTreeFailed')"
      @loaded="(rows) => (menuTree = rows)"
    >
      <el-table-column prop="permName" :label="t('system.menu.permName')" min-width="200" />
      <el-table-column :label="t('system.menu.permType')" width="120" align="center">
        <template #default="{ row }">
          <BizDictTag
            v-if="row.permType === 'MENU' && row.linkType && row.linkType !== 'INTERNAL'"
            code="sys_menu_link_type"
            :value="row.linkType"
          />
          <BizDictTag v-else code="sys_perm_type" :value="row.permType" />
        </template>
      </el-table-column>
      <el-table-column prop="permCode" :label="t('system.menu.permCode')" min-width="180" />
      <el-table-column :label="t('system.menu.routePath')" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.linkType && row.linkType !== 'INTERNAL'">{{ row.linkUrl }}</span>
          <span v-else>{{ row.routePath }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="component" :label="t('system.menu.component')" min-width="150" />
      <el-table-column prop="icon" :label="t('system.menu.icon')" width="150" />
      <el-table-column prop="sortOrder" :label="t('system.menu.sortOrder')" width="76" align="center" />
      <el-table-column :label="t('common.status')" width="84" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column :label="t('common.actions')" width="250" fixed="right">
        <template #default="{ row }">
          <AuthPermission v-if="row.permType !== 'BUTTON'" perm="sys:menu:create">
            <el-button size="small" type="success" link :icon="Plus" @click="formRef?.openCreate(row)">
              {{ t('system.menu.createChild') }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="sys:menu:edit">
            <el-button size="small" type="primary" link :icon="Edit" @click="formRef?.openEdit(row)">
              {{ t('common.edit') }}
            </el-button>
          </AuthPermission>
          <AuthPermission
            v-if="row.permCode !== 'menu:system' && row.permCode !== 'menu:system:menus'"
            perm="sys:menu:delete"
          >
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(row)">
              {{ t('common.delete') }}
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <MenuForm ref="formRef" :menu-tree="menuTree" @submitted="handleSubmitted" />
  </CudxPage>
</template>
