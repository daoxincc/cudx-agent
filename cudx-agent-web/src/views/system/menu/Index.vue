<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { MenuTreeNode } from '../../../api/auth'
import { systemApi } from '../../../api/system'
import { showApiError } from '../../../api/http'
import { useAuthStore } from '../../../stores/auth'
import { registerDynamicRoutes } from '../../../router'
import CudxTable from '../../../components/CudxTable.vue'
import MenuForm from './Form.vue'

const authStore = useAuthStore()

const menuTree = ref<MenuTreeNode[]>([])
const tableRef = ref<InstanceType<typeof CudxTable<MenuTreeNode>> | null>(null)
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

function typeTagColor(type: string) {
  if (type === 'DIR') return 'warning'
  if (type === 'MENU') return 'primary'
  return 'info'
}

function typeLabel(type: string) {
  if (type === 'DIR') return '目录'
  if (type === 'MENU') return '菜单'
  return '按钮'
}
</script>

<template>
  <main class="menu-main">
    <div class="menu-header">
      <div>
        <h2 style="margin: 0">菜单管理</h2>
        <div class="menu-subtitle">
          维护系统目录、动态路由菜单及菜单下的按钮权限；修改后实时生效于左侧导航、动态路由表与 AuthPermission 按钮权限组件
        </div>
      </div>
      <div class="menu-actions">
        <AuthPermission perm="sys:menu:create">
          <el-button type="primary" @click="formRef?.openCreate()">+ 新增菜单</el-button>
        </AuthPermission>
        <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
      </div>
    </div>

    <CudxTable
      ref="tableRef"
      :request="systemApi.listMenuTree"
      :pagination="false"
      tree
      error-message="加载菜单树失败"
      @loaded="(rows) => (menuTree = rows)"
    >
      <el-table-column prop="permName" label="菜单 / 按钮名称" min-width="200" />
      <el-table-column label="类型" width="84" align="center">
        <template #default="{ row }">
          <el-tag :type="typeTagColor(row.permType)" size="small">{{ typeLabel(row.permType) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="permCode" label="权限标识" min-width="180" />
      <el-table-column prop="routePath" label="路由路径" min-width="140" />
      <el-table-column prop="component" label="组件标识" min-width="150" />
      <el-table-column prop="icon" label="图标" width="120" />
      <el-table-column prop="sortOrder" label="排序" width="76" align="center" />
      <el-table-column label="状态" width="84" align="center">
        <template #default="{ row }">
          <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'danger'" size="small">
            {{ row.status === 'ACTIVE' ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="210" fixed="right">
        <template #default="{ row }">
          <AuthPermission v-if="row.permType !== 'BUTTON'" perm="sys:menu:create">
            <el-button size="small" type="success" link @click="formRef?.openCreate(row)">
              {{ row.permType === 'DIR' ? '新增子菜单' : '新增按钮' }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="sys:menu:edit">
            <el-button size="small" type="primary" link @click="formRef?.openEdit(row)">编辑</el-button>
          </AuthPermission>
          <AuthPermission
            v-if="row.permCode !== 'menu:system' && row.permCode !== 'menu:system:menus'"
            perm="sys:menu:delete"
          >
            <el-button size="small" type="danger" link @click="handleDelete(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <MenuForm ref="formRef" :menu-tree="menuTree" @submitted="handleSubmitted" />
  </main>
</template>

<style scoped>
.menu-main { flex: 1; min-height: 0; max-height: calc(100% - 32px); margin: 16px; padding: 20px 24px; display: flex; flex-direction: column; overflow: hidden; background: #ffffff; border-radius: 4px; box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06); }
.menu-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 18px; flex-shrink: 0; }
.menu-subtitle { font-size: 13px; color: #64748b; margin-top: 4px; }
.menu-actions { display: flex; align-items: center; gap: 8px; }
</style>
