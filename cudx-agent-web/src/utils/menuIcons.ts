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

const MENU_ICON_MAP: Record<string, Component> = {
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

/**
 * 将后端菜单下发的图标名称解析为 Element Plus 图标组件。
 */
export function resolveMenuIcon(name?: string): Component {
  if (name && MENU_ICON_MAP[name]) {
    return MENU_ICON_MAP[name]
  }
  return MenuIcon
}
