export default {
  kb: {
    title: 'Knowledge Bases',
    subtitle: 'Upload documents for parsing, chunking and hybrid RAG with online preview and sharing',
    evalTitle: 'RAG Evaluation & Attribution',
    evalSubtitle: 'Manage eval datasets, run retrieval benchmarks and inspect Top-20 error attribution'
  },
  model: {
    title: 'Models & Providers',
    subtitle: 'Manage Chat, Embedding and Rerank providers with remote import, health checks and pricing'
  },
  agent: {
    appsTitle: 'Agent Applications',
    appsSubtitle: 'Compose prompts, knowledge bases, tools and parameters with immutable version publishing',
    promptsTitle: 'Prompt Studio',
    promptsSubtitle: 'Manage prompt templates, variable rendering and version rollbacks',
    skillsTitle: 'Skill Center',
    skillsSubtitle: 'Browse and inspect registered platform agent skill packages',
    quotasTitle: 'Token Quotas',
    quotasSubtitle: 'Configure tenant/org token quotas and monitor usage ledgers'
  },
  audit: {
    overviewTitle: 'Audit Overview & Governance',
    dataChangesTitle: 'Data Change Logs',
    agentTracesTitle: 'Agent Audit Logs',
    loginLogsTitle: 'Login Logs'
  },
  workflow: {
    definitionsTitle: 'Process Designer',
    startTitle: 'Start Process',
    tasksTitle: 'My Tasks',
    instancesTitle: 'Process Monitor'
  },
  jobs: {
    listTitle: 'Scheduled Jobs',
    logsTitle: 'Job Execution Logs'
  }
} as const
