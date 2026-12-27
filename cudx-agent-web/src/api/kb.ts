import { request, uploadFormData, type PageResult } from '@/utils/http'

export interface KbIngestionConfig {
  parseMode?: string
  enableContextPrefix?: boolean
  preserveTableHeader?: boolean
  stripPdfHeaderFooter?: boolean
  visionModelId?: string | null
  visionMaxPages?: number | null
  visionRenderDpi?: number | null
  maxTableRowsPerChunk?: number | null
}

export interface KbRetrievalConfig {
  vectorWeight?: number
  keywordWeight?: number
  minScoreThreshold?: number
  adjacentWindow?: number
  enableRerank?: boolean
  defaultTopK?: number
  rerankTopN?: number
  maxChunksPerDoc?: number
}

export interface RagCapabilityDescriptor {
  category: string
  code: string
  displayName: string
  description: string
  available: boolean
  metadata?: Record<string, unknown>
}

export type RagCapabilitiesMap = Record<string, RagCapabilityDescriptor[]>

export interface KnowledgeBase {
  id: string
  name: string
  description: string
  embedding_model_id?: string | null
  rerank_model_id?: string | null
  embedding_dim?: number | null
  visibility_scope?: string
  chunk_strategy?: string
  chunk_delimiter?: string
  chunk_size: number
  chunk_overlap: number
  ingestion_config?: KbIngestionConfig
  retrieval_config?: KbRetrievalConfig
  doc_count: number
  total_chunks: number
  created_at: string
}

export interface DocumentChunkItem {
  id: string
  chunk_index: number
  content: string
  index_content?: string | null
  char_count: number
  token_count?: number
  has_embedding: boolean
  embedding_dim?: number | null
  chunk_type?: string
  chunk_mode?: string
  heading_path?: string | null
  page_no?: number | null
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
  chunkType?: string
  headingPath?: string | null
  pageNo?: number | null
  adjacentExpanded?: boolean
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
    vectorHits?: number
    keywordHits?: number
    filteredByThreshold?: number
    vectorWeight?: number
    keywordWeight?: number
    minScoreThreshold?: number
    adjacentWindow?: number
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

export interface DocumentPageParams {
  keyword?: string
  parseStatus?: string
  fileType?: string
  pageNum?: number
  pageSize?: number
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
  parserCode?: string
  chunkStrategy?: string
  chunkCount: number
  embeddedCount?: number
  embeddingDim?: number | null
  elapsedMs?: number
  parseStatus: string
}

export const kbApi = {
  listCapabilities: () => request<RagCapabilitiesMap>('/api/v1/rag/capabilities'),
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
    ingestionConfig?: KbIngestionConfig
    retrievalConfig?: KbRetrievalConfig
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
      ingestionConfig?: KbIngestionConfig
      retrievalConfig?: KbRetrievalConfig
    }
  ) => request<void>(`/api/v1/kb/${id}/config`, { method: 'PATCH', body: JSON.stringify(body) }),
  deleteKb: (id: string) => request<void>(`/api/v1/kb/${id}`, { method: 'DELETE' }),
  listKbDocs: (kbId: string) => request<DocumentFile[]>(`/api/v1/kb/${kbId}/docs`),
  pageKbDocs: (kbId: string, params: DocumentPageParams) => {
    const qs = new URLSearchParams()
    if (params.keyword?.trim()) qs.set('keyword', params.keyword.trim())
    if (params.parseStatus) qs.set('parseStatus', params.parseStatus)
    if (params.fileType) qs.set('fileType', params.fileType)
    if (params.pageNum) qs.set('pageNum', String(params.pageNum))
    if (params.pageSize) qs.set('pageSize', String(params.pageSize))
    const queryStr = qs.toString()
    return request<PageResult<DocumentFile>>(`/api/v1/kb/${kbId}/docs/page${queryStr ? `?${queryStr}` : ''}`)
  },
  listDocChunks: (docId: string) => request<DocumentChunkItem[]>(`/api/v1/docs/${docId}/chunks`),
  deleteDoc: (docId: string) => request<void>(`/api/v1/docs/${docId}`, { method: 'DELETE' }),
  uploadDoc: (
    file: File,
    kbId?: string | null,
    sessionId?: string | null,
    options?: {
      chunkStrategy?: string
      chunkSize?: number
      chunkOverlap?: number
      chunkDelimiter?: string
      fileObjectId?: string
    }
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
    if (options?.fileObjectId) params.set('fileObjectId', options.fileObjectId)
    const qs = params.toString() ? `?${params.toString()}` : ''
    return uploadFormData<UploadDocResult>(`/api/v1/docs/upload${qs}`, form)
  },
  /** 基于统一文件服务已上传的 fileObjectId 触发文档解析建索（前端单次上传闭环） */
  ingestFromFileObject: (body: {
    fileObjectId: string
    kbId?: string | null
    sessionId?: string | null
    chunkStrategy?: string
    chunkSize?: number
    chunkOverlap?: number
    chunkDelimiter?: string
    asyncParse?: boolean
  }) =>
    request<UploadDocResult>('/api/v1/docs/ingest', {
      method: 'POST',
      body: JSON.stringify(body),
      timeoutMs: 0
    }),
  searchDocs: (query: string, kbIds?: string[]) =>
    request<CitationItem[]>('/api/v1/search/docs', { method: 'POST', body: JSON.stringify({ query, kbIds, topK: 5 }) }),
  debugSearchDocs: (body: {
    query: string
    kbIds?: string[]
    topK?: number
    enableRerank?: boolean
    rerankUrl?: string
    vectorWeight?: number
    keywordWeight?: number
    minScoreThreshold?: number
    adjacentWindow?: number
  }) => request<RagDebugResponse>('/api/v1/search/docs/debug', { method: 'POST', body: JSON.stringify(body) })
}
