import { request, withEncryptFields } from '@/utils/http'

export type MenuLinkType = 'INTERNAL' | 'IFRAME' | 'EXTERNAL'

export interface MenuTreeNode {
  id: string
  permCode: string
  permName: string
  i18nLabels?: Record<string, string>
  permType: 'DIR' | 'MENU' | 'BUTTON'
  parentCode: string
  routePath: string
  component: string
  linkType?: MenuLinkType
  linkUrl?: string
  icon: string
  visible: boolean
  status: 'ACTIVE' | 'DISABLED'
  sortOrder: number
  buttons: string[]
  children: MenuTreeNode[]
}

export interface OrgIdentitySummary {
  orgId: string
  orgCode: string
  orgName: string
  positionTitle: string
  primary: boolean
  roles: string[]
}

export interface UserProfile {
  id: string
  username: string
  nickname: string
  email: string
  status: string
  isAdmin: boolean
  activeOrgId: string
  activeOrgCode: string
  activeOrgName: string
  dataScope: string
  allowedOrgIds: string[]
  availableOrgs: OrgIdentitySummary[]
  roles: string[]
  permissions: string[]
  allowedSkills: string[]
  menus: MenuTreeNode[]
}

export interface LoginResult {
  accessToken: string
  refreshToken?: string
  tokenType?: string
  expiresIn: number
  user: UserProfile
}

export interface OAuth2StandardTokenResponse {
  access_token: string
  refresh_token?: string
  token_type: string
  expires_in: number
  scope?: string
  id_token?: string
}

export const authApi = {
  /** 校验账号密码并签发标准 RS256 OAuth2 双令牌与用户画像 */
  login: (username: string, password: string) =>
    request<LoginResult>('/api/v1/auth/login', {
      method: 'POST',
      headers: withEncryptFields('password'),
      body: JSON.stringify({ username, password }),
      silent: true,
      skipAuthRedirect: true
    }),
  /** 主动退出登录并立即撤销当前活跃会话与刷新令牌 */
  logout: (refreshToken?: string | null) =>
    request<void>('/api/v1/auth/logout', {
      method: 'POST',
      body: JSON.stringify({ refreshToken: refreshToken || undefined }),
      silent: true,
      skipAuthRedirect: true
    }),
  /** 获取当前登录用户信息（基于当前激活组织的最新角色、功能权限、技能与动态菜单树） */
  getCurrentUser: () => request<UserProfile>('/api/v1/auth/me'),
  /** 切换当前登录用户的激活组织身份，撤销旧会话并换签新 RS256 双令牌与目标组织完整画像 */
  switchOrg: (targetOrgId: string, refreshToken?: string | null) =>
    request<LoginResult>('/api/v1/auth/switch-org', {
      method: 'POST',
      body: JSON.stringify({ targetOrgId, refreshToken: refreshToken || undefined })
    }),
  /** 修改当前登录用户的密码 */
  changePassword: (oldPassword: string, newPassword: string) =>
    request<void>('/api/v1/auth/password', {
      method: 'POST',
      headers: withEncryptFields(['oldPassword', 'newPassword']),
      body: JSON.stringify({ oldPassword, newPassword })
    }),
  /** 标准 OAuth2 Authorization Code + PKCE 换取令牌 */
  exchangeAuthorizationCode: async (code: string, codeVerifier: string, redirectUri: string) => {
    const body = new URLSearchParams({
      grant_type: 'authorization_code',
      client_id: 'cudx-web',
      code,
      redirect_uri: redirectUri,
      code_verifier: codeVerifier
    })
    const res = await fetch('/oauth2/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: body.toString()
    })
    if (!res.ok) {
      throw new Error(`OAuth2 授权码换取令牌失败 (HTTP ${res.status})`)
    }
    return (await res.json()) as OAuth2StandardTokenResponse
  }
}
