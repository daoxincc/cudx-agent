<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import type { MenuLinkType, MenuTreeNode } from '@/api/auth'
import { systemApi } from '@/api/system'
import { showApiError } from '@/utils/http'
import { VIEW_COMPONENT_OPTIONS } from '@/router/viewComponentMap'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'
import BizI18nLabelsInput from '@/components/BizI18nLabelsInput.vue'

const props = defineProps<{
  menuTree: MenuTreeNode[]
}>()

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const { t } = useI18n()
const visible = ref(false)
const mode = ref<'create' | 'edit'>('create')
const submitting = ref(false)

const form = reactive({
  id: '',
  permCode: '',
  permName: '',
  i18nLabels: {} as Record<string, string>,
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
    // 顶级菜单（无父级）
    { label: t('system.menu.parentRoot'), value: '', permType: 'ROOT' }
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
  form.i18nLabels = {}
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
  form.i18nLabels = { ...(row.i18nLabels || {}) }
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
    // 请填写菜单或按钮名称
    return ElMessage.warning(t('system.menu.nameRequired'))
  }
  if (mode.value === 'create' && !form.permCode.trim()) {
    // 请填写权限标识
    return ElMessage.warning(t('system.menu.permCodeRequired'))
  }
  if (form.permType === 'MENU') {
    if (form.linkType === 'INTERNAL') {
      if (!form.routePath.trim()) {
        // 内部菜单请填写路由路径（如 /analytics）
        return ElMessage.warning(t('system.menu.routePathRequired'))
      }
    } else {
      const url = form.linkUrl.trim()
      if (!url) {
        // 外链菜单请填写目标地址
        return ElMessage.warning(t('system.menu.linkUrlRequired'))
      }
      if (!/^https?:\/\//i.test(url)) {
        // 外链地址必须以 http:// 或 https:// 开头
        return ElMessage.warning(t('system.menu.linkUrlInvalid'))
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
        i18nLabels: { ...form.i18nLabels },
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
      // 新增成功，动态路由已刷新
      ElMessage.success(t('system.menu.createSuccess'))
    } else {
      await systemApi.updateMenu(form.id, {
        permName: form.permName.trim(),
        i18nLabels: { ...form.i18nLabels },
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
      // 更新成功，动态路由已刷新
      ElMessage.success(t('system.menu.updateSuccess'))
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    // 保存失败
    showApiError(err, t('system.menu.saveFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <!-- 新增菜单 / 按钮权限 / 编辑：{name} -->
  <CudxDialog
    v-model="visible"
    :title="mode === 'create' ? t('system.menu.createTitle') : t('system.menu.editTitle', { name: form.permName })"
    width="520px"
  >
    <el-form :model="form" label-width="110px">
      <!-- 节点类型 -->
      <el-form-item :label="t('system.menu.permType')" required>
        <BizDictRadio v-model="form.permType" code="sys_perm_type" />
      </el-form-item>
      <!-- 上级菜单 -->
      <el-form-item :label="t('system.menu.parentMenu')">
        <el-select v-model="form.parentCode" filterable style="width: 100%">
          <el-option v-for="opt in parentOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
        </el-select>
      </el-form-item>
      <!-- 名称 -->
      <el-form-item :label="t('system.menu.name')" required>
        <!-- 如 审计日志 / 导出报表 -->
        <el-input v-model="form.permName" :placeholder="t('system.menu.namePlaceholder')" />
      </el-form-item>
      <BizI18nLabelsInput v-model="form.i18nLabels" label-width="110px" />
      <!-- 权限标识 -->
      <el-form-item :label="t('system.menu.permCode')" required>
        <!-- 如 menu:audit 或 audit:export -->
        <el-input
          v-model="form.permCode"
          :disabled="mode === 'edit'"
          :placeholder="t('system.menu.permCodePlaceholder')"
        />
      </el-form-item>
      <template v-if="form.permType !== 'BUTTON'">
        <!-- 打开方式 -->
        <el-form-item v-if="form.permType === 'MENU'" :label="t('system.menu.linkType')" required>
          <BizDictRadio v-model="form.linkType" code="sys_menu_link_type" />
        </el-form-item>
        <!-- 外链地址 -->
        <el-form-item v-if="form.permType === 'MENU' && form.linkType !== 'INTERNAL'" :label="t('system.menu.linkUrl')" required>
          <!-- 请输入以 http:// 或 https:// 开头的完整地址 -->
          <el-input v-model="form.linkUrl" :placeholder="t('system.menu.linkUrlPlaceholder')" />
          <div v-if="form.linkType === 'IFRAME'" class="form-item-tip">
            <!-- 将在当前系统主区域内嵌打开；若目标站点禁止 iframe 嵌入（X-Frame-Options），可切换为「新窗口打开」 -->
            {{ t('system.menu.iframeTip') }}
          </div>
        </el-form-item>
        <!-- 路由路径 -->
        <el-form-item
          v-if="form.permType === 'DIR' || form.linkType !== 'EXTERNAL'"
          :label="t('system.menu.routePath')"
          :required="form.permType === 'MENU' && form.linkType === 'INTERNAL'"
        >
          <!-- 选填，留空将自动生成 /ext/xxx / 如 /audit 或 /system/audit -->
          <el-input
            v-model="form.routePath"
            :placeholder="form.linkType === 'IFRAME' ? t('system.menu.routePathPlaceholderIframe') : t('system.menu.routePathPlaceholderInternal')"
          />
        </el-form-item>
        <!-- 页面组件 -->
        <el-form-item v-if="form.permType === 'DIR' || form.linkType === 'INTERNAL'" :label="t('system.menu.component')">
          <el-select v-model="form.component" filterable allow-create default-first-option style="width: 100%">
            <el-option v-for="c in COMPONENT_OPTIONS" :key="c.value" :label="c.label" :value="c.value" />
          </el-select>
        </el-form-item>
        <!-- 菜单图标 -->
        <el-form-item :label="t('system.menu.menuIcon')">
          <el-select v-model="form.icon" filterable clearable style="width: 100%">
            <el-option v-for="ic in ICON_OPTIONS" :key="ic" :label="ic" :value="ic" />
          </el-select>
        </el-form-item>
        <!-- 侧边栏显示 -->
        <el-form-item :label="t('system.menu.sidebarVisible')">
          <el-switch v-model="form.visible" />
        </el-form-item>
      </template>
      <!-- 排序值 -->
      <el-form-item :label="t('system.menu.sortOrderLabel')">
        <el-input-number v-model="form.sortOrder" :min="0" :max="9999" style="width: 160px" />
      </el-form-item>
      <!-- 状态 -->
      <el-form-item :label="t('common.status')">
        <BizDictRadio v-model="form.status" code="sys_common_status" />
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 保存 -->
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.save') }}</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.form-item-tip {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.45;
  color: var(--cudx-text-muted);
}
</style>
