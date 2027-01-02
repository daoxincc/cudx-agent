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
  /** 查询当前检索服务已注册的 RAG 扩展算子能力清单 */
  listCapabilities: () => request<RagCapabilitiesMap>('/api/v1/rag/capabilities'),
  /** 查询知识库列表 */
  listKbs: () => request<KnowledgeBase[]>('/api/v1/kb'),
  /** 新建知识库 */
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
  /** 更新知识库切块策略、模型与检索参数 */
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
  /** 删除知识库 */
  deleteKb: (id: string) => request<void>(`/api/v1/kb/${id}`, { method: 'DELETE' }),
  /** 查询指定知识库下的文档清单 */
  listKbDocs: (kbId: string) => request<DocumentFile[]>(`/api/v1/kb/${kbId}/docs`),
  /** 分页查询指定知识库下的文档清单（支持文件名、解析状态与文件类型筛选） */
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
  /** 查看指定文档的完整切片列表 */
  listDocChunks: (docId: string) => request<DocumentChunkItem[]>(`/api/v1/docs/${docId}/chunks`),
  /** 删除指定文档及其切片 */
  deleteDoc: (docId: string) => request<void>(`/api/v1/docs/${docId}`, { method: 'DELETE' }),
  /** 上传文档到指定知识库或会话临时附件并解析建索（支持临时覆盖切块方案） */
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
  /** 基于统一文件服务已留存的 fileObjectId 触发文档解析建索（避免前端重复上传） */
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
  /** 执行本地文档 Hybrid RAG 混合检索 */
  searchDocs: (query: string, kbIds?: string[]) =>
    request<CitationItem[]>('/api/v1/search/docs', { method: 'POST', body: JSON.stringify({ query, kbIds, topK: 5 }) }),
  /** 执行带详细分项得分与阶段耗时的 Hybrid RAG 调试检索 */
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
