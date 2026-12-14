import { request } from './http'

export interface MenuTreeNode {
  id: string
  permCode: string
  permName: string
  permType: 'DIR' | 'MENU' | 'BUTTON'
  parentCode: string
  routePath: string
  component: string
  icon: string
  visible: boolean
  status: 'ACTIVE' | 'DISABLED'
  sortOrder: number
  buttons: string[]
  children: MenuTreeNode[]
}

export interface UserProfile {
  id: string
  username: string
  nickname: string
  email: string
  status: string
  isAdmin: boolean
  roles: string[]
  permissions: string[]
  allowedSkills: string[]
  menus: MenuTreeNode[]
}

export interface LoginResult {
  accessToken: string
  expiresIn: number
  user: UserProfile
}

export const authApi = {
  login: (username: string, password: string) =>
    request<LoginResult>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
      silent: true,
      skipAuthRedirect: true
    }),
  getCurrentUser: () => request<UserProfile>('/api/v1/auth/me'),
  changePassword: (oldPassword: string, newPassword: string) =>
    request<void>('/api/v1/auth/password', {
      method: 'POST',
      body: JSON.stringify({ oldPassword, newPassword })
    })
}
