<script setup lang="ts">
import { useI18n } from 'vue-i18n'

export interface RolePermTreeNode {
  code: string
  name: string
  type: 'DIR' | 'MENU' | 'BUTTON'
  sortOrder: number
  granted: boolean
  children: RolePermTreeNode[]
  buttons: RolePermTreeNode[]
}

defineOptions({ name: 'PermTreeBranch' })

defineProps<{
  nodes: RolePermTreeNode[]
  depth?: number
}>()

const { t } = useI18n()
</script>

<template>
  <div class="perm-branch" :class="{ 'is-nested': (depth || 0) > 0 }">
    <div v-for="node in nodes" :key="node.code" class="perm-node">
      <!-- 目录节点 -->
      <template v-if="node.type === 'DIR'">
        <div class="dir-header">
          <span class="dir-dot" :class="{ 'is-implicit': !node.granted }" />
          <span class="dir-name" :class="{ 'is-implicit': !node.granted }">{{ node.name }}</span>
          <!-- 上级目录 -->
          <span v-if="!node.granted" class="implicit-hint">{{ t('system.role.parentDirHint') }}</span>
        </div>
        <div v-if="node.buttons.length > 0" class="btn-row is-indented">
          <el-tag
            v-for="btn in node.buttons"
            :key="btn.code"
            size="small"
            type="info"
            effect="plain"
            class="btn-tag"
          >
            {{ btn.name }}
          </el-tag>
        </div>
        <PermTreeBranch v-if="node.children.length > 0" :nodes="node.children" :depth="(depth || 0) + 1" />
      </template>

      <!-- 菜单节点（带所属按钮横向平铺） -->
      <template v-else-if="node.type === 'MENU'">
        <div class="menu-row">
          <el-tag
            size="small"
            :type="node.granted ? 'primary' : 'info'"
            effect="plain"
            class="menu-tag"
            :class="{ 'is-implicit': !node.granted }"
          >
            {{ node.name }}
          </el-tag>
          <div v-if="node.buttons.length > 0" class="btn-row">
            <el-tag
              v-for="btn in node.buttons"
              :key="btn.code"
              size="small"
              type="info"
              effect="plain"
              class="btn-tag"
            >
              {{ btn.name }}
            </el-tag>
          </div>
          <!-- 仅访问 -->
          <span v-else-if="node.children.length === 0" class="no-btn-hint">{{ t('system.role.accessOnly') }}</span>
        </div>
        <PermTreeBranch v-if="node.children.length > 0" :nodes="node.children" :depth="(depth || 0) + 1" />
      </template>

      <!-- 兜底游离按钮 -->
      <template v-else>
        <div class="btn-row">
          <el-tag size="small" type="info" effect="plain" class="btn-tag">
            {{ node.name }}
          </el-tag>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.perm-branch {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.perm-branch.is-nested {
  margin-top: 6px;
  margin-left: 6px;
  padding-left: 12px;
  border-left: 1px dashed var(--cudx-border-strong);
  gap: 6px;
}

.perm-node {
  display: flex;
  flex-direction: column;
}

.dir-header {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  line-height: 20px;
}

.dir-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: #e6a23c;
  flex-shrink: 0;
}

.dir-dot.is-implicit {
  background-color: #cbd5e1;
}

.dir-name {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.dir-name.is-implicit {
  color: var(--cudx-text-muted);
  font-weight: 500;
}

.implicit-hint {
  font-size: 11px;
  color: var(--cudx-text-placeholder);
  background-color: var(--cudx-bg-muted);
  padding: 0 5px;
  border-radius: 3px;
}

.menu-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 4px 6px;
  border-radius: 6px;
  background-color: var(--cudx-bg-subtle);
}

.menu-tag {
  flex-shrink: 0;
  font-weight: 500;
}

.menu-tag.is-implicit {
  border-style: dashed;
  color: var(--cudx-text-muted);
}

.btn-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  min-width: 0;
}

.btn-row.is-indented {
  margin-top: 4px;
  margin-left: 14px;
}

.btn-tag {
  --el-tag-bg-color: var(--cudx-bg-surface);
  --el-tag-border-color: var(--cudx-border-color);
  --el-tag-text-color: var(--cudx-text-secondary);
}

.no-btn-hint {
  font-size: 11.5px;
  color: var(--cudx-text-placeholder);
  line-height: 24px;
}
</style>
