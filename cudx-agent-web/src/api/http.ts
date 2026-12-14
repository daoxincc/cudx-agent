import {
  ApiError,
  handleApiError,
  isAbortError,
  resolveErrorKind,
  resolveHttpErrorMessage
} from './errorHandler'

export {
  ApiError,
  handleApiError,
  installGlobalErrorHandler,
  isAbortError,
  notifyErrorMessage,
  showApiError,
  type ApiErrorKind
} from './errorHandler'

export interface ApiResponse<T> {
  code: number
  message: string
  data: T
}

export interface PageResult<T> {
  records: T[]
  total: number
  pageNum: number
  pageSize: number
}

export interface RequestOptions extends RequestInit {
  /** 是否静默处理异常（不自动弹出全局错误提示，由调用方自行展示） */
  silent?: boolean
  /** 请求超时时间（毫秒），默认 30000；传 0 表示不限制 */
  timeoutMs?: number
  /** 自定义兜底错误文案 */
  errorMessage?: string
  /** 收到 401 时是否跳过自动退出登录回调（如登录接口本身） */
  skipAuthRedirect?: boolean
  /** 内部标记：是否已通过 Refresh Token 自动重试过一次 */
  _retried?: boolean
}

const DEFAULT_TIMEOUT_MS = 30_000
const TOKEN_STORAGE_KEY = 'cudx_access_token'
const REFRESH_TOKEN_STORAGE_KEY = 'cudx_refresh_token'
const UNAUTHORIZED_REDIRECT_COOLDOWN_MS = 1500

let unauthorizedHandler: (() => void) | null = null
let lastUnauthorizedAt = 0
let activeRefreshPromise: Promise<string | null> | null = null

export function getAccessToken(): string | null {
  return localStorage.getItem(TOKEN_STORAGE_KEY)
}

export function setAccessToken(token: string | null) {
  if (token) {
    localStorage.setItem(TOKEN_STORAGE_KEY, token)
  } else {
    localStorage.removeItem(TOKEN_STORAGE_KEY)
  }
}

export function getRefreshToken(): string | null {
  return localStorage.getItem(REFRESH_TOKEN_STORAGE_KEY)
}

export function setRefreshToken(token: string | null) {
  if (token) {
    localStorage.setItem(REFRESH_TOKEN_STORAGE_KEY, token)
  } else {
    localStorage.removeItem(REFRESH_TOKEN_STORAGE_KEY)
  }
}

export function setUnauthorizedHandler(fn: (() => void) | null) {
  unauthorizedHandler = fn
}

export function notifyUnauthorized() {
  setAccessToken(null)
  setRefreshToken(null)
  const now = Date.now()
  if (now - lastUnauthorizedAt < UNAUTHORIZED_REDIRECT_COOLDOWN_MS) {
    return
  }
  lastUnauthorizedAt = now
  unauthorizedHandler?.()
}

/**
 * 使用 OAuth2 Refresh Token 单飞无感续期（并发 401 共用同一个刷新请求）。
 */
async function tryRefreshOAuth2Token(): Promise<string | null> {
  const refreshToken = getRefreshToken()
  if (!refreshToken) {
    return null
  }
  if (!activeRefreshPromise) {
    activeRefreshPromise = (async () => {
      try {
        const res = await fetch('/api/v1/auth/refresh', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ refreshToken })
        })
        if (!res.ok) {
          return null
        }
        const json = (await res.json()) as ApiResponse<{
          accessToken?: string
          refreshToken?: string
        }>
        if (!json || json.code !== 0 || !json.data?.accessToken) {
          return null
        }
        setAccessToken(json.data.accessToken)
        if (json.data.refreshToken) {
          setRefreshToken(json.data.refreshToken)
        }
        return json.data.accessToken
      } catch {
        return null
      } finally {
        activeRefreshPromise = null
      }
    })()
  }
  return activeRefreshPromise
}

export function buildAuthHeaders(extra?: HeadersInit): Record<string, string> {
  const headers: Record<string, string> = {}
  const token = getAccessToken()
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  if (extra) {
    if (extra instanceof Headers) {
      extra.forEach((v, k) => {
        headers[k] = v
      })
    } else if (Array.isArray(extra)) {
      for (const [k, v] of extra) headers[k] = v
    } else {
      Object.assign(headers, extra)
    }
  }
  return headers
}

function extractTraceId(res: Response): string | undefined {
  return res.headers.get('X-Trace-Id') || res.headers.get('x-trace-id') || undefined
}

function syncRefreshedToken(res: Response) {
  const refreshedToken = res.headers.get('X-Refresh-Token')
  if (refreshedToken) {
    setAccessToken(refreshedToken)
  }
}

/**
 * 统一底层 fetch 调度器：自动处理超时、网络异常、Token 续期与 401 鉴权失效。
 */
export async function executeFetch(url: string, options?: RequestOptions): Promise<Response> {
  const { silent, timeoutMs = DEFAULT_TIMEOUT_MS, errorMessage, skipAuthRedirect, _retried, signal, ...fetchInit } =
    options || {}

  let timeoutController: AbortController | null = null
  let timeoutTimer: ReturnType<typeof setTimeout> | null = null
  let timedOut = false
  let mergedSignal: AbortSignal | undefined = signal ?? undefined

  if (timeoutMs > 0) {
    timeoutController = new AbortController()
    timeoutTimer = setTimeout(() => {
      timedOut = true
      timeoutController?.abort()
    }, timeoutMs)

    if (signal) {
      if (signal.aborted) {
        timeoutController.abort()
      } else {
        signal.addEventListener('abort', () => timeoutController?.abort(), { once: true })
      }
    }
    mergedSignal = timeoutController.signal
  }

  let res: Response
  try {
    res = await fetch(url, {
      ...fetchInit,
      signal: mergedSignal
    })
  } catch (err) {
    if (timedOut) {
      throw handleApiError(
        new ApiError(errorMessage || '请求超时，请稍后重试', 408, 408, 'TIMEOUT', undefined, url),
        { silent }
      )
    }
    if (isAbortError(err)) {
      throw new ApiError('请求已取消', 0, 0, 'ABORT', undefined, url)
    }
    throw handleApiError(
      new ApiError(
        errorMessage || '网络连接异常，请检查网络或服务状态',
        0,
        0,
        'NETWORK',
        undefined,
        url
      ),
      { silent }
    )
  } finally {
    if (timeoutTimer) {
      clearTimeout(timeoutTimer)
    }
  }

  syncRefreshedToken(res)

  const canSilentRefresh =
    res.status === 401 &&
    !skipAuthRedirect &&
    !_retried &&
    !url.startsWith('/api/v1/auth/login') &&
    !url.startsWith('/api/v1/auth/refresh') &&
    !url.startsWith('/api/v1/auth/logout')

  if (canSilentRefresh) {
    const newToken = await tryRefreshOAuth2Token()
    if (newToken) {
      const retryHeaders = buildAuthHeaders(fetchInit.headers)
      return executeFetch(url, {
        ...options,
        headers: retryHeaders,
        _retried: true
      })
    }
    notifyUnauthorized()
  } else if (res.status === 401 && !skipAuthRedirect && !url.startsWith('/api/v1/auth/login')) {
    notifyUnauthorized()
  }

  return res
}

/**
 * 解析失败响应体并抛出已统一处理的 ApiError（供普通请求、上传、下载、SSE 复用）。
 */
export async function throwHttpError(
  res: Response,
  url: string,
  options?: Pick<RequestOptions, 'silent' | 'errorMessage'>
): Promise<never> {
  const traceId = extractTraceId(res)
  let json: Partial<ApiResponse<unknown>> | null = null
  try {
    json = (await res.json()) as Partial<ApiResponse<unknown>>
  } catch {
    // 非 JSON 响应兜底（如网关 502/503 HTML 或空响应）
  }
  const code = typeof json?.code === 'number' ? json.code : res.status
  const message =
    (typeof json?.message === 'string' && json.message.trim()) ||
    resolveHttpErrorMessage(res.status, options?.errorMessage)
  const kind = resolveErrorKind(res.status, code)
  throw handleApiError(new ApiError(message, code, res.status, kind, traceId, url), {
    silent: options?.silent
  })
}

async function parseApiJson<T>(
  res: Response,
  url: string,
  options?: Pick<RequestOptions, 'silent' | 'errorMessage'>
): Promise<T> {
  const traceId = extractTraceId(res)
  let json: ApiResponse<T> | null = null
  try {
    json = (await res.json()) as ApiResponse<T>
  } catch {
    // 非 JSON 响应兜底
  }

  if (!res.ok || !json || json.code !== 0) {
    const code = typeof json?.code === 'number' ? json.code : res.status
    const message =
      (typeof json?.message === 'string' && json.message.trim()) ||
      resolveHttpErrorMessage(res.status, options?.errorMessage)
    const kind = resolveErrorKind(res.status, code)
    throw handleApiError(new ApiError(message, code, res.status, kind, traceId, url), {
      silent: options?.silent
    })
  }

  return json.data
}

export async function request<T>(url: string, options?: RequestOptions): Promise<T> {
  const res = await executeFetch(url, {
    ...options,
    headers: buildAuthHeaders({
      'Content-Type': 'application/json',
      ...(options?.headers as Record<string, string> | undefined)
    })
  })
  return parseApiJson<T>(res, url, options)
}

export async function uploadFormData<T>(
  url: string,
  form: FormData,
  options?: RequestOptions
): Promise<T> {
  const res = await executeFetch(url, {
    timeoutMs: 0,
    ...options,
    method: 'POST',
    headers: buildAuthHeaders(options?.headers),
    body: form
  })
  return parseApiJson<T>(res, url, {
    errorMessage: '文件上传失败，请稍后重试',
    ...options
  })
}

export async function downloadFile(
  url: string,
  fallbackName: string,
  options?: RequestOptions
): Promise<void> {
  const res = await executeFetch(url, {
    timeoutMs: 0,
    ...options,
    headers: buildAuthHeaders(options?.headers)
  })
  if (!res.ok) {
    await throwHttpError(res, url, {
      errorMessage: '文件导出失败，请稍后重试',
      ...options
    })
  }
  const blob = await res.blob()
  const disposition = res.headers.get('Content-Disposition') || ''
  const match = disposition.match(/filename\*?=(?:UTF-8'')?"?([^";]+)"?/i)
  const filename = match ? decodeURIComponent(match[1]) : fallbackName
  const blobUrl = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = blobUrl
  link.download = filename
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(blobUrl)
}
