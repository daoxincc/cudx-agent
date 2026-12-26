import { request, withEncryptFields, type PageResult } from '@/utils/http'
import type { MenuLinkType, MenuTreeNode } from './auth'

export type DataScopeType = 'ALL' | 'ORG_AND_CHILD' | 'CUSTOM' | 'ORG' | 'SELF'

export interface UserQueryParams {
  keyword?: string
  status?: 'ACTIVE' | 'DISABLED' | ''
  roleCode?: string
  orgId?: string
  pageNum?: number
  pageSize?: number
}

export interface UserAssignmentItem {
  id: string
  orgId: string
  orgCode: string
  orgName: string
  roleCode: string
  roleName: string
  positionTitle: string
  primary: boolean
  status: 'ACTIVE' | 'DISABLED'
}

export interface UserAssignmentCommand {
  orgId: string
  roleCode: string
  positionTitle?: string
  primary: boolean
}

export interface SystemUserItem {
  id: string
  username: string
  nickname: string
  email: string
  status: 'ACTIVE' | 'DISABLED'
  roleCodes: string[]
  assignments: UserAssignmentItem[]
  createdAt: string
}

export interface UserOptionItem {
  id: string
  username: string
  nickname: string
  status: 'ACTIVE' | 'DISABLED'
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
  dataScope: DataScopeType
  customOrgIds: string[]
  permCodes: string[]
  skillNames: string[]
}

export interface OrgQueryParams {
  keyword?: string
  status?: 'ACTIVE' | 'DISABLED' | ''
}

export interface OrgTreeNode {
  id: string
  orgCode: string
  orgName: string
  parentId: string | null
  parentIds: string
  ancestorNames: string
  leaderId: string | null
  leaderName: string
  phone: string
  email: string
  sortOrder: number
  status: 'ACTIVE' | 'DISABLED'
  remark: string
  createdAt: string
  children: OrgTreeNode[]
}

export interface OrgSavePayload {
  orgCode?: string
  orgName: string
  parentId?: string | null
  leaderId?: string | null
  phone?: string
  email?: string
  sortOrder?: number
  status?: 'ACTIVE' | 'DISABLED'
  remark?: string
}

export const systemApi = {
  listUsers: (params?: UserQueryParams) => {
    const query = new URLSearchParams()
    if (params?.keyword && params.keyword.trim()) query.set('keyword', params.keyword.trim())
    if (params?.status) query.set('status', params.status)
    if (params?.roleCode) query.set('roleCode', params.roleCode)
    if (params?.orgId) query.set('orgId', params.orgId)
    query.set('pageNum', String(params?.pageNum ?? 1))
    query.set('pageSize', String(params?.pageSize ?? 10))
    return request<PageResult<SystemUserItem>>(`/api/v1/system/users?${query.toString()}`)
  },
  createUser: (body: {
    username: string
    password: string
    nickname: string
    email?: string
    roleCodes?: string[]
    assignments?: UserAssignmentCommand[]
  }) =>
    request<SystemUserItem>('/api/v1/system/users', {
      method: 'POST',
      headers: withEncryptFields('password'),
      body: JSON.stringify(body)
    }),
  updateUser: (
    id: string,
    body: { nickname?: string; email?: string; status?: 'ACTIVE' | 'DISABLED'; newPassword?: string }
  ) =>
    request<void>(`/api/v1/system/users/${id}`, {
      method: 'PUT',
      headers: withEncryptFields('newPassword'),
      body: JSON.stringify(body)
    }),
  updateUserAssignments: (id: string, assignments: UserAssignmentCommand[]) =>
    request<UserAssignmentItem[]>(`/api/v1/system/users/${id}/assignments`, {
      method: 'PUT',
      body: JSON.stringify({ assignments })
    }),
  updateUserRoles: (id: string, roleCodes: string[]) =>
    request<string[]>(`/api/v1/system/users/${id}/roles`, {
      method: 'PUT',
      body: JSON.stringify({ roleCodes })
    }),
  deleteUser: (id: string) => request<void>(`/api/v1/system/users/${id}`, { method: 'DELETE' }),
  listUserOptions: (params?: {
    keyword?: string
    ids?: string[]
    status?: 'ACTIVE' | 'DISABLED' | ''
    limit?: number
  }) => {
    const query = new URLSearchParams()
    if (params?.keyword && params.keyword.trim()) query.set('keyword', params.keyword.trim())
    if (params?.ids && params.ids.length > 0) {
      for (const id of params.ids) {
        if (id) query.append('ids', id)
      }
    }
    if (params?.status !== undefined) query.set('status', params.status)
    if (params?.limit) query.set('limit', String(params.limit))
    const qs = query.toString()
    return request<UserOptionItem[]>(qs ? `/api/v1/system/users/options?${qs}` : '/api/v1/system/users/options')
  },
  listPermissions: () => request<PermissionItem[]>('/api/v1/system/permissions'),
  listMenuTree: () => request<MenuTreeNode[]>('/api/v1/system/menus'),
  createMenu: (body: {
    permCode: string
    permName: string
    i18nLabels?: Record<string, string>
    permType: 'DIR' | 'MENU' | 'BUTTON'
    parentCode?: string
    routePath?: string
    component?: string
    linkType?: MenuLinkType
    linkUrl?: string
    icon?: string
    visible?: boolean
    status?: 'ACTIVE' | 'DISABLED'
    sortOrder?: number
  }) => request<MenuTreeNode>('/api/v1/system/menus', { method: 'POST', body: JSON.stringify(body) }),
  updateMenu: (
    id: string,
    body: {
      permName: string
      i18nLabels?: Record<string, string>
      permType: 'DIR' | 'MENU' | 'BUTTON'
      parentCode?: string
      routePath?: string
      component?: string
      linkType?: MenuLinkType
      linkUrl?: string
      icon?: string
      visible?: boolean
      status?: 'ACTIVE' | 'DISABLED'
      sortOrder?: number
    }
  ) => request<MenuTreeNode>(`/api/v1/system/menus/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteMenu: (id: string) => request<void>(`/api/v1/system/menus/${id}`, { method: 'DELETE' }),

  listRoles: () => request<RoleItem[]>('/api/v1/roles'),
  createRole: (body: {
    roleCode: string
    roleName: string
    description?: string
    dataScope?: DataScopeType
    customOrgIds?: string[]
  }) => request<RoleItem>('/api/v1/roles', { method: 'POST', body: JSON.stringify(body) }),
  updateRoleDataScope: (roleCode: string, dataScope: DataScopeType, customOrgIds: string[] = []) =>
    request<RoleItem>(`/api/v1/roles/${encodeURIComponent(roleCode)}/data-scope`, {
      method: 'PUT',
      body: JSON.stringify({ dataScope, customOrgIds })
    }),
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
    request<void>(`/api/v1/roles/${encodeURIComponent(roleCode)}`, { method: 'DELETE' }),

  listOrgTree: (params?: OrgQueryParams) => {
    const query = new URLSearchParams()
    if (params?.keyword && params.keyword.trim()) query.set('keyword', params.keyword.trim())
    if (params?.status) query.set('status', params.status)
    const qs = query.toString()
    return request<OrgTreeNode[]>(qs ? `/api/v1/system/orgs?${qs}` : '/api/v1/system/orgs')
  },
  createOrg: (body: OrgSavePayload) =>
    request<OrgTreeNode>('/api/v1/system/orgs', { method: 'POST', body: JSON.stringify(body) }),
  updateOrg: (id: string, body: OrgSavePayload) =>
    request<OrgTreeNode>(`/api/v1/system/orgs/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteOrg: (id: string) =>
    request<void>(`/api/v1/system/orgs/${id}`, { method: 'DELETE' })
}
