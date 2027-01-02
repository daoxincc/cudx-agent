<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus } from '@element-plus/icons-vue'
import type { MenuTreeNode } from '@/api/auth'
import { systemApi } from '@/api/system'
import { showApiError } from '@/utils/http'
import { logWarn } from '@/utils/errorLog'
import { useAuthStore } from '@/stores/auth'
import { useDict } from '@/composables/useDict'
import { registerDynamicRoutes } from '@/router'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import MenuForm from './Form.vue'

defineOptions({ name: 'SystemMenusView' })

useDict('sys_menu_link_type', 'sys_perm_type', 'sys_common_status')

const authStore = useAuthStore()

const menuTree = ref<MenuTreeNode[]>([])
const tableRef = ref<CudxTableInstance<MenuTreeNode> | null>(null)
const formRef = ref<InstanceType<typeof MenuForm> | null>(null)

async function syncCurrentUserMenus() {
  try {
    const profile = await authStore.fetchCurrentUser()
    registerDynamicRoutes(profile.menus || [])
    authStore.markRoutesLoaded(true)
  } catch (err: unknown) {
    logWarn('SystemMenus', '同步当前用户动态菜单失败', err)
  }
}

async function handleSubmitted() {
  await tableRef.value?.reload()
  await syncCurrentUserMenus()
}

async function handleDelete(row: MenuTreeNode) {
  try {
    await ElMessageBox.confirm(
      // 确定删除「{name} ({code})」及其所有下级菜单/按钮权限吗？
      t('system.menu.deleteConfirm', { name: row.permName, code: row.permCode }),
      // 删除菜单节点
      t('system.menu.deleteTitle'),
      {
        type: 'warning',
        // 删除
        confirmButtonText: t('common.delete'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    await systemApi.deleteMenu(row.id)
    await tableRef.value?.reload()
    await syncCurrentUserMenus()
    // 已删除，动态路由已刷新
    ElMessage.success(t('system.menu.deleteSuccess'))
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 删除失败
      showApiError(err, t('system.menu.deleteFailed'))
    }
  }
}
const { t } = useI18n()
</script>

<template>
  <!-- 菜单管理 / 动态维护系统目录、路由菜单与按钮权限树，支持多语言译文配置 -->
  <CudxPage :title="t('system.menu.title')" :subtitle="t('system.menu.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:menu:create">
        <!-- 新增菜单 -->
        <el-button type="primary" @click="formRef?.openCreate()">+ {{ t('system.menu.createTop') }}</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载菜单树失败 -->
    <CudxTable
      ref="tableRef"
      :request="systemApi.listMenuTree"
      :pagination="false"
      tree
      :error-message="t('system.menu.loadTreeFailed')"
      @loaded="(rows) => (menuTree = rows)"
    >
      <!-- 菜单/按钮名称 -->
      <el-table-column prop="permName" :label="t('system.menu.permName')" min-width="200" />
      <!-- 节点类型 -->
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
      <!-- 权限标识 -->
      <el-table-column prop="permCode" :label="t('system.menu.permCode')" min-width="180" />
      <!-- 路由路径 -->
      <el-table-column :label="t('system.menu.routePath')" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.linkType && row.linkType !== 'INTERNAL'">{{ row.linkUrl }}</span>
          <span v-else>{{ row.routePath }}</span>
        </template>
      </el-table-column>
      <!-- 页面组件 -->
      <el-table-column prop="component" :label="t('system.menu.component')" min-width="150" />
      <!-- 图标 -->
      <el-table-column prop="icon" :label="t('system.menu.icon')" width="150" />
      <!-- 排序 -->
      <el-table-column prop="sortOrder" :label="t('system.menu.sortOrder')" width="76" align="center" />
      <!-- 状态 -->
      <el-table-column :label="t('common.status')" width="84" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="250" fixed="right">
        <template #default="{ row }">
          <CudxLinkButton
            v-if="row.permType !== 'BUTTON'"
            type="success"
            perm="sys:menu:create"
            :icon="Plus"
            @click="formRef?.openCreate(row)"
          >
            <!-- 新增子项 -->
            {{ t('system.menu.createChild') }}
          </CudxLinkButton>
          <CudxLinkButton preset="edit" perm="sys:menu:edit" @click="formRef?.openEdit(row)">
            <!-- 编辑 -->
            {{ t('common.edit') }}
          </CudxLinkButton>
          <CudxLinkButton
            v-if="row.permCode !== 'menu:system' && row.permCode !== 'menu:system:menus'"
            preset="delete"
            perm="sys:menu:delete"
            @click="handleDelete(row)"
          >
            <!-- 删除 -->
            {{ t('common.delete') }}
          </CudxLinkButton>
        </template>
      </el-table-column>
    </CudxTable>

    <MenuForm ref="formRef" :menu-tree="menuTree" @submitted="handleSubmitted" />
  </CudxPage>
</template>
