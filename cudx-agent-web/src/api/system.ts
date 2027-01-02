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
  /** 分页查询用户列表 */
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
  /** 新增系统用户并绑定初始角色 */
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
  /** 更新指定用户的基础信息、状态或重置密码 */
  updateUser: (
    id: string,
    body: { nickname?: string; email?: string; status?: 'ACTIVE' | 'DISABLED'; newPassword?: string }
  ) =>
    request<void>(`/api/v1/system/users/${id}`, {
      method: 'PUT',
      headers: withEncryptFields('newPassword'),
      body: JSON.stringify(body)
    }),
  /** 全量替换指定用户的多组织任职绑定关系（用户-组织-角色三元关系） */
  updateUserAssignments: (id: string, assignments: UserAssignmentCommand[]) =>
    request<UserAssignmentItem[]>(`/api/v1/system/users/${id}/assignments`, {
      method: 'PUT',
      body: JSON.stringify({ assignments })
    }),
  /** 全量替换指定用户的角色绑定关系（兼容旧接口） */
  updateUserRoles: (id: string, roleCodes: string[]) =>
    request<string[]>(`/api/v1/system/users/${id}/roles`, {
      method: 'PUT',
      body: JSON.stringify({ roleCodes })
    }),
  /** 删除指定用户及其角色绑定关系 */
  deleteUser: (id: string) => request<void>(`/api/v1/system/users/${id}`, { method: 'DELETE' }),
  /** 查询选人下拉选项列表（脱敏仅返回 id/username/nickname/status，登录态即可访问） */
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
  /** 查询系统全量权限字典列表 */
  listPermissions: () => request<PermissionItem[]>('/api/v1/system/permissions'),
  /** 查询完整菜单与按钮权限树（供菜单管理页及角色授权树形勾选使用） */
  listMenuTree: () => request<MenuTreeNode[]>('/api/v1/system/menus'),
  /** 新增菜单或按钮权限节点 */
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
  /** 更新指定菜单或按钮权限节点 */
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
  /** 删除指定菜单或按钮权限节点及其所有子节点 */
  deleteMenu: (id: string) => request<void>(`/api/v1/system/menus/${id}`, { method: 'DELETE' }),

  /** 查询所有角色及其已绑定的功能权限和技能白名单 */
  listRoles: () => request<RoleItem[]>('/api/v1/roles'),
  /** 新增系统角色 */
  createRole: (body: {
    roleCode: string
    roleName: string
    description?: string
    dataScope?: DataScopeType
    customOrgIds?: string[]
  }) => request<RoleItem>('/api/v1/roles', { method: 'POST', body: JSON.stringify(body) }),
  /** 更新指定角色的数据权限范围及自定义组织集合 */
  updateRoleDataScope: (roleCode: string, dataScope: DataScopeType, customOrgIds: string[] = []) =>
    request<RoleItem>(`/api/v1/roles/${encodeURIComponent(roleCode)}/data-scope`, {
      method: 'PUT',
      body: JSON.stringify({ dataScope, customOrgIds })
    }),
  /** 全量替换指定角色的功能与菜单权限集合 */
  updateRolePermissions: (roleCode: string, permCodes: string[]) =>
    request<string[]>(`/api/v1/roles/${encodeURIComponent(roleCode)}/permissions`, {
      method: 'PUT',
      body: JSON.stringify({ permCodes })
    }),
  /** 全量替换指定角色可使用的 Agent 技能白名单 */
  updateRoleSkills: (roleCode: string, skillNames: string[]) =>
    request<string[]>(`/api/v1/roles/${encodeURIComponent(roleCode)}/skills`, {
      method: 'PUT',
      body: JSON.stringify({ skillNames })
    }),
  /** 删除指定角色及其关联的用户绑定、权限与技能授权记录 */
  deleteRole: (roleCode: string) =>
    request<void>(`/api/v1/roles/${encodeURIComponent(roleCode)}`, { method: 'DELETE' }),

  /** 查询组织机构树（支持按关键字与状态过滤并自动保留祖先路径） */
  listOrgTree: (params?: OrgQueryParams) => {
    const query = new URLSearchParams()
    if (params?.keyword && params.keyword.trim()) query.set('keyword', params.keyword.trim())
    if (params?.status) query.set('status', params.status)
    const qs = query.toString()
    return request<OrgTreeNode[]>(qs ? `/api/v1/system/orgs?${qs}` : '/api/v1/system/orgs')
  },
  /** 新增组织机构节点 */
  createOrg: (body: OrgSavePayload) =>
    request<OrgTreeNode>('/api/v1/system/orgs', { method: 'POST', body: JSON.stringify(body) }),
  /** 更新指定组织机构信息（调整上级时自动防环并级联刷新子孙路径） */
  updateOrg: (id: string, body: OrgSavePayload) =>
    request<OrgTreeNode>(`/api/v1/system/orgs/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  /** 删除指定组织机构及其全部下级子机构 */
  deleteOrg: (id: string) =>
    request<void>(`/api/v1/system/orgs/${id}`, { method: 'DELETE' })
}
