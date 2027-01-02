export default {
  title: '自主 Agent 工作台',
  subtitle: '请使用系统账号登录，系统将按角色权限自动隔离技能与功能范围',
  username: '用户名',
  usernamePlaceholder: '请输入用户名（如 admin / dev / guest）',
  password: '密码',
  passwordPlaceholder: '请输入密码',
  loginBtn: '登录',
  credentialsRequired: '请输入用户名和密码',
  welcomeBack: '欢迎回来，{name}',
  loginFailed: '登录失败，请检查账号或密码',
  demoTitle: '初始演示账号（点击快速填充）',
  roleAdmin: '管理员',
  roleDev: '研发',
  roleGuest: '访客',
  captcha: {
    dialogTitle: '安全验证',
    subtitle: '请拖动下方滑块完成拼图验证',
    refresh: '换一张',
    loading: '正在加载安全验证...',
    loadFailed: '获取安全验证失败，请点击重试',
    retry: '重新加载',
    dragHint: '向右拖动滑块完成拼图',
    verifying: '正在校验...',
    verifiedSuccess: '验证通过',
    verifyFailed: '验证未通过，请重试'
  }
} as const
