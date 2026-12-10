<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, type MenuTreeNode } from '../api/client'

const emit = defineEmits<{
  (e: 'menus-changed'): void
}>()

const loading = ref(false)
const menuTree = ref<MenuTreeNode[]>([])

const dialogVisible = ref(false)
const dialogMode = ref<'create' | 'edit'>('create')
const submitting = ref(false)

const form = reactive({
  id: '',
  permCode: '',
  permName: '',
  permType: 'MENU' as 'DIR' | 'MENU' | 'BUTTON',
  parentCode: '',
  routePath: '',
  component: '',
  icon: 'Menu',
  visible: true,
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED',
  sortOrder: 10
})

const ICON_OPTIONS = [
  'ChatDotRound',
  'Collection',
  'MagicStick',
  'Cpu',
  'Setting',
  'User',
  'Key',
  'Menu',
  'Monitor',
  'Document',
  'Folder',
  'List'
]

const COMPONENT_OPTIONS = [
  { label: 'Layout（目录容器）', value: 'Layout' },
  { label: 'ChatView（对话工作台）', value: 'ChatView' },
  { label: 'KbView（知识库管理）', value: 'KbView' },
  { label: 'SkillsView（技能中心）', value: 'SkillsView' },
  { label: 'ModelsView（模型管理）', value: 'ModelsView' },
  { label: 'SystemUsersView（用户管理）', value: 'SystemUsersView' },
  { label: 'SystemRolesView（角色授权）', value: 'SystemRolesView' },
  { label: 'SystemMenusView（菜单管理）', value: 'SystemMenusView' },
  { label: 'CustomDynamicView（动态扩展页）', value: 'CustomDynamicView' }
]

const parentOptions = computed(() => {
  const list: Array<{ label: string; value: string; permType: string }> = [
    { label: '顶级菜单（无父级）', value: '', permType: 'ROOT' }
  ]
  function walk(nodes: MenuTreeNode[], depth: number) {
    for (const n of nodes) {
      if (n.permType !== 'BUTTON') {
        const prefix = depth > 0 ? '└─ '.repeat(depth) : ''
        list.push({
          label: `${prefix}${n.permName} (${n.permCode})`,
          value: n.permCode,
          permType: n.permType
        })
      }
      if (n.children && n.children.length > 0) {
        walk(n.children, depth + 1)
      }
    }
  }
  walk(menuTree.value, 0)
  return list
})

async function loadMenus() {
  loading.value = true
  try {
    menuTree.value = await api.listMenuTree()
  } catch (err: any) {
    ElMessage.error(`加载菜单树失败: ${err.message}`)
  } finally {
    loading.value = false
  }
}

function openCreate(parent?: MenuTreeNode) {
  dialogMode.value = 'create'
  form.id = ''
  form.permCode = ''
  form.permName = ''
  if (!parent) {
    form.permType = 'MENU'
    form.parentCode = ''
    form.routePath = ''
    form.component = 'CustomDynamicView'
    form.icon = 'Monitor'
    form.sortOrder = 60
  } else if (parent.permType === 'DIR') {
    form.permType = 'MENU'
    form.parentCode = parent.permCode
    form.routePath = `${parent.routePath || ''}/`
    form.component = 'CustomDynamicView'
    form.icon = 'Document'
    form.sortOrder = (parent.sortOrder || 10) + 1
  } else {
    // 在 MENU 下新增子项，默认新增按钮权限
    form.permType = 'BUTTON'
    form.parentCode = parent.permCode
    form.routePath = ''
    form.component = ''
    form.icon = ''
    form.sortOrder = (parent.sortOrder || 10) * 10 + 1
  }
  form.visible = true
  form.status = 'ACTIVE'
  dialogVisible.value = true
}

function openEdit(row: MenuTreeNode) {
  dialogMode.value = 'edit'
  form.id = row.id
  form.permCode = row.permCode
  form.permName = row.permName
  form.permType = row.permType
  form.parentCode = row.parentCode || ''
  form.routePath = row.routePath || ''
  form.component = row.component || ''
  form.icon = row.icon || ''
  form.visible = row.visible
  form.status = row.status
  form.sortOrder = row.sortOrder
  dialogVisible.value = true
}

async function handleSubmit() {
  if (!form.permName.trim()) {
    return ElMessage.warning('请填写菜单或按钮名称')
  }
  if (dialogMode.value === 'create' && !form.permCode.trim()) {
    return ElMessage.warning('请填写权限标识')
  }
  if (form.permType === 'MENU' && !form.routePath.trim()) {
    return ElMessage.warning('菜单类型请填写路由路径（如 /analytics）')
  }
  submitting.value = true
  try {
    if (dialogMode.value === 'create') {
      await api.createMenu({
        permCode: form.permCode.trim(),
        permName: form.permName.trim(),
        permType: form.permType,
        parentCode: form.parentCode,
        routePath: form.permType === 'BUTTON' ? '' : form.routePath.trim(),
        component: form.permType === 'BUTTON' ? '' : form.component.trim(),
        icon: form.permType === 'BUTTON' ? '' : form.icon.trim(),
        visible: form.visible,
        status: form.status,
        sortOrder: form.sortOrder
      })
      ElMessage.success('新增成功，动态路由已刷新')
    } else {
      await api.updateMenu(form.id, {
        permName: form.permName.trim(),
        permType: form.permType,
        parentCode: form.parentCode,
        routePath: form.permType === 'BUTTON' ? '' : form.routePath.trim(),
        component: form.permType === 'BUTTON' ? '' : form.component.trim(),
        icon: form.permType === 'BUTTON' ? '' : form.icon.trim(),
        visible: form.visible,
        status: form.status,
        sortOrder: form.sortOrder
      })
      ElMessage.success('更新成功，动态路由已刷新')
    }
    dialogVisible.value = false
    await loadMenus()
    emit('menus-changed')
  } catch (err: any) {
    ElMessage.error(`保存失败: ${err.message}`)
  } finally {
    submitting.value = false
  }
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
    await api.deleteMenu(row.id)
    await loadMenus()
    emit('menus-changed')
    ElMessage.success('已删除，动态路由已刷新')
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      ElMessage.error(`删除失败: ${err.message || err}`)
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

onMounted(loadMenus)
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
          <el-button type="primary" @click="openCreate()">+ 新增菜单</el-button>
        </AuthPermission>
        <el-button :loading="loading" @click="loadMenus">刷新</el-button>
      </div>
    </div>

    <el-table
      :data="menuTree"
      row-key="id"
      :tree-props="{ children: 'children' }"
      default-expand-all
      border
      style="width: 100%"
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
            <el-button size="small" type="success" text @click="openCreate(row)">
              {{ row.permType === 'DIR' ? '新增子菜单' : '新增按钮' }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="sys:menu:edit">
            <el-button size="small" type="primary" text @click="openEdit(row)">编辑</el-button>
          </AuthPermission>
          <AuthPermission
            v-if="row.permCode !== 'menu:system' && row.permCode !== 'menu:system:menus'"
            perm="sys:menu:delete"
          >
            <el-button size="small" type="danger" text @click="handleDelete(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="dialogVisible"
      :title="dialogMode === 'create' ? '新增菜单 / 按钮权限' : `编辑：${form.permName}`"
      width="520px"
    >
      <el-form :model="form" label-width="96px">
        <el-form-item label="节点类型" required>
          <el-radio-group v-model="form.permType">
            <el-radio value="DIR">目录 (DIR)</el-radio>
            <el-radio value="MENU">菜单 (MENU)</el-radio>
            <el-radio value="BUTTON">按钮权限 (BUTTON)</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="上级菜单">
          <el-select v-model="form.parentCode" filterable style="width: 100%">
            <el-option v-for="opt in parentOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="form.permName" placeholder="如 审计日志 / 导出报表" />
        </el-form-item>
        <el-form-item label="权限标识" required>
          <el-input
            v-model="form.permCode"
            :disabled="dialogMode === 'edit'"
            placeholder="如 menu:audit 或 audit:export"
          />
        </el-form-item>
        <template v-if="form.permType !== 'BUTTON'">
          <el-form-item label="路由路径" :required="form.permType === 'MENU'">
            <el-input v-model="form.routePath" placeholder="如 /audit 或 /system/audit" />
          </el-form-item>
          <el-form-item label="页面组件">
            <el-select v-model="form.component" filterable allow-create default-first-option style="width: 100%">
              <el-option v-for="c in COMPONENT_OPTIONS" :key="c.value" :label="c.label" :value="c.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="菜单图标">
            <el-select v-model="form.icon" filterable clearable style="width: 100%">
              <el-option v-for="ic in ICON_OPTIONS" :key="ic" :label="ic" :value="ic" />
            </el-select>
          </el-form-item>
          <el-form-item label="侧边栏显示">
            <el-switch v-model="form.visible" />
          </el-form-item>
        </template>
        <el-form-item label="排序值">
          <el-input-number v-model="form.sortOrder" :min="0" :max="9999" style="width: 160px" />
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="form.status">
            <el-radio value="ACTIVE">启用</el-radio>
            <el-radio value="DISABLED">停用</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="handleSubmit">保存</el-button>
      </template>
    </el-dialog>
  </main>
</template>

<style scoped>
.menu-main {
  flex: 1;
  min-height: 0;
  max-height: calc(100% - 32px);
  margin: 16px;
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  overflow-y: auto;
  overflow-x: hidden;
  background: #ffffff;
  border-radius: 4px;
  box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06);
}

.menu-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 18px;
  flex-shrink: 0;
}

.menu-subtitle {
  font-size: 13px;
  color: #64748b;
  margin-top: 4px;
}

.menu-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>
