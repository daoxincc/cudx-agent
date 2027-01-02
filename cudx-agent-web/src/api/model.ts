import { request, withEncryptFields } from '@/utils/http'

export interface ModelDefinition {
  id: string
  provider_id: string
  provider_name: string
  provider_type: 'OPENAI_COMPATIBLE' | 'OLLAMA' | 'TEI'
  base_url: string
  model_name: string
  display_name: string
  model_type: 'CHAT' | 'EMBEDDING' | 'RERANK' | string
  supports_tool_calling: boolean
  supports_thinking: boolean
  context_window: number
  max_output_tokens?: number | null
  input_price_per_1k: number
  output_price_per_1k: number
  cached_price_per_1k: number
  currency: string
  rate_limit_rpm: number
  rate_limit_tpm: number
  is_default: boolean
  enabled: boolean
}

export interface ModelProvider {
  id: string
  name: string
  provider_type: 'OPENAI_COMPATIBLE' | 'OLLAMA' | 'TEI'
  base_url: string
  health_check_path?: string | null
  api_key_masked: string
  timeout_ms: number
  max_retries: number
  enabled: boolean
  health_status: 'UP' | 'DOWN' | 'UNKNOWN' | string
  last_checked_at?: string | null
}

export interface SaveProviderPayload {
  name: string
  providerType: string
  baseUrl: string
  healthCheckPath?: string
  apiKey: string
  timeoutMs?: number
  maxRetries?: number
}

export interface SaveModelPayload {
  providerId: string
  modelName: string
  displayName: string
  modelType: string
  supportsToolCalling: boolean
  supportsThinking: boolean
  contextWindow?: number
  maxOutputTokens?: number | null
  inputPricePer1k?: number
  outputPricePer1k?: number
  cachedPricePer1k?: number
  currency?: string
  rateLimitRpm?: number
  rateLimitTpm?: number
  isDefault: boolean
}

export interface ProviderHealthResult {
  reachable: boolean
  healthStatus: string
  latencyMs: number
  message: string
}

export interface RemoteModelItem {
  modelName: string
  displayName: string
  modelType: 'CHAT' | 'EMBEDDING' | 'RERANK' | string
  supportsToolCalling: boolean
  supportsThinking: boolean
  ownedBy?: string | null
  imported: boolean
}

export interface ImportModelItem {
  modelName: string
  displayName: string
  modelType: string
  supportsToolCalling: boolean
  supportsThinking: boolean
}

export const modelApi = {
  /** 获取当前租户下所有模型供应商 */
  listProviders: () => request<ModelProvider[]>('/api/v1/models/providers'),
  /** 新增模型供应商 */
  createProvider: (body: SaveProviderPayload) =>
    request<{ id: string }>('/api/v1/models/providers', {
      method: 'POST',
      headers: withEncryptFields('apiKey'),
      body: JSON.stringify(body)
    }),
  /** 编辑模型供应商 */
  updateProvider: (id: string, body: SaveProviderPayload) =>
    request<void>(`/api/v1/models/providers/${id}`, {
      method: 'PUT',
      headers: withEncryptFields('apiKey'),
      body: JSON.stringify(body)
    }),
  /** 切换模型供应商启用状态 */
  toggleProviderEnabled: (id: string, enabled: boolean) =>
    request<void>(`/api/v1/models/providers/${id}/enabled`, {
      method: 'PATCH',
      body: JSON.stringify({ enabled })
    }),
  /** 探测模型供应商连通性 */
  testProvider: (id: string) =>
    request<ProviderHealthResult>(`/api/v1/models/providers/${id}/test`, { method: 'POST' }),
  /** 删除模型供应商 */
  deleteProvider: (id: string) => request<void>(`/api/v1/models/providers/${id}`, { method: 'DELETE' }),
  /** 一键同步指定本地 Ollama 供应商下已安装模型 */
  syncOllama: (id: string) => request<string[]>(`/api/v1/models/providers/${id}/sync-ollama`, { method: 'POST' }),
  /** 拉取指定供应商远程可用模型列表（支持 OpenAI 兼容协议与 Ollama） */
  fetchRemoteModels: (id: string) => request<RemoteModelItem[]>(`/api/v1/models/providers/${id}/remote-models`),
  /** 批量导入用户勾选的远程模型定义 */
  importModels: (id: string, models: ImportModelItem[]) =>
    request<string[]>(`/api/v1/models/providers/${id}/import-models`, {
      method: 'POST',
      body: JSON.stringify({ models })
    }),

  /** 获取当前租户下所有模型定义 */
  listModels: () => request<ModelDefinition[]>('/api/v1/models/definitions'),
  /** 新增模型定义 */
  createModel: (body: SaveModelPayload) =>
    request<{ id: string }>('/api/v1/models/definitions', {
      method: 'POST',
      body: JSON.stringify(body)
    }),
  /** 编辑模型定义 */
  updateModel: (id: string, body: SaveModelPayload) =>
    request<void>(`/api/v1/models/definitions/${id}`, {
      method: 'PUT',
      body: JSON.stringify(body)
    }),
  /** 切换模型定义启用状态 */
  toggleModelEnabled: (id: string, enabled: boolean) =>
    request<void>(`/api/v1/models/definitions/${id}/enabled`, {
      method: 'PATCH',
      body: JSON.stringify({ enabled })
    }),
  /** 将指定模型设为同用途默认模型 */
  setDefaultModel: (id: string) =>
    request<void>(`/api/v1/models/definitions/${id}/set-default`, { method: 'POST' }),
  /** 删除模型定义 */
  deleteModel: (id: string) => request<void>(`/api/v1/models/definitions/${id}`, { method: 'DELETE' })
}
