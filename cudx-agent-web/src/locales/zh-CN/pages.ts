export default {
  kb: {
    title: '知识库管理',
    subtitle: '上传企业文档自动解析切片与向量化，支持检索调试、在线预览与分享',
    evalTitle: '检索评测与归因分析',
    evalSubtitle: '管理评测数据集、运行批量检索实验并透视 Top-20 候选召回与排序归因'
  },
  model: {
    title: '模型与供应商管理',
    subtitle: '统一纳管对话、向量与精排模型供应商，支持远程清单导入、探活与单价计费'
  },
  agent: {
    appsTitle: 'Agent 应用管理',
    appsSubtitle: '编排 Agent 提示词、知识库、工具与模型参数，支持不可变版本发布',
    promptsTitle: 'Prompt 工坊',
    promptsSubtitle: '集中管理提示词模板、变量渲染与历史版本回滚',
    skillsTitle: '技能中心',
    skillsSubtitle: '浏览与调试平台已注册的智能体技能包',
    quotasTitle: 'Token 配额管理',
    quotasSubtitle: '按租户与组织配置对话和工作流 Token 预算配额与用量台账',
    chatGeneralApp: '通用助手（可切换应用）',
    chatSelectModel: '选择对话模型',
    chatMyMemory: '我的记忆',
    chatNewSession: '新建对话',
    chatPinSession: '置顶会话',
    chatUnpinSession: '取消置顶',
    chatRenameSession: '重命名',
    chatDeleteSession: '删除会话',
    chatCollapseHistory: '收起历史会话',
    chatExpandHistory: '展开历史会话',
    chatCurrentDialog: '当前对话',
    chatWorkbenchTitle: '通用自主 Agent 工作台',
    chatPinnedMark: '已置顶'
  },
  audit: {
    overviewTitle: '审计概览与治理看板',
    dataChangesTitle: '数据变更日志',
    agentTracesTitle: 'Agent 审计轨迹',
    loginLogsTitle: '登录日志'
  },
  workflow: {
    definitionsTitle: '流程设计',
    startTitle: '发起流程',
    tasksTitle: '我的待办',
    instancesTitle: '流程监控'
  },
  jobs: {
    listTitle: '定时任务管理',
    logsTitle: '定时任务执行日志'
  }
} as const
