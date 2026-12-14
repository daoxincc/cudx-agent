import type { App } from 'vue'
import { ElMessage } from 'element-plus'

export type ApiErrorKind =
  | 'BUSINESS'
  | 'UNAUTHORIZED'
  | 'FORBIDDEN'
  | 'NOT_FOUND'
  | 'SERVER'
  | 'NETWORK'
  | 'TIMEOUT'
  | 'ABORT'

export class ApiError extends Error {
  readonly code: number
  readonly status: number
  readonly kind: ApiErrorKind
  readonly traceId?: string
  readonly url?: string
  notified = false

  constructor(
    message: string,
    code: number,
    status: number,
    kind: ApiErrorKind = 'BUSINESS',
    traceId?: string,
    url?: string
  ) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.status = status
    this.kind = kind
    this.traceId = traceId
    this.url = url
  }

  get isAborted(): boolean {
    return this.kind === 'ABORT'
  }
}

const HTTP_STATUS_MESSAGES: Record<number, string> = {
  400: '请求参数有误，请检查后重试',
  401: '登录状态已过期，请重新登录',
  403: '您没有权限执行该操作',
  404: '请求的接口或资源不存在',
  405: '请求方法不被允许',
  408: '请求超时，请稍后重试',
  409: '数据状态冲突，请刷新后重试',
  413: '上传内容超出大小限制',
  422: '提交的数据校验未通过',
  429: '请求过于频繁，请稍后再试',
  500: '服务器内部错误，请稍后重试',
  502: '网关响应异常，请稍后重试',
  503: '服务暂时不可用，请稍后重试',
  504: '网关请求超时，请稍后重试'
}

const TOAST_COOLDOWN_MS = 2000
const UNAUTHORIZED_COOLDOWN_MS = 2500
const recentToastMap = new Map<string, number>()

export function resolveErrorKind(status: number, code?: number): ApiErrorKind {
  if (status === 401 || code === 401) return 'UNAUTHORIZED'
  if (status === 403 || code === 403) return 'FORBIDDEN'
  if (status === 404 || code === 404) return 'NOT_FOUND'
  if (status === 408) return 'TIMEOUT'
  if (status >= 500) return 'SERVER'
  return 'BUSINESS'
}

export function resolveHttpErrorMessage(status: number, fallback?: string): string {
  return fallback || HTTP_STATUS_MESSAGES[status] || `请求失败（HTTP ${status}）`
}

export function isAbortError(err: unknown): boolean {
  if (!err) return false
  if (err instanceof ApiError) return err.isAborted
  if (err instanceof DOMException && err.name === 'AbortError') return true
  return typeof err === 'object' && 'name' in err && (err as { name?: string }).name === 'AbortError'
}

function shouldThrottleToast(key: string, cooldownMs: number): boolean {
  const now = Date.now()
  const lastAt = recentToastMap.get(key)
  if (lastAt !== undefined && now - lastAt < cooldownMs) {
    return true
  }
  recentToastMap.set(key, now)
  if (recentToastMap.size > 50) {
    for (const [k, ts] of recentToastMap.entries()) {
      if (now - ts >= UNAUTHORIZED_COOLDOWN_MS) {
        recentToastMap.delete(k)
      }
    }
  }
  return false
}

export function notifyErrorMessage(message: string, dedupKey?: string, cooldownMs = TOAST_COOLDOWN_MS): void {
  const text = (message || '').trim() || '请求失败，请稍后重试'
  const key = dedupKey || text
  if (shouldThrottleToast(key, cooldownMs)) {
    return
  }
  ElMessage({
    type: 'error',
    message: text,
    grouping: true,
    duration: 3500
  })
}

export interface HandleErrorOptions {
  silent?: boolean
  prefix?: string
}

/**
 * 统一接口异常处理入口：记录结构化诊断日志，并在非静默/非取消场景下弹出防抖去重的错误提示。
 */
export function handleApiError(err: ApiError, options?: HandleErrorOptions): ApiError {
  if (err.isAborted) {
    return err
  }
  console.warn('[API Error]', {
    url: err.url,
    status: err.status,
    code: err.code,
    kind: err.kind,
    traceId: err.traceId,
    message: err.message
  })
  if (options?.silent || err.notified) {
    return err
  }
  const text = options?.prefix ? `${options.prefix}: ${err.message}` : err.message
  const dedupKey = err.kind === 'UNAUTHORIZED' ? '__UNAUTHORIZED__' : text
  const cooldown = err.kind === 'UNAUTHORIZED' ? UNAUTHORIZED_COOLDOWN_MS : TOAST_COOLDOWN_MS
  notifyErrorMessage(text, dedupKey, cooldown)
  err.notified = true
  return err
}

/**
 * 业务 catch 块安全提示工具：
 * 若异常已由统一拦截器提示（err.notified === true）或为用户主动取消，则自动跳过，避免重复弹窗。
 */
export function showApiError(err: unknown, fallbackPrefix?: string): void {
  if (isAbortError(err)) {
    return
  }
  if (err instanceof ApiError) {
    if (!err.notified) {
      handleApiError(err, { prefix: fallbackPrefix })
    }
    return
  }
  const rawMessage = err instanceof Error ? err.message : typeof err === 'string' ? err : ''
  const text = fallbackPrefix
    ? rawMessage
      ? `${fallbackPrefix}: ${rawMessage}`
      : fallbackPrefix
    : rawMessage || '操作失败，请稍后重试'
  notifyErrorMessage(text)
}

let globalHandlersInstalled = false

/**
 * 安装前端全局异常兜底（Vue 组件异常 + 未捕获 Promise 拒绝）。
 */
export function installGlobalErrorHandler(app: App): void {
  app.config.errorHandler = (err, _instance, info) => {
    if (isAbortError(err)) {
      return
    }
    if (err instanceof ApiError) {
      if (!err.notified) {
        handleApiError(err)
      }
      return
    }
    console.error(`[Vue Error] (${info})`, err)
  }

  if (globalHandlersInstalled || typeof window === 'undefined') {
    return
  }
  globalHandlersInstalled = true
  window.addEventListener('unhandledrejection', (event) => {
    const reason = event.reason
    if (isAbortError(reason)) {
      event.preventDefault()
      return
    }
    if (reason instanceof ApiError) {
      if (!reason.notified) {
        handleApiError(reason)
      }
      event.preventDefault()
    }
  })
}
