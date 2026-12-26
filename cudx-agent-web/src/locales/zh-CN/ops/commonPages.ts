export default {
  dynamic: {
    defaultTitle: '动态路由页面',
    subtitlePrefix: '该页面由后端菜单配置动态生成路由：',
    componentKeyLabel: '组件标识：',
    authorizedButtonsTitle: '当前菜单已授权按钮权限（由 AuthPermission 组件控制）：'
  },
  iframe: {
    defaultTitle: '外部集成页面',
    openExternal: '新窗口打开',
    loadingText: '正在加载外部页面...',
    emptyDesc: '外链地址无效或未配置，请在菜单管理中填写以 http:// 或 https:// 开头的目标地址'
  }
} as const
