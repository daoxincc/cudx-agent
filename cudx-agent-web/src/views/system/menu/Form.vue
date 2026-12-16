<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { MenuLinkType, MenuTreeNode } from '../../../api/auth'
import { systemApi } from '../../../api/system'
import { showApiError } from '../../../utils/http'
import { VIEW_COMPONENT_OPTIONS } from '../../../router/viewComponentMap'
import CudxDialog from '../../../components/CudxDialog.vue'

const props = defineProps<{
  menuTree: MenuTreeNode[]
}>()

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const visible = ref(false)
const mode = ref<'create' | 'edit'>('create')
const submitting = ref(false)

const form = reactive({
  id: '',
  permCode: '',
  permName: '',
  permType: 'MENU' as 'DIR' | 'MENU' | 'BUTTON',
  parentCode: '',
  linkType: 'INTERNAL' as MenuLinkType,
  linkUrl: '',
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
  'Opportunity',
  'Setting',
  'User',
  'Key',
  'Menu',
  'Monitor',
  'Document',
  'Folder',
  'FolderOpened',
  'List',
  'Link',
  'Timer',
  'Operation'
]

const COMPONENT_OPTIONS = VIEW_COMPONENT_OPTIONS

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
  walk(props.menuTree, 0)
  return list
})

function openCreate(parent?: MenuTreeNode) {
  mode.value = 'create'
  form.id = ''
  form.permCode = ''
  form.permName = ''
  form.linkType = 'INTERNAL'
  form.linkUrl = ''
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
    form.permType = 'BUTTON'
    form.parentCode = parent.permCode
    form.routePath = ''
    form.component = ''
    form.icon = ''
    form.sortOrder = (parent.sortOrder || 10) * 10 + 1
  }
  form.visible = true
  form.status = 'ACTIVE'
  visible.value = true
}

function openEdit(row: MenuTreeNode) {
  mode.value = 'edit'
  form.id = row.id
  form.permCode = row.permCode
  form.permName = row.permName
  form.permType = row.permType
  form.parentCode = row.parentCode || ''
  form.linkType = row.linkType || 'INTERNAL'
  form.linkUrl = row.linkUrl || ''
  form.routePath = row.routePath || ''
  form.component = row.component || ''
  form.icon = row.icon || ''
  form.visible = row.visible
  form.status = row.status
  form.sortOrder = row.sortOrder
  visible.value = true
}

async function handleSubmit() {
  if (!form.permName.trim()) {
    return ElMessage.warning('请填写菜单或按钮名称')
  }
  if (mode.value === 'create' && !form.permCode.trim()) {
    return ElMessage.warning('请填写权限标识')
  }
  if (form.permType === 'MENU') {
    if (form.linkType === 'INTERNAL') {
      if (!form.routePath.trim()) {
        return ElMessage.warning('内部菜单请填写路由路径（如 /analytics）')
      }
    } else {
      const url = form.linkUrl.trim()
      if (!url) {
        return ElMessage.warning('外链菜单请填写目标地址')
      }
      if (!/^https?:\/\//i.test(url)) {
        return ElMessage.warning('外链地址必须以 http:// 或 https:// 开头')
      }
    }
  }
  const effectiveLinkType: MenuLinkType = form.permType === 'MENU' ? form.linkType : 'INTERNAL'
  const effectiveLinkUrl = form.permType === 'MENU' && form.linkType !== 'INTERNAL' ? form.linkUrl.trim() : ''
  const effectiveRoutePath =
    form.permType === 'BUTTON' || effectiveLinkType === 'EXTERNAL' ? '' : form.routePath.trim()
  const effectiveComponent =
    form.permType === 'BUTTON' || effectiveLinkType === 'EXTERNAL'
      ? ''
      : effectiveLinkType === 'IFRAME'
        ? 'IframeView'
        : form.component.trim()

  submitting.value = true
  try {
    if (mode.value === 'create') {
      await systemApi.createMenu({
        permCode: form.permCode.trim(),
        permName: form.permName.trim(),
        permType: form.permType,
        parentCode: form.parentCode,
        routePath: effectiveRoutePath,
        component: effectiveComponent,
        linkType: effectiveLinkType,
        linkUrl: effectiveLinkUrl,
        icon: form.permType === 'BUTTON' ? '' : form.icon.trim(),
        visible: form.visible,
        status: form.status,
        sortOrder: form.sortOrder
      })
      ElMessage.success('新增成功，动态路由已刷新')
    } else {
      await systemApi.updateMenu(form.id, {
        permName: form.permName.trim(),
        permType: form.permType,
        parentCode: form.parentCode,
        routePath: effectiveRoutePath,
        component: effectiveComponent,
        linkType: effectiveLinkType,
        linkUrl: effectiveLinkUrl,
        icon: form.permType === 'BUTTON' ? '' : form.icon.trim(),
        visible: form.visible,
        status: form.status,
        sortOrder: form.sortOrder
      })
      ElMessage.success('更新成功，动态路由已刷新')
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    showApiError(err, '保存失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog
    v-model="visible"
    :title="mode === 'create' ? '新增菜单 / 按钮权限' : `编辑：${form.permName}`"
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
          :disabled="mode === 'edit'"
          placeholder="如 menu:audit 或 audit:export"
        />
      </el-form-item>
      <template v-if="form.permType !== 'BUTTON'">
        <el-form-item v-if="form.permType === 'MENU'" label="打开方式" required>
          <el-radio-group v-model="form.linkType">
            <el-radio value="INTERNAL">内部页面</el-radio>
            <el-radio value="IFRAME">系统内嵌 (iframe)</el-radio>
            <el-radio value="EXTERNAL">新窗口打开</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.permType === 'MENU' && form.linkType !== 'INTERNAL'" label="外链地址" required>
          <el-input v-model="form.linkUrl" placeholder="请输入以 http:// 或 https:// 开头的完整地址" />
          <div v-if="form.linkType === 'IFRAME'" class="form-item-tip">
            将在当前系统主区域内嵌打开；若目标站点禁止 iframe 嵌入（X-Frame-Options），可切换为「新窗口打开」
          </div>
        </el-form-item>
        <el-form-item
          v-if="form.permType === 'DIR' || form.linkType !== 'EXTERNAL'"
          label="路由路径"
          :required="form.permType === 'MENU' && form.linkType === 'INTERNAL'"
        >
          <el-input
            v-model="form.routePath"
            :placeholder="form.linkType === 'IFRAME' ? '选填，留空将自动生成 /ext/xxx' : '如 /audit 或 /system/audit'"
          />
        </el-form-item>
        <el-form-item v-if="form.permType === 'DIR' || form.linkType === 'INTERNAL'" label="页面组件">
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
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">保存</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.form-item-tip {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.45;
  color: #6b7280;
}
</style>
