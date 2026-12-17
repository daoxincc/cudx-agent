import { request, uploadFormData } from '../utils/http'

export interface KnowledgeBase {
  id: string
  name: string
  description: string
  embedding_model_id?: string | null
  rerank_model_id?: string | null
  visibility_scope?: string
  chunk_strategy?: string
  chunk_delimiter?: string
  chunk_size: number
  chunk_overlap: number
  doc_count: number
  total_chunks: number
  created_at: string
}

export interface DocumentChunkItem {
  id: string
  chunk_index: number
  content: string
  char_count: number
  has_embedding: boolean
  chunk_mode?: string
  parent_index?: number | null
  parent_content?: string | null
  created_at: string
}

export interface RagDebugHit {
  id: string
  docId: string
  sourceType: 'DOC'
  title: string
  urlOrFileName: string
  chunkIndex: number
  chunkMode?: string
  parentIndex?: number | null
  matchedChildContent?: string | null
  charCount: number
  snippet: string
  fullContent: string
  score: number
  rrfScore: number
  vectorScore: number
  keywordScore: number
  rerankScore: number | null
}

export interface RagDebugResponse {
  items: RagDebugHit[]
  metrics: {
    totalMs: number
    embedMs: number
    vectorMs: number
    keywordMs: number
    rerankMs: number
    rerankApplied: boolean
    rerankMessage: string
  }
}

export interface DocumentFile {
  id: string
  kb_id?: string
  file_object_id?: string | null
  file_name: string
  file_type: string
  file_size: number
  parse_status: string
  chunk_count: number
  error_message?: string
  created_at: string
}

export interface CitationItem {
  id: string
  sourceType: 'DOC' | 'WEB'
  title: string
  urlOrFileName: string
  snippet: string
  score: number
}

export interface UploadDocResult {
  id: string
  fileName: string
  chunkStrategy?: string
  chunkCount: number
  embeddedCount?: number
  elapsedMs?: number
  parseStatus: string
}

export const kbApi = {
  listKbs: () => request<KnowledgeBase[]>('/api/v1/kb'),
  createKb: (body: {
    name: string
    description?: string
    embeddingModelId?: string | null
    rerankModelId?: string | null
    chunkStrategy?: string
    chunkDelimiter?: string
    chunkSize?: number
    chunkOverlap?: number
  }) => request<{ id: string }>('/api/v1/kb', { method: 'POST', body: JSON.stringify(body) }),
  updateKbConfig: (
    id: string,
    body: {
      embeddingModelId?: string | null
      rerankModelId?: string | null
      chunkStrategy?: string
      chunkDelimiter?: string
      chunkSize?: number
      chunkOverlap?: number
    }
  ) => request<void>(`/api/v1/kb/${id}/config`, { method: 'PATCH', body: JSON.stringify(body) }),
  deleteKb: (id: string) => request<void>(`/api/v1/kb/${id}`, { method: 'DELETE' }),
  listKbDocs: (kbId: string) => request<DocumentFile[]>(`/api/v1/kb/${kbId}/docs`),
  listDocChunks: (docId: string) => request<DocumentChunkItem[]>(`/api/v1/docs/${docId}/chunks`),
  deleteDoc: (docId: string) => request<void>(`/api/v1/docs/${docId}`, { method: 'DELETE' }),
  uploadDoc: (
    file: File,
    kbId?: string | null,
    sessionId?: string | null,
    options?: { chunkStrategy?: string; chunkSize?: number; chunkOverlap?: number; chunkDelimiter?: string }
  ) => {
    const form = new FormData()
    form.append('file', file)
    const params = new URLSearchParams()
    if (kbId) params.set('kbId', kbId)
    if (sessionId) params.set('sessionId', sessionId)
    if (options?.chunkStrategy) params.set('chunkStrategy', options.chunkStrategy)
    if (options?.chunkSize) params.set('chunkSize', String(options.chunkSize))
    if (options?.chunkOverlap !== undefined) params.set('chunkOverlap', String(options.chunkOverlap))
    if (options?.chunkDelimiter) params.set('chunkDelimiter', options.chunkDelimiter)
    const qs = params.toString() ? `?${params.toString()}` : ''
    return uploadFormData<UploadDocResult>(`/api/v1/docs/upload${qs}`, form)
  },
  searchDocs: (query: string, kbIds?: string[]) =>
    request<CitationItem[]>('/api/v1/search/docs', { method: 'POST', body: JSON.stringify({ query, kbIds, topK: 5 }) }),
  debugSearchDocs: (body: { query: string; kbIds?: string[]; topK?: number; enableRerank?: boolean; rerankUrl?: string }) =>
    request<RagDebugResponse>('/api/v1/search/docs/debug', { method: 'POST', body: JSON.stringify(body) })
}
