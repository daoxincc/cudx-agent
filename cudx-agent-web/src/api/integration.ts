import { request, type PageResult } from '@/utils/http'

export type IntegrationProtocol = 'REST' | 'SOAP_1_1' | 'SOAP_1_2'
export type IntegrationAuthType = 'NONE' | 'API_KEY' | 'BEARER' | 'BASIC' | 'OAUTH2_CLIENT'

export interface IntegrationSystem {
  id: string
  tenantId: string
  systemCode: string
  systemName: string
  baseUrl: string
  defaultProtocol: IntegrationProtocol
  authType: IntegrationAuthType
  authConfig: Record<string, any>
  timeoutMs: number
  description: string
  status: 'ENABLED' | 'DISABLED'
  endpointCount: number
  createdBy: string
  createdAt: string
  updatedBy: string
  updatedAt: string
}

export interface IntegrationEndpoint {
  id: string
  tenantId: string
  systemId: string
  endpointCode: string
  endpointName: string
  protocol: IntegrationProtocol
  httpMethod: string
  path: string
  soapAction: string
  contentType: string
  headersTemplate: string
  queryTemplate: string
  bodyTemplate: string
  successRule: string
  extractRules: string
  timeoutMs: number
  description: string
  status: 'ENABLED' | 'DISABLED'
  controlledWriteAction?: boolean
  createdBy: string
  createdAt: string
  updatedBy: string
  updatedAt: string
}

export interface IntegrationEndpointSummary {
  id: string
  systemId: string
  systemCode: string
  systemName: string
  endpointCode: string
  endpointName: string
  protocol: IntegrationProtocol
  httpMethod: string
  path: string
  description?: string
  paramNames?: string[]
}

export interface IntegrationInvokeResponse {
  logId: string
  success: boolean
  statusCode: number
  protocol: string
  durationMs: number
  rawBody: string
  extractedData: Record<string, any>
  errorMessage: string
}

export interface IntegrationInvokeLog {
  id: string
  tenantId: string
  systemId?: string
  systemCode: string
  endpointId?: string
  endpointCode: string
  endpointName: string
  protocol: IntegrationProtocol
  callerModule: string
  callerRefId: string
  requestUrl: string
  httpMethod: string
  requestHeaders: string
  requestBody: string
  requestParams: string
  statusCode: number
  responseBody: string
  extractedData: string
  success: boolean
  errorMessage: string
  durationMs: number
  createdBy: string
  createdAt: string
}

export const integrationApi = {
  // 外部系统连接器
  listSystems(keyword?: string) {
    return request<IntegrationSystem[]>('/api/v1/integration/systems', {
      params: { keyword: keyword || undefined }
    })
  },
  createSystem(data: Partial<IntegrationSystem>) {
    return request<IntegrationSystem>('/api/v1/integration/systems', {
      method: 'POST',
      body: JSON.stringify(data)
    })
  },
  updateSystem(id: string, data: Partial<IntegrationSystem>) {
    return request<IntegrationSystem>(`/api/v1/integration/systems/${id}`, {
      method: 'PUT',
      body: JSON.stringify(data)
    })
  },
  deleteSystem(id: string) {
    return request<void>(`/api/v1/integration/systems/${id}`, {
      method: 'DELETE'
    })
  },
  testSystem(id: string) {
    return request<{ success: boolean; message: string; statusCode?: number; durationMs: number }>(
      `/api/v1/integration/systems/${id}/test`,
      { method: 'POST' }
    )
  },

  // 外部接口定义
  pageEndpoints(params: {
    systemId?: string
    keyword?: string
    protocol?: string
    pageNum?: number
    pageSize?: number
  }) {
    return request<PageResult<IntegrationEndpoint>>('/api/v1/integration/endpoints', {
      params: {
        systemId: params.systemId || undefined,
        keyword: params.keyword || undefined,
        protocol: params.protocol || undefined,
        pageNum: params.pageNum || 1,
        pageSize: params.pageSize || 20
      }
    })
  },
  listEnabledEndpoints() {
    return request<IntegrationEndpointSummary[]>('/api/v1/integration/endpoints/enabled')
  },
  createEndpoint(data: Partial<IntegrationEndpoint>) {
    return request<IntegrationEndpoint>('/api/v1/integration/endpoints', {
      method: 'POST',
      body: JSON.stringify(data)
    })
  },
  updateEndpoint(id: string, data: Partial<IntegrationEndpoint>) {
    return request<IntegrationEndpoint>(`/api/v1/integration/endpoints/${id}`, {
      method: 'PUT',
      body: JSON.stringify(data)
    })
  },
  deleteEndpoint(id: string) {
    return request<void>(`/api/v1/integration/endpoints/${id}`, {
      method: 'DELETE'
    })
  },
  debugEndpoint(id: string, data: { params?: Record<string, any>; extraHeaders?: Record<string, string> }) {
    return request<IntegrationInvokeResponse>(`/api/v1/integration/endpoints/${id}/debug`, {
      method: 'POST',
      body: JSON.stringify(data)
    })
  },

  // 调用审计日志
  pageLogs(params: {
    keyword?: string
    protocol?: string
    callerModule?: string
    success?: boolean | ''
    pageNum?: number
    pageSize?: number
  }) {
    return request<PageResult<IntegrationInvokeLog>>('/api/v1/integration/logs', {
      params: {
        keyword: params.keyword || undefined,
        protocol: params.protocol || undefined,
        callerModule: params.callerModule || undefined,
        success: params.success === '' ? undefined : params.success,
        pageNum: params.pageNum || 1,
        pageSize: params.pageSize || 20
      }
    })
  },
  retryLog(id: string) {
    return request<IntegrationInvokeResponse>(`/api/v1/integration/logs/${id}/retry`, {
      method: 'POST'
    })
  }
}
