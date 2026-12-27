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
  listProviders: () => request<ModelProvider[]>('/api/v1/models/providers'),
  createProvider: (body: SaveProviderPayload) =>
    request<{ id: string }>('/api/v1/models/providers', {
      method: 'POST',
      headers: withEncryptFields('apiKey'),
      body: JSON.stringify(body)
    }),
  updateProvider: (id: string, body: SaveProviderPayload) =>
    request<void>(`/api/v1/models/providers/${id}`, {
      method: 'PUT',
      headers: withEncryptFields('apiKey'),
      body: JSON.stringify(body)
    }),
  toggleProviderEnabled: (id: string, enabled: boolean) =>
    request<void>(`/api/v1/models/providers/${id}/enabled`, {
      method: 'PATCH',
      body: JSON.stringify({ enabled })
    }),
  testProvider: (id: string) =>
    request<ProviderHealthResult>(`/api/v1/models/providers/${id}/test`, { method: 'POST' }),
  deleteProvider: (id: string) => request<void>(`/api/v1/models/providers/${id}`, { method: 'DELETE' }),
  syncOllama: (id: string) => request<string[]>(`/api/v1/models/providers/${id}/sync-ollama`, { method: 'POST' }),
  fetchRemoteModels: (id: string) => request<RemoteModelItem[]>(`/api/v1/models/providers/${id}/remote-models`),
  importModels: (id: string, models: ImportModelItem[]) =>
    request<string[]>(`/api/v1/models/providers/${id}/import-models`, {
      method: 'POST',
      body: JSON.stringify({ models })
    }),

  listModels: () => request<ModelDefinition[]>('/api/v1/models/definitions'),
  createModel: (body: SaveModelPayload) =>
    request<{ id: string }>('/api/v1/models/definitions', {
      method: 'POST',
      body: JSON.stringify(body)
    }),
  updateModel: (id: string, body: SaveModelPayload) =>
    request<void>(`/api/v1/models/definitions/${id}`, {
      method: 'PUT',
      body: JSON.stringify(body)
    }),
  toggleModelEnabled: (id: string, enabled: boolean) =>
    request<void>(`/api/v1/models/definitions/${id}/enabled`, {
      method: 'PATCH',
      body: JSON.stringify({ enabled })
    }),
  setDefaultModel: (id: string) =>
    request<void>(`/api/v1/models/definitions/${id}/set-default`, { method: 'POST' }),
  deleteModel: (id: string) => request<void>(`/api/v1/models/definitions/${id}`, { method: 'DELETE' })
}
