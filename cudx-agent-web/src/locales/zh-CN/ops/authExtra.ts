export default {
  callback: {
    missingCode: '缺少 OAuth2 授权码（code），请重新发起登录',
    authFailedDefault: 'OAuth2 回调认证失败，请重新登录',
    resultTitle: 'OAuth2 认证失败',
    backToLogin: '返回登录页',
    loadingHint: '正在完成 OAuth2 令牌交换与权限初始化...'
  },
  noOrg: {
    activatedOrg: '已为您激活组织「{name}」',
    noAvailableOrg: '暂未检测到可用组织机构，请先联系管理员给你分配组织机构',
    refreshFailed: '刷新组织状态失败',
    loggedOut: '已退出登录',
    titleNoMenus: '暂无可访问菜单',
    titleNoOrg: '请先联系管理员给你分配组织机构',
    descNoMenus: '当前激活组织「{orgName}」下暂未配置可见功能菜单，请联系系统管理员为您分配角色权限。',
    descNoOrg: '当前账号尚未关联任何有效的组织机构任职（或所属组织已被管理员撤除/停用），分配完成后可点击下方按钮重新进入工作台。',
    recheck: '重新检查',
    logout: '退出登录'
  }
} as const
