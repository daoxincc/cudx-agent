import { fetchFileBlob, request, type PageResult } from '@/utils/http'

export interface RagEvalDataset {
  id: string
  kbId: string
  kbName: string
  name: string
  description: string
  queryCount: number
  oodCount: number
  createdAt: string
  updatedAt: string
}

export interface RagEvalQueryItem {
  id: string
  datasetId: string
  queryText: string
  ood: boolean
  goldDocIds: string[]
  goldDocNames: string[]
  goldChunkIds: string[]
  tags: string[]
  remark: string
  createdAt: string
}

export interface RagEvalSummaryMetrics {
  totalCount?: number
  regularCount?: number
  oodCount?: number
  reviewedCount?: number
  hitAt1?: number
  hitAt5?: number
  recallAt10?: number
  mrrAt10?: number
  ndcgAt10?: number
  oodRejectRate?: number | null
  p50LatencyMs?: number
  p95LatencyMs?: number
  errorCounts?: Record<string, number>
}

export interface RagEvalRun {
  id: string
  datasetId: string
  datasetName: string
  kbId: string
  kbName: string
  runName: string
  status: string
  totalCount: number
  completedCount: number
  traceTopN: number
  configSnapshot: Record<string, unknown>
  summaryMetrics: RagEvalSummaryMetrics
  errorMessage: string
  startedAt?: string | null
  finishedAt?: string | null
  createdAt: string
}

export interface CandidateTrace {
  chunkId: string
  docId: string | null
  docName: string | null
  chunkIndex: number
  headingPath?: string | null
  snippet: string
  vectorScore: number | null
  vectorRank: number | null
  lexicalScore: number | null
  lexicalRank: number | null
  fusedScore: number | null
  fusedRank: number | null
  rerankScore: number | null
  finalScore: number | null
  finalRank: number
  passedThreshold: boolean
  inFinalTopK: boolean
  relevanceLabel: number
  humanRelevanceLabel: number | null
}

export interface GoldDocTrace {
  goldKey: string
  docId: string | null
  docName: string | null
  vectorRank: number | null
  vectorScore: number | null
  lexicalRank: number | null
  lexicalScore: number | null
  fusedRank: number | null
  fusedScore: number | null
  finalRank: number | null
  rerankScore: number | null
  passedThreshold: boolean
  inFinalTopK: boolean
}

export interface RagEvalResultSummary {
  id: string
  runId: string
  queryId: string
  queryText: string
  ood: boolean
  goldDocIds: string[]
  goldDocNames: string[]
  hitAt1: number
  hitAt5: number
  recallAt10: number
  mrrAt10: number
  ndcgAt10: number
  oodRejected: boolean | null
  latencyMs: number
  autoErrorType: string
  humanErrorType: string | null
  effectiveErrorType: string
  humanNote: string
  reviewed: boolean
  updatedAt: string
}

export interface RagEvalResultDetail extends RagEvalResultSummary {
  routeMetrics: Record<string, unknown>
  goldTrace: GoldDocTrace[]
  topCandidates: CandidateTrace[]
  runSummaryMetrics?: RagEvalSummaryMetrics
  syncedToDataset?: boolean
}

export interface EvalDiffItem {
  queryId: string
  baseResultId: string
  targetResultId: string
  queryText: string
  ood: boolean
  changeType: 'IMPROVED' | 'REGRESSED' | 'UNCHANGED'
  baseErrorType: string
  targetErrorType: string
  baseRecallAt10: number
  targetRecallAt10: number
  deltaRecallAt10: number
  baseMrrAt10: number
  targetMrrAt10: number
  deltaMrrAt10: number
}

export interface EvalDiffResponse {
  baseRunName: string
  targetRunName: string
  baseSummary: RagEvalSummaryMetrics
  targetSummary: RagEvalSummaryMetrics
  improvedCount: number
  regressedCount: number
  unchangedCount: number
  items: EvalDiffItem[]
}

export interface ImportQueryPayload {
  queryText: string
  ood?: boolean
  goldDocIds?: string[]
  goldDocNames?: string[]
  goldChunkIds?: string[]
  tags?: string[]
  remark?: string
}

export interface StartEvalRunPayload {
  datasetId: string
  kbId?: string
  runName?: string
  topK?: number
  traceTopN?: number
  enableRerank?: boolean
  vectorWeight?: number
  keywordWeight?: number
  minScoreThreshold?: number
  adjacentWindow?: number
  rerankTopN?: number
  maxChunksPerDoc?: number
}

export interface ReviewEvalResultPayload {
  humanErrorType?: string | null
  humanNote?: string
  reviewed?: boolean
  candidateUpdates?: Array<{ chunkId: string; humanRelevanceLabel: number | null }>
  syncToDataset?: boolean
}

function buildQuery(params: Record<string, unknown>): string {
  const qs = new URLSearchParams()
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') {
      qs.set(k, String(v))
    }
  }
  const str = qs.toString()
  return str ? `?${str}` : ''
}

export const ragEvalApi = {
  /** 分页查询评测集列表 */
  pageDatasets(params: { kbId?: string; keyword?: string; pageNum?: number; pageSize?: number; page?: number; size?: number }) {
    const query = buildQuery({
      kbId: params.kbId,
      keyword: params.keyword,
      page: params.pageNum ?? params.page ?? 1,
      size: params.pageSize ?? params.size ?? 50
    })
    return request<PageResult<RagEvalDataset>>(`/api/v1/rag/eval/datasets${query}`)
  },

  /** 新建评测集 */
  createDataset(payload: { kbId: string; name: string; description?: string }) {
    return request<RagEvalDataset>('/api/v1/rag/eval/datasets', {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  },

  /** 删除评测集 */
  deleteDataset(datasetId: string) {
    return request<void>(`/api/v1/rag/eval/datasets/${datasetId}`, { method: 'DELETE' })
  },

  /** 分页查询评测集 Query 条目 */
  pageQueries(datasetId: string, params: { keyword?: string; ood?: boolean; pageNum?: number; pageSize?: number }) {
    const query = buildQuery({
      keyword: params.keyword,
      ood: params.ood,
      page: params.pageNum ?? 1,
      size: params.pageSize ?? 20
    })
    return request<PageResult<RagEvalQueryItem>>(`/api/v1/rag/eval/datasets/${datasetId}/queries${query}`)
  },

  /** 批量导入评测 Query 条目 */
  importQueries(datasetId: string, payload: { replaceExisting?: boolean; items: ImportQueryPayload[] }) {
    return request<{ datasetId: string; importedCount: number; queryCount: number; oodCount: number }>(
      `/api/v1/rag/eval/datasets/${datasetId}/queries/import`,
      {
        method: 'POST',
        body: JSON.stringify(payload)
      }
    )
  },

  /** 删除单条评测 Query 条目 */
  deleteQuery(datasetId: string, queryId: string) {
    return request<void>(`/api/v1/rag/eval/datasets/${datasetId}/queries/${queryId}`, { method: 'DELETE' })
  },

  /** 分页查询评测实验运行批次 */
  pageRuns(params: { datasetId?: string; kbId?: string; status?: string; pageNum?: number; pageSize?: number }) {
    const query = buildQuery({
      datasetId: params.datasetId,
      kbId: params.kbId,
      status: params.status,
      page: params.pageNum ?? 1,
      size: params.pageSize ?? 20
    })
    return request<PageResult<RagEvalRun>>(`/api/v1/rag/eval/runs${query}`)
  },

  /** 查询单次评测实验详情 */
  getRunDetail(runId: string) {
    return request<RagEvalRun>(`/api/v1/rag/eval/runs/${runId}`)
  },

  /** 发起异步评测实验 */
  startRun(payload: StartEvalRunPayload) {
    return request<RagEvalRun>('/api/v1/rag/eval/runs', {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  },

  /** 取消正在运行的评测实验 */
  cancelRun(runId: string) {
    return request<RagEvalRun>(`/api/v1/rag/eval/runs/${runId}/cancel`, { method: 'POST' })
  },

  /** 删除单次评测实验 */
  deleteRun(runId: string) {
    return request<void>(`/api/v1/rag/eval/runs/${runId}`, { method: 'DELETE' })
  },

  /** 分页查询单次实验的 Query 评测与归因明细 */
  pageResults(
    runId: string,
    params: { errorType?: string; ood?: boolean; reviewed?: boolean; keyword?: string; pageNum?: number; pageSize?: number }
  ) {
    const query = buildQuery({
      errorType: params.errorType,
      ood: params.ood,
      reviewed: params.reviewed,
      keyword: params.keyword,
      page: params.pageNum ?? 1,
      size: params.pageSize ?? 20
    })
    return request<PageResult<RagEvalResultSummary>>(`/api/v1/rag/eval/runs/${runId}/results${query}`)
  },

  /** 获取单条 Query 的完整归因详情与 Top-20 候选打分 */
  getResultDetail(resultId: string) {
    return request<RagEvalResultDetail>(`/api/v1/rag/eval/results/${resultId}`)
  },

  /** 提交人工复核归因与 Top-20 候选改标并实时重算指标 */
  reviewResult(resultId: string, payload: ReviewEvalResultPayload) {
    return request<RagEvalResultDetail>(`/api/v1/rag/eval/results/${resultId}/review`, {
      method: 'PUT',
      body: JSON.stringify(payload)
    })
  },

  /** 对比两次评测实验的指标与 Query 级差异（A/B Diff） */
  diffRuns(baseRunId: string, targetRunId: string) {
    const query = buildQuery({ baseRunId, targetRunId })
    return request<EvalDiffResponse>(`/api/v1/rag/eval/runs/diff${query}`)
  },

  /** 导出指定评测实验的完整错误分析 JSONL 文件 */
  exportRunJsonl(runId: string) {
    return fetchFileBlob(`/api/v1/rag/eval/runs/${runId}/export`)
  }
}
