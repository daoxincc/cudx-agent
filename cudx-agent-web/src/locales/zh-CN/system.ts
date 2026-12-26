export default {
  i18nSectionTitle: '多语言译文配置（可选）',
  i18nSectionHint: '留空时将自动回退至默认名称；切换界面语言后实时生效',
  i18nPlaceholder: '请输入 {lang} 展示名称',
  menu: {
    title: '菜单管理',
    subtitle: '动态维护系统目录、路由菜单与按钮权限树，支持多语言译文配置',
    createTop: '新增菜单',
    createChild: '新增子项',
    permName: '菜单/按钮名称',
    permCode: '权限标识',
    permType: '节点类型',
    routePath: '路由路径',
    component: '页面组件',
    visible: '侧栏可见',
    sortOrder: '排序'
  },
  dict: {
    title: '数据字典管理',
    subtitle: '统一维护平台业务枚举字典与多语言展示标签',
    refreshCache: '刷新缓存',
    createType: '新增字典',
    createItem: '新增字典项',
    itemLabel: '字典标签',
    itemValue: '字典键值'
  },
  user: {
    title: '用户管理',
    subtitle: '管理系统账号、多组织任职身份与角色授权',
    create: '新增用户'
  },
  role: {
    title: '角色授权',
    subtitle: '配置角色数据权限范围、菜单按钮权限及可用技能白名单',
    create: '新增角色'
  },
  org: {
    title: '组织机构',
    subtitle: '维护多级组织架构树与部门负责人',
    create: '新增机构'
  },
  file: {
    title: '文件管理',
    subtitle: '统一管理平台上传文档与多媒体文件，支持在线预览与短期分享',
    upload: '上传文件'
  },
  integration: {
    title: '外部接口管理',
    subtitle: '纳管企业外部 REST / SOAP 业务系统接口，一键转为 Agent 工具或工作流节点',
    logsTitle: '接口调用日志'
  }
} as const
