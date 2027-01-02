import { request, type PageResult } from '@/utils/http'

export interface JobInfoItem {
  id: string
  tenantId: string
  orgId?: string | null
  ownerUserId?: string | null
  jobCode: string
  jobName: string
  jobGroup: string
  executorType: 'BEAN' | 'HTTP' | string
  serviceName?: string | null
  handlerName: string
  jobParam: string
  scheduleType: 'CRON' | 'FIX_RATE' | 'ONCE' | string
  scheduleConf: string
  routeStrategy: string
  blockStrategy: string
  misfireStrategy: string
  timeoutSeconds: number
  retryCount: number
  alarmUserIds: string
  status: number
  lastTriggerTime?: string | null
  nextTriggerTime?: string | null
  remark: string
  createdBy: string
  createdAt: string
  updatedBy: string
  updatedAt: string
}

export interface JobInfoSavePayload {
  jobCode: string
  jobName: string
  jobGroup: string
  executorType: string
  serviceName?: string
  handlerName: string
  jobParam: string
  scheduleType: string
  scheduleConf: string
  routeStrategy: string
  blockStrategy: string
  misfireStrategy: string
  timeoutSeconds: number
  retryCount: number
  alarmUserIds: string
  status: number
  remark: string
}

export interface JobInfoQuery {
  keyword?: string
  jobGroup?: string
  serviceName?: string
  status?: number | ''
  pageNum?: number
  pageSize?: number
  page?: number
  size?: number
}

export interface JobHandlerMeta {
  handlerName: string
  description: string
  beanClass?: string
  methodName?: string
}

export interface ExecutorServiceItem {
  serviceName: string
  instanceCount: number
  instances: string[]
  handlers: JobHandlerMeta[]
}

export interface JobLogItem {
  id: string
  tenantId: string
  jobId: string
  jobCode: string
  jobName: string
  triggerType: string
  triggerUserId?: string | null
  traceId?: string | null
  executorAddress?: string | null
  handlerName?: string | null
  jobParam?: string | null
  shardIndex: number
  shardTotal: number
  retryAttempt: number
  triggerTime: string
  triggerStatus: string
  triggerMsg?: string | null
  handleStartTime?: string | null
  handleEndTime?: string | null
  durationMs?: number | null
  handleStatus: string
  handleMsg?: string | null
  createdAt: string
}

export interface JobLogQuery {
  jobId?: string
  jobCode?: string
  triggerType?: string
  handleStatus?: string
  pageNum?: number
  pageSize?: number
  page?: number
  size?: number
}

export const jobApi = {
  /** 分页查询定时任务列表 */
  pageJobs(params: JobInfoQuery) {
    const query = new URLSearchParams()
    if (params.keyword) query.set('keyword', params.keyword)
    if (params.jobGroup) query.set('jobGroup', params.jobGroup)
    if (params.serviceName) query.set('serviceName', params.serviceName)
    if (params.status !== '' && params.status !== undefined && params.status !== null) {
      query.set('status', String(params.status))
    }
    const page = params.pageNum ?? params.page
    const size = params.pageSize ?? params.size
    if (page) query.set('page', String(page))
    if (size) query.set('size', String(size))
    const qs = query.toString()
    return request<PageResult<JobInfoItem>>(`/api/v1/jobs${qs ? `?${qs}` : ''}`)
  },

  /** 查询单个定时任务详情 */
  getJob(id: string) {
    return request<JobInfoItem>(`/api/v1/jobs/${id}`)
  },

  /** 新增定时任务 */
  createJob(payload: JobInfoSavePayload) {
    return request<JobInfoItem>('/api/v1/jobs', {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  },

  /** 编辑定时任务 */
  updateJob(id: string, payload: JobInfoSavePayload) {
    return request<JobInfoItem>(`/api/v1/jobs/${id}`, {
      method: 'PUT',
      body: JSON.stringify(payload)
    })
  },

  /** 删除定时任务（逻辑删除） */
  deleteJob(id: string) {
    return request<void>(`/api/v1/jobs/${id}`, {
      method: 'DELETE'
    })
  },

  /** 启动定时任务 */
  startJob(id: string) {
    return request<JobInfoItem>(`/api/v1/jobs/${id}/start`, {
      method: 'POST'
    })
  },

  /** 暂停定时任务 */
  stopJob(id: string) {
    return request<JobInfoItem>(`/api/v1/jobs/${id}/stop`, {
      method: 'POST'
    })
  },

  /** 手动立即触发一次定时任务 */
  triggerJob(id: string, param?: string) {
    return request<string>(`/api/v1/jobs/${id}/trigger`, {
      method: 'POST',
      body: JSON.stringify({ param: param ?? '' })
    })
  },

  /** 预览未来若干次触发时间 */
  previewNextTimes(scheduleType: string, scheduleConf: string, count = 5) {
    const query = new URLSearchParams({
      scheduleType,
      scheduleConf,
      count: String(count)
    })
    return request<string[]>(`/api/v1/jobs/next-trigger-times?${query.toString()}`)
  },

  /** 查询在线执行器与已注册处理器清单 */
  listExecutors() {
    return request<ExecutorServiceItem[]>('/api/v1/jobs/executors')
  },

  /** 分页查询任务执行日志 */
  pageLogs(params: JobLogQuery) {
    const query = new URLSearchParams()
    if (params.jobId) query.set('jobId', params.jobId)
    if (params.jobCode) query.set('jobCode', params.jobCode)
    if (params.triggerType) query.set('triggerType', params.triggerType)
    if (params.handleStatus) query.set('handleStatus', params.handleStatus)
    const page = params.pageNum ?? params.page
    const size = params.pageSize ?? params.size
    if (page) query.set('page', String(page))
    if (size) query.set('size', String(size))
    const qs = query.toString()
    return request<PageResult<JobLogItem>>(`/api/v1/jobs/logs${qs ? `?${qs}` : ''}`)
  },

  /** 查询单条任务执行日志详情 */
  getLog(id: string) {
    return request<JobLogItem>(`/api/v1/jobs/logs/${id}`)
  },

  /** 人工终止正在运行的任务实例 */
  killLog(id: string) {
    return request<boolean>(`/api/v1/jobs/logs/${id}/kill`, {
      method: 'POST'
    })
  },

  /** 清理指定保留天数之前的历史执行日志 */
  cleanLogs(retentionDays: number) {
    return request<number>(`/api/v1/jobs/logs/clean?retentionDays=${retentionDays}`, {
      method: 'DELETE'
    })
  }
}
