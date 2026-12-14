import { request, withEncryptFields } from '../utils/http'

export interface ModelDefinition {
  id: string
  provider_id: string
  provider_name: string
  provider_type: 'OPENAI_COMPATIBLE' | 'OLLAMA'
  base_url: string
  model_name: string
  display_name: string
  model_type: string
  is_default: boolean
  enabled: boolean
}

export interface ModelProvider {
  id: string
  name: string
  provider_type: 'OPENAI_COMPATIBLE' | 'OLLAMA'
  base_url: string
  api_key_masked: string
  health_status: string
}

export const modelApi = {
  listProviders: () => request<ModelProvider[]>('/api/v1/models/providers'),
  createProvider: (body: { name: string; providerType: string; baseUrl: string; apiKey: string }) =>
    request<{ id: string }>('/api/v1/models/providers', {
      method: 'POST',
      headers: withEncryptFields('apiKey'),
      body: JSON.stringify(body)
    }),
  deleteProvider: (id: string) => request<void>(`/api/v1/models/providers/${id}`, { method: 'DELETE' }),
  syncOllama: (id: string) => request<string[]>(`/api/v1/models/providers/${id}/sync-ollama`, { method: 'POST' }),

  listModels: () => request<ModelDefinition[]>('/api/v1/models/definitions'),
  createModel: (body: {
    providerId: string
    modelName: string
    displayName: string
    modelType: string
    supportsToolCalling: boolean
    supportsThinking: boolean
    isDefault: boolean
  }) => request<{ id: string }>('/api/v1/models/definitions', { method: 'POST', body: JSON.stringify(body) })
}
