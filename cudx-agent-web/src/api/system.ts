import { request } from './http'
import type { MenuTreeNode } from './auth'

export interface SystemUserItem {
  id: string
  username: string
  nickname: string
  email: string
  status: 'ACTIVE' | 'DISABLED'
  roleCodes: string[]
  createdAt: string
}

export interface PermissionItem {
  id: string
  permCode: string
  permName: string
  permType: 'DIR' | 'MENU' | 'BUTTON' | 'API'
  parentCode: string
  sortOrder: number
}

export interface RoleItem {
  id: string
  roleCode: string
  roleName: string
  description: string
  isAdmin: boolean
  permCodes: string[]
  skillNames: string[]
}

export const systemApi = {
  listUsers: () => request<SystemUserItem[]>('/api/v1/system/users'),
  createUser: (body: {
    username: string
    password: string
    nickname: string
    email?: string
    roleCodes: string[]
  }) => request<SystemUserItem>('/api/v1/system/users', { method: 'POST', body: JSON.stringify(body) }),
  updateUser: (
    id: string,
    body: { nickname?: string; email?: string; status?: 'ACTIVE' | 'DISABLED'; newPassword?: string }
  ) => request<void>(`/api/v1/system/users/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  updateUserRoles: (id: string, roleCodes: string[]) =>
    request<string[]>(`/api/v1/system/users/${id}/roles`, {
      method: 'PUT',
      body: JSON.stringify({ roleCodes })
    }),
  deleteUser: (id: string) => request<void>(`/api/v1/system/users/${id}`, { method: 'DELETE' }),
  listPermissions: () => request<PermissionItem[]>('/api/v1/system/permissions'),
  listMenuTree: () => request<MenuTreeNode[]>('/api/v1/system/menus'),
  createMenu: (body: {
    permCode: string
    permName: string
    permType: 'DIR' | 'MENU' | 'BUTTON'
    parentCode?: string
    routePath?: string
    component?: string
    icon?: string
    visible?: boolean
    status?: 'ACTIVE' | 'DISABLED'
    sortOrder?: number
  }) => request<MenuTreeNode>('/api/v1/system/menus', { method: 'POST', body: JSON.stringify(body) }),
  updateMenu: (
    id: string,
    body: {
      permName: string
      permType: 'DIR' | 'MENU' | 'BUTTON'
      parentCode?: string
      routePath?: string
      component?: string
      icon?: string
      visible?: boolean
      status?: 'ACTIVE' | 'DISABLED'
      sortOrder?: number
    }
  ) => request<MenuTreeNode>(`/api/v1/system/menus/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteMenu: (id: string) => request<void>(`/api/v1/system/menus/${id}`, { method: 'DELETE' }),

  listRoles: () => request<RoleItem[]>('/api/v1/roles'),
  createRole: (body: { roleCode: string; roleName: string; description?: string }) =>
    request<RoleItem>('/api/v1/roles', { method: 'POST', body: JSON.stringify(body) }),
  updateRolePermissions: (roleCode: string, permCodes: string[]) =>
    request<string[]>(`/api/v1/roles/${encodeURIComponent(roleCode)}/permissions`, {
      method: 'PUT',
      body: JSON.stringify({ permCodes })
    }),
  updateRoleSkills: (roleCode: string, skillNames: string[]) =>
    request<string[]>(`/api/v1/roles/${encodeURIComponent(roleCode)}/skills`, {
      method: 'PUT',
      body: JSON.stringify({ skillNames })
    }),
  deleteRole: (roleCode: string) =>
    request<void>(`/api/v1/roles/${encodeURIComponent(roleCode)}`, { method: 'DELETE' })
}
