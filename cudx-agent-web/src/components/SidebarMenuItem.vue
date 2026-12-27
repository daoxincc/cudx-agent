<script setup lang="ts">
import type { MenuTreeNode } from '@/api/client'
import { resolveMenuIcon } from '@/utils/menuIcons'

defineOptions({ name: 'SidebarMenuItem' })

defineProps<{
  item: MenuTreeNode
}>()
</script>

<template>
  <el-sub-menu
    v-if="item.permType === 'DIR' || (item.children && item.children.length > 0)"
    :index="item.routePath || item.permCode"
  >
    <template #title>
      <el-icon><component :is="resolveMenuIcon(item.icon)" /></el-icon>
      <span>{{ item.permName }}</span>
    </template>
    <SidebarMenuItem v-for="child in item.children" :key="child.id" :item="child" />
  </el-sub-menu>

  <el-menu-item
    v-else-if="item.permType === 'MENU'"
    :index="item.linkType === 'EXTERNAL' ? `external:${item.permCode}` : item.routePath || `/ext/${item.permCode.replace(/[^a-zA-Z0-9_-]/g, '-')}`"
  >
    <el-icon><component :is="resolveMenuIcon(item.icon || (item.linkType && item.linkType !== 'INTERNAL' ? 'Link' : undefined))" /></el-icon>
    <template #title>{{ item.permName }}</template>
  </el-menu-item>
</template>
