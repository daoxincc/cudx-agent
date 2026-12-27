<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { PermissionItem } from '@/api/system'
import { useDict } from '@/composables/useDict'
import PermTreeBranch, { type RolePermTreeNode } from './PermTreeBranch.vue'

const props = defineProps<{
  permCodes?: string[]
  permissions: PermissionItem[]
}>()

const { t } = useI18n()
const { getTagType: getDictTagType } = useDict('sys_perm_type')

const PREVIEW_LIMIT = 3

function normalizeType(raw?: PermissionItem['permType']): RolePermTreeNode['type'] {
  if (raw === 'DIR') return 'DIR'
  if (raw === 'MENU') return 'MENU'
  return 'BUTTON'
}

const summary = computed(() => {
  const codes = props.permCodes || []
  const grantedSet = new Set(codes)
  if (grantedSet.size === 0) {
    return {
      total: 0,
      dirCount: 0,
      menuCount: 0,
      buttonCount: 0,
      preview: [] as { code: string; name: string; type: RolePermTreeNode['type'] }[],
      overflowCount: 0,
      tree: [] as RolePermTreeNode[],
      orphanButtons: [] as RolePermTreeNode[]
    }
  }

  const permMap = new Map<string, PermissionItem>()
  for (const p of props.permissions) {
    permMap.set(p.permCode, p)
  }

  // 统计与预览（优先展示菜单，其次目录，最后按钮）
  const dirs: { code: string; name: string; type: RolePermTreeNode['type'] }[] = []
  const menus: { code: string; name: string; type: RolePermTreeNode['type'] }[] = []
  const buttons: { code: string; name: string; type: RolePermTreeNode['type'] }[] = []

  // 需要纳入树的节点集合（包含已授权节点 + 其祖先容器节点以维持完整层级）
  const includedCodes = new Set<string>()
  for (const code of grantedSet) {
    const item = permMap.get(code)
    const type = normalizeType(item?.permType)
    const entry = { code, name: item?.permName || code, type }
    if (type === 'DIR') dirs.push(entry)
    else if (type === 'MENU') menus.push(entry)
    else buttons.push(entry)

    includedCodes.add(code)
    let parent = item?.parentCode
    const visited = new Set<string>([code])
    while (parent && permMap.has(parent) && !visited.has(parent)) {
      visited.add(parent)
      includedCodes.add(parent)
      parent = permMap.get(parent)?.parentCode
    }
  }

  // 构建层级树节点
  const nodeMap = new Map<string, RolePermTreeNode>()
  for (const code of includedCodes) {
    const item = permMap.get(code)
    nodeMap.set(code, {
      code,
      name: item?.permName || code,
      type: normalizeType(item?.permType),
      sortOrder: item?.sortOrder ?? 9999,
      granted: grantedSet.has(code),
      children: [],
      buttons: []
    })
  }

  const roots: RolePermTreeNode[] = []
  const orphanButtons: RolePermTreeNode[] = []

  for (const [code, node] of nodeMap.entries()) {
    const parentCode = permMap.get(code)?.parentCode
    const parentNode = parentCode ? nodeMap.get(parentCode) : undefined
    if (parentNode && parentNode.code !== code) {
      if (node.type === 'BUTTON') {
        parentNode.buttons.push(node)
      } else {
        parentNode.children.push(node)
      }
    } else if (node.type === 'BUTTON') {
      orphanButtons.push(node)
    } else {
      roots.push(node)
    }
  }

  const sortNodes = (list: RolePermTreeNode[]) => {
    list.sort((a, b) => a.sortOrder - b.sortOrder || a.code.localeCompare(b.code))
    for (const n of list) {
      if (n.children.length > 0) sortNodes(n.children)
      if (n.buttons.length > 0) {
        n.buttons.sort((a, b) => a.sortOrder - b.sortOrder || a.code.localeCompare(b.code))
      }
    }
  }
  sortNodes(roots)
  orphanButtons.sort((a, b) => a.sortOrder - b.sortOrder || a.code.localeCompare(b.code))

  const orderedPreview = [...menus, ...dirs, ...buttons]
  const preview = orderedPreview.slice(0, PREVIEW_LIMIT)

  return {
    total: grantedSet.size,
    dirCount: dirs.length,
    menuCount: menus.length,
    buttonCount: buttons.length,
    preview,
    overflowCount: Math.max(0, grantedSet.size - preview.length),
    tree: roots,
    orphanButtons
  }
})

function getTagType(type: RolePermTreeNode['type']) {
  return getDictTagType('sys_perm_type', type) || 'info'
}
</script>

<template>
  <div v-if="summary.total > 0" class="compact-tag-row">
    <el-tag
      v-for="item in summary.preview"
      :key="item.code"
      size="small"
      :type="getTagType(item.type)"
      effect="plain"
      class="compact-tag"
      :title="item.name"
    >
      {{ item.name }}
    </el-tag>
    <el-popover
      v-if="summary.overflowCount > 0 || summary.buttonCount > 0"
      placement="bottom-start"
      :width="520"
      trigger="hover"
      :show-after="120"
    >
      <template #reference>
        <span class="overflow-badge">
          <!-- 层级 -->
          {{ summary.overflowCount > 0 ? `+${summary.overflowCount}` : t('system.role.hierarchyBadge') }}
        </span>
      </template>
      <div class="perm-popover">
        <div class="perm-popover-header">
          <!-- 已授权权限层级（共 {count} 项） -->
          <span class="perm-popover-title">{{ t('system.role.grantedPermsTitle', { count: summary.total }) }}</span>
          <div class="perm-popover-stats">
            <!-- 目录 {count} -->
            <span v-if="summary.dirCount" class="stat-pill is-dir">{{ t('system.role.statDir', { count: summary.dirCount }) }}</span>
            <!-- 菜单 {count} -->
            <span v-if="summary.menuCount" class="stat-pill is-menu">{{ t('system.role.statMenu', { count: summary.menuCount }) }}</span>
            <!-- 按钮 {count} -->
            <span v-if="summary.buttonCount" class="stat-pill is-btn">{{ t('system.role.statButton', { count: summary.buttonCount }) }}</span>
          </div>
        </div>
        <el-scrollbar max-height="340px">
          <div class="perm-popover-body">
            <PermTreeBranch v-if="summary.tree.length > 0" :nodes="summary.tree" />
            <div v-if="summary.orphanButtons.length > 0" class="orphan-group">
              <!-- 其他权限 -->
              <div class="orphan-label">{{ t('system.role.otherPerms') }}</div>
              <div class="orphan-tags">
                <el-tag
                  v-for="btn in summary.orphanButtons"
                  :key="btn.code"
                  size="small"
                  type="info"
                  effect="plain"
                >
                  {{ btn.name }}
                </el-tag>
              </div>
            </div>
          </div>
        </el-scrollbar>
      </div>
    </el-popover>
  </div>
  <!-- 未配置 -->
  <span v-else class="muted-text">{{ t('system.role.unconfigured') }}</span>
</template>

<style scoped>
.compact-tag-row {
  display: flex;
  align-items: center;
  flex-wrap: nowrap;
  gap: 5px;
  min-width: 0;
}

.compact-tag {
  max-width: 108px;
  overflow: hidden;
  flex-shrink: 1;
}

.compact-tag :deep(.el-tag__content) {
  display: block;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.overflow-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 22px;
  padding: 0 7px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 500;
  color: var(--cudx-accent-text);
  background-color: var(--cudx-accent-bg);
  border: 1px solid var(--cudx-accent-border);
  cursor: pointer;
  flex-shrink: 0;
  transition: background-color 0.18s ease, border-color 0.18s ease;
}

.overflow-badge:hover {
  background-color: var(--cudx-accent-bg-hover);
  border-color: var(--el-color-primary);
}

.perm-popover-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 8px;
  margin-bottom: 10px;
  border-bottom: 1px solid var(--cudx-border-lighter);
}

.perm-popover-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.perm-popover-stats {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.stat-pill {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
}

.stat-pill.is-menu {
  color: var(--cudx-accent-text);
  background: var(--cudx-accent-bg);
}

.stat-pill.is-dir {
  color: var(--cudx-warning-text);
  background: var(--cudx-warning-bg);
}

.stat-pill.is-btn {
  color: var(--cudx-text-muted);
  background: var(--cudx-bg-muted);
}

.perm-popover-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-right: 10px;
}

.orphan-group {
  padding-top: 8px;
  border-top: 1px dashed var(--cudx-border-color);
}

.orphan-label {
  font-size: 12px;
  font-weight: 500;
  color: var(--cudx-text-muted);
  margin-bottom: 6px;
}

.orphan-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.muted-text {
  color: var(--cudx-text-placeholder);
  font-size: 12px;
}
</style>
