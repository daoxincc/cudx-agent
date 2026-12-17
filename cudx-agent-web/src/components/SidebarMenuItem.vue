<script setup lang="ts">
import {
  Aim,
  ChatDotRound,
  Collection,
  Connection,
  Cpu,
  DataAnalysis,
  DataBoard,
  Document,
  DocumentChecked,
  Finished,
  Folder,
  FolderOpened,
  Key,
  Link,
  List,
  MagicStick,
  Menu as MenuIcon,
  Monitor,
  OfficeBuilding,
  Operation,
  Opportunity,
  Promotion,
  Setting,
  Share,
  Tickets,
  Timer,
  User
} from '@element-plus/icons-vue'
import type { Component } from 'vue'
import type { MenuTreeNode } from '../api/client'

defineOptions({ name: 'SidebarMenuItem' })

defineProps<{
  item: MenuTreeNode
}>()

const ICON_MAP: Record<string, Component> = {
  Aim,
  ChatDotRound,
  Collection,
  Connection,
  Cpu,
  DataAnalysis,
  DataBoard,
  Document,
  DocumentChecked,
  Finished,
  Folder,
  FolderOpened,
  Key,
  Link,
  List,
  MagicStick,
  Menu: MenuIcon,
  Monitor,
  OfficeBuilding,
  Operation,
  Opportunity,
  Promotion,
  Setting,
  Share,
  Tickets,
  Timer,
  User
}

function resolveIcon(name?: string): Component {
  if (name && ICON_MAP[name]) {
    return ICON_MAP[name]
  }
  return MenuIcon
}
</script>

<template>
  <el-sub-menu
    v-if="item.permType === 'DIR' || (item.children && item.children.length > 0)"
    :index="item.routePath || item.permCode"
  >
    <template #title>
      <el-icon><component :is="resolveIcon(item.icon)" /></el-icon>
      <span>{{ item.permName }}</span>
    </template>
    <SidebarMenuItem v-for="child in item.children" :key="child.id" :item="child" />
  </el-sub-menu>

  <el-menu-item
    v-else-if="item.permType === 'MENU'"
    :index="item.linkType === 'EXTERNAL' ? `external:${item.permCode}` : item.routePath || `/ext/${item.permCode.replace(/[^a-zA-Z0-9_-]/g, '-')}`"
  >
    <el-icon><component :is="resolveIcon(item.icon || (item.linkType && item.linkType !== 'INTERNAL' ? 'Link' : undefined))" /></el-icon>
    <template #title>{{ item.permName }}</template>
  </el-menu-item>
</template>
