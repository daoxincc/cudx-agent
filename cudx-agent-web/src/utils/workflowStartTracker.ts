import { ref } from 'vue'
import { logWarn } from '@/utils/errorLog'

export type TrackedStartStatus = 'IN_FLIGHT' | 'UNCERTAIN'

export interface TrackedStartRecord {
  definitionId: string
  requestId: string
  snapshotKey: string
  title: string
  bizKey: string
  formData: Record<string, unknown>
  status: TrackedStartStatus
  createdAt: number
  updatedAt: number
}

export interface WorkflowStartScopeUser {
  id?: string | null
  tenantId?: string | null
  activeOrgId?: string | null
}

const STORAGE_PREFIX = 'cudx:wf:start-track:'
const MAX_RECORDS_PER_DEF = 5
/** 待核对发起记录默认有效期（30 分钟） */
export const WORKFLOW_START_RECORD_TTL_MS = 30 * 60 * 1000

/** 响应式变更版本号：驱动已打开的发起弹窗实时感知在途/迟到回调状态变化 */
const trackerRevision = ref(0)
/** 会话纪元号：退出登录时递增，阻断退出前的迟到异步回调重新写入存储 */
let sessionEpoch = 0

function bumpRevision() {
  trackerRevision.value += 1
}

export function getWorkflowStartSessionEpoch(): number {
  return sessionEpoch
}

export function getWorkflowStartTrackerRevision(): number {
  return trackerRevision.value
}

/**
 * 构建与租户、用户、当前组织绑定的隔离作用域标识；未登录时返回空字符串。
 */
export function buildWorkflowStartScope(user: WorkflowStartScopeUser | null | undefined): string {
  const userId = user?.id?.trim()
  if (!userId) {
    return ''
  }
  const tenantId = user?.tenantId?.trim() || 'default'
  const orgId = user?.activeOrgId?.trim() || 'no-org'
  return `${tenantId}:${userId}:${orgId}`
}

function storageKey(scopeKey: string, definitionId: string): string {
  return `${STORAGE_PREFIX}${scopeKey}:${definitionId}`
}

function isValidRecord(item: unknown, definitionId: string, now: number): item is TrackedStartRecord {
  if (!item || typeof item !== 'object') return false
  const rec = item as Partial<TrackedStartRecord>
  if (rec.definitionId !== definitionId) return false
  if (typeof rec.requestId !== 'string' || rec.requestId.length === 0) return false
  if (typeof rec.snapshotKey !== 'string') return false
  if (rec.status !== 'IN_FLIGHT' && rec.status !== 'UNCERTAIN') return false
  const updatedAt = typeof rec.updatedAt === 'number' ? rec.updatedAt : 0
  if (updatedAt <= 0 || now - updatedAt > WORKFLOW_START_RECORD_TTL_MS) {
    return false
  }
  return true
}

function sortAndTrim(records: TrackedStartRecord[]): TrackedStartRecord[] {
  return [...records]
    .sort((a, b) => b.createdAt - a.createdAt || b.updatedAt - a.updatedAt)
    .slice(0, MAX_RECORDS_PER_DEF)
}

function writeList(scopeKey: string, definitionId: string, records: TrackedStartRecord[]): void {
  if (!scopeKey || typeof window === 'undefined' || !window.sessionStorage) {
    return
  }
  const key = storageKey(scopeKey, definitionId)
  try {
    const cleaned = sortAndTrim(records)
    if (cleaned.length === 0) {
      window.sessionStorage.removeItem(key)
    } else {
      window.sessionStorage.setItem(key, JSON.stringify(cleaned))
    }
  } catch (err: unknown) {
    logWarn('WorkflowStartTracker', '写入流程发起待核对记录到 sessionStorage 失败', err)
  }
  bumpRevision()
}

/**
 * 读取指定作用域与流程定义下未过期的在途/待核对发起记录（按创建时间降序，最新在前）。
 */
export function listTrackedStartRecords(
  scopeKey: string,
  definitionId: string,
  now = Date.now()
): TrackedStartRecord[] {
  // 显式读取响应式版本号，使 Vue computed 自动建立依赖追踪
  void trackerRevision.value
  if (!scopeKey || !definitionId || typeof window === 'undefined' || !window.sessionStorage) {
    return []
  }
  const key = storageKey(scopeKey, definitionId)
  try {
    const raw = window.sessionStorage.getItem(key)
    if (!raw) return []
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed)) {
      window.sessionStorage.removeItem(key)
      return []
    }
    const valid = parsed.filter((item): item is TrackedStartRecord => isValidRecord(item, definitionId, now))
    if (valid.length !== parsed.length) {
      if (valid.length === 0) {
        window.sessionStorage.removeItem(key)
      } else {
        window.sessionStorage.setItem(key, JSON.stringify(sortAndTrim(valid)))
      }
    }
    return sortAndTrim(valid)
  } catch (err: unknown) {
    logWarn('WorkflowStartTracker', '读取流程发起待核对记录失败，已忽略损坏数据', err)
    return []
  }
}

/**
 * 在发起请求前登记在途记录，确保请求返回前关闭重开弹窗仍可感知在途申请。
 */
export function registerInFlightStart(
  scopeKey: string,
  expectedEpoch: number,
  record: Omit<TrackedStartRecord, 'status' | 'createdAt' | 'updatedAt'>,
  now = Date.now()
): boolean {
  if (!scopeKey || expectedEpoch !== sessionEpoch) {
    return false
  }
  const current = listTrackedStartRecords(scopeKey, record.definitionId, now)
  const existing = current.find((item) => item.requestId === record.requestId)
  const nextItem: TrackedStartRecord = {
    ...record,
    status: 'IN_FLIGHT',
    createdAt: existing ? existing.createdAt : now,
    updatedAt: now
  }
  const others = current.filter((item) => item.requestId !== record.requestId)
  writeList(scopeKey, record.definitionId, [nextItem, ...others])
  return true
}

/**
 * 将指定 requestId 标记为结果未知（UNCERTAIN），仅更新对应请求，不覆盖或丢失其他较新的记录。
 */
export function markStartUncertain(
  scopeKey: string,
  expectedEpoch: number,
  record: Omit<TrackedStartRecord, 'status' | 'createdAt' | 'updatedAt'>,
  originalCreatedAt: number,
  now = Date.now()
): boolean {
  if (!scopeKey || expectedEpoch !== sessionEpoch) {
    return false
  }
  const current = listTrackedStartRecords(scopeKey, record.definitionId, now)
  const existing = current.find((item) => item.requestId === record.requestId)
  const nextItem: TrackedStartRecord = {
    ...record,
    status: 'UNCERTAIN',
    createdAt: existing ? existing.createdAt : originalCreatedAt,
    updatedAt: now
  }
  const others = current.filter((item) => item.requestId !== record.requestId)
  writeList(scopeKey, record.definitionId, [nextItem, ...others])
  return true
}

/**
 * 发起成功或确定性失败后，按 requestId 精确清理对应追踪记录。
 */
export function removeTrackedStartRecord(
  scopeKey: string,
  expectedEpoch: number,
  definitionId: string,
  requestId: string
): boolean {
  if (!scopeKey || expectedEpoch !== sessionEpoch) {
    return false
  }
  const current = listTrackedStartRecords(scopeKey, definitionId)
  const next = current.filter((item) => item.requestId !== requestId)
  if (next.length !== current.length) {
    writeList(scopeKey, definitionId, next)
  }
  return true
}

/**
 * 用户主动忽略某条或全部待核对记录。
 */
export function dismissTrackedStartRecords(
  scopeKey: string,
  definitionId: string,
  requestId?: string
): void {
  if (!scopeKey || !definitionId) return
  if (!requestId) {
    writeList(scopeKey, definitionId, [])
    return
  }
  const current = listTrackedStartRecords(scopeKey, definitionId)
  writeList(
    scopeKey,
    definitionId,
    current.filter((item) => item.requestId !== requestId)
  )
}

/**
 * 退出登录时清理所有工作流发起待核对记录，并递增会话纪元号阻止迟到回调重新写入。
 */
export function clearAllWorkflowStartRecords(): void {
  sessionEpoch += 1
  if (typeof window !== 'undefined' && window.sessionStorage) {
    try {
      const keysToRemove: string[] = []
      for (let i = 0; i < window.sessionStorage.length; i += 1) {
        const key = window.sessionStorage.key(i)
        if (key && key.startsWith(STORAGE_PREFIX)) {
          keysToRemove.push(key)
        }
      }
      for (const key of keysToRemove) {
        window.sessionStorage.removeItem(key)
      }
    } catch (err: unknown) {
      logWarn('WorkflowStartTracker', '退出登录清理工作流发起待核对记录失败', err)
    }
  }
  bumpRevision()
}
