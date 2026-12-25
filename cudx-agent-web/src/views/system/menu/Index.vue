<script setup lang="ts">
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
      `确定删除「${row.permName} (${row.permCode})」及其所有下级菜单/按钮权限吗？`,
      '删除菜单节点',
      {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消'
      }
    )
    await systemApi.deleteMenu(row.id)
    await tableRef.value?.reload()
    await syncCurrentUserMenus()
    ElMessage.success('已删除，动态路由已刷新')
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '删除失败')
    }
  }
}
</script>

<template>
  <CudxPage
    title="菜单管理"
    subtitle="维护系统目录、动态路由菜单及菜单下的按钮权限；修改后实时生效于左侧导航、动态路由表与 AuthPermission 按钮权限组件"
  >
    <template #actions>
      <AuthPermission perm="sys:menu:create">
        <el-button type="primary" @click="formRef?.openCreate()">+ 新增菜单</el-button>
      </AuthPermission>
      <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="systemApi.listMenuTree"
      :pagination="false"
      tree
      error-message="加载菜单树失败"
      @loaded="(rows) => (menuTree = rows)"
    >
      <el-table-column prop="permName" label="菜单 / 按钮名称" min-width="200" />
      <el-table-column label="类型" width="120" align="center">
        <template #default="{ row }">
          <BizDictTag
            v-if="row.permType === 'MENU' && row.linkType && row.linkType !== 'INTERNAL'"
            code="sys_menu_link_type"
            :value="row.linkType"
          />
          <BizDictTag v-else code="sys_perm_type" :value="row.permType" />
        </template>
      </el-table-column>
      <el-table-column prop="permCode" label="权限标识" min-width="180" />
      <el-table-column label="路由 / 外链地址" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.linkType && row.linkType !== 'INTERNAL'">{{ row.linkUrl }}</span>
          <span v-else>{{ row.routePath }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="component" label="组件标识" min-width="150" />
      <el-table-column prop="icon" label="图标" width="150" />
      <el-table-column prop="sortOrder" label="排序" width="76" align="center" />
      <el-table-column label="状态" width="84" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="250" fixed="right">
        <template #default="{ row }">
          <AuthPermission v-if="row.permType !== 'BUTTON'" perm="sys:menu:create">
            <el-button size="small" type="success" link :icon="Plus" @click="formRef?.openCreate(row)">
              {{ row.permType === 'DIR' ? '新增子菜单' : '新增按钮' }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="sys:menu:edit">
            <el-button size="small" type="primary" link :icon="Edit" @click="formRef?.openEdit(row)">编辑</el-button>
          </AuthPermission>
          <AuthPermission
            v-if="row.permCode !== 'menu:system' && row.permCode !== 'menu:system:menus'"
            perm="sys:menu:delete"
          >
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <MenuForm ref="formRef" :menu-tree="menuTree" @submitted="handleSubmitted" />
  </CudxPage>
</template>
