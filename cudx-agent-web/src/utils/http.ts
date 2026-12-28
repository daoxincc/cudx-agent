import axios, {
  AxiosError,
  AxiosHeaders,
  type AxiosInstance,
  type AxiosResponse,
  type InternalAxiosRequestConfig
} from 'axios'
import { logWarn } from './errorLog'
import {
  CRYPTO_KEY_INVALID_HEADER,
  ENCRYPT_ALG_HEADER,
  ENCRYPT_FIELDS_HEADER,
  ENCRYPT_KEY_ID_HEADER,
  encryptJsonPayloadFields,
  invalidatePublicKeyCache,
  parseEncryptFieldPaths
} from './crypto'
import {
  ApiError,
  handleApiError,
  isAbortError,
  resolveErrorKind,
  resolveHttpErrorMessage
} from '@/api/errorHandler'
import { getCurrentLocale, i18n } from '@/locales'

export {
  ENCRYPT_FIELDS_HEADER,
  invalidatePublicKeyCache,
  withEncryptFields
} from './crypto'

export {
  ApiError,
  handleApiError,
  installGlobalErrorHandler,
  isAbortError,
  notifyErrorMessage,
  showApiError,
  type ApiErrorKind
} from '@/api/errorHandler'

export interface ApiResponse<T> {
  code: number
  messageCode?: string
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
  /** URL 查询参数（自动由 Axios 序列化拼接） */
  params?: Record<string, unknown>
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

/** 扩展 Axios 请求配置，承载自定义静默、重试与加密明文备份标记。 */
export interface CudxAxiosRequestConfig extends InternalAxiosRequestConfig {
  silent?: boolean
  errorMessage?: string
  skipAuthRedirect?: boolean
  _retried?: boolean
  _cryptoRetried?: boolean
  _plainData?: unknown
  _encryptFieldsHeader?: string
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
        const res = await axios.post<
          ApiResponse<{
            accessToken?: string
            refreshToken?: string
          }>
        >(
          '/api/v1/auth/refresh',
          { refreshToken },
          {
            headers: { 'Content-Type': 'application/json' },
            timeout: DEFAULT_TIMEOUT_MS
          }
        )
        const json = res.data
        if (!json || json.code !== 0 || !json.data?.accessToken) {
          return null
        }
        setAccessToken(json.data.accessToken)
        if (json.data.refreshToken) {
          setRefreshToken(json.data.refreshToken)
        }
        return json.data.accessToken
      } catch (err: unknown) {
        logWarn('Http', '刷新访问令牌失败', err)
        return null
      } finally {
        activeRefreshPromise = null
      }
    })()
  }
  return activeRefreshPromise
}

export function buildAuthHeaders(extra?: HeadersInit): Record<string, string> {
  const headers: Record<string, string> = {
    'Accept-Language': getCurrentLocale()
  }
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

function getHeaderString(headers: AxiosResponse['headers'] | undefined, name: string): string | undefined {
  if (!headers) return undefined
  if (typeof (headers as AxiosHeaders).get === 'function') {
    const val = (headers as AxiosHeaders).get(name)
    return typeof val === 'string' && val.trim() ? val.trim() : undefined
  }
  const lower = name.toLowerCase()
  const record = headers as Record<string, unknown>
  const val = record[name] ?? record[lower]
  return typeof val === 'string' && val.trim() ? val.trim() : undefined
}

function extractTraceIdFromResponse(res: Response): string | undefined {
  return res.headers.get('X-Trace-Id') || res.headers.get('x-trace-id') || undefined
}

function syncRefreshedTokenFromHeaders(token: string | undefined) {
  if (token) {
    setAccessToken(token)
  }
}

function canAttemptSilentRefresh(url: string, config?: Pick<RequestOptions, 'skipAuthRedirect' | '_retried'>): boolean {
  return (
    !config?.skipAuthRedirect &&
    !config?._retried &&
    !url.startsWith('/api/v1/auth/login') &&
    !url.startsWith('/api/v1/auth/refresh') &&
    !url.startsWith('/api/v1/auth/logout')
  )
}

/**
 * 全局 Axios 实例：
 * - 请求拦截器：自动注入 Bearer Token，并识别自定义头 {@code X-Encrypt-Fields} 对指定 JSON 字段执行 RSA-OAEP-256 自动加密；
 * - 响应拦截器：自动同步刷新令牌、处理网关密钥失效重试、401 单飞无感续期与统一 {@link ApiError} 转换。
 */
export const httpClient: AxiosInstance = axios.create({
  timeout: DEFAULT_TIMEOUT_MS
})

httpClient.interceptors.request.use(async (rawConfig) => {
  const config = rawConfig as CudxAxiosRequestConfig
  const headers = AxiosHeaders.from(config.headers)
  const token = getAccessToken()
  if (token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`)
  }
  if (!headers.has('Accept-Language')) {
    headers.set('Accept-Language', getCurrentLocale())
  }

  const rawEncryptFields = headers.get(ENCRYPT_FIELDS_HEADER)
  const encryptFieldsValue =
    typeof rawEncryptFields === 'string'
      ? rawEncryptFields.trim()
      : Array.isArray(rawEncryptFields)
        ? rawEncryptFields.join(',').trim()
        : ''

  if (encryptFieldsValue && config.data !== undefined && config.data !== null) {
    const fieldPaths = parseEncryptFieldPaths(encryptFieldsValue)
    if (fieldPaths.length > 0) {
      if (config._plainData === undefined) {
        config._plainData = config.data
      }
      config._encryptFieldsHeader = encryptFieldsValue
      const encrypted = await encryptJsonPayloadFields(config._plainData, fieldPaths)
      if (encrypted.encryptedCount > 0 && encrypted.kid) {
        config.data = encrypted.data
        headers.set(ENCRYPT_FIELDS_HEADER, fieldPaths.join(','))
        headers.set(ENCRYPT_KEY_ID_HEADER, encrypted.kid)
        headers.set(ENCRYPT_ALG_HEADER, encrypted.algorithm || 'RSA-OAEP-256')
      } else {
        // 声明的字段本次未传值或为空串时，移除加密协议头以跳过网关解密开销
        headers.delete(ENCRYPT_FIELDS_HEADER)
        headers.delete(ENCRYPT_KEY_ID_HEADER)
        headers.delete(ENCRYPT_ALG_HEADER)
      }
    }
  }

  config.headers = headers
  return config
})

httpClient.interceptors.response.use(
  (response) => {
    syncRefreshedTokenFromHeaders(getHeaderString(response.headers, 'X-Refresh-Token'))
    return response
  },
  async (error: unknown) => {
    if (!axios.isAxiosError(error)) {
      if (error instanceof ApiError) {
        return Promise.reject(error)
      }
      const message =
        // 请求处理失败，请稍后重试
        error instanceof Error ? error.message : i18n.global.t('common.httpError.requestProcessFailed')
      return Promise.reject(handleApiError(new ApiError(message, 500, 500, 'SERVER')))
    }

    const axiosErr = error as AxiosError<Partial<ApiResponse<unknown>>>
    const config = (axiosErr.config || {}) as CudxAxiosRequestConfig
    const url = config.url || ''

    if (axios.isCancel(axiosErr) || axiosErr.code === 'ERR_CANCELED') {
      return Promise.reject(
        // 请求已取消
        new ApiError(i18n.global.t('common.httpError.canceled'), 0, 0, 'ABORT', undefined, url)
      )
    }

    const res = axiosErr.response

    // 网关重启或密钥轮换导致 400 + X-Crypto-Key-Invalid：清缓存拉新公钥后自动重试一次
    if (
      res?.status === 400 &&
      getHeaderString(res.headers, CRYPTO_KEY_INVALID_HEADER) === 'true' &&
      !config._cryptoRetried &&
      config._plainData !== undefined &&
      config._encryptFieldsHeader
    ) {
      invalidatePublicKeyCache()
      const retryHeaders = AxiosHeaders.from(config.headers)
      retryHeaders.set(ENCRYPT_FIELDS_HEADER, config._encryptFieldsHeader)
      retryHeaders.delete(ENCRYPT_KEY_ID_HEADER)
      retryHeaders.delete(ENCRYPT_ALG_HEADER)
      config.headers = retryHeaders
      config.data = config._plainData
      config._cryptoRetried = true
      return httpClient.request(config)
    }

    // 401 单飞无感续期并自动重试一次
    if (res?.status === 401 && canAttemptSilentRefresh(url, config)) {
      const newToken = await tryRefreshOAuth2Token()
      if (newToken) {
        const retryHeaders = AxiosHeaders.from(config.headers)
        retryHeaders.set('Authorization', `Bearer ${newToken}`)
        config.headers = retryHeaders
        config._retried = true
        return httpClient.request(config)
      }
      notifyUnauthorized()
    } else if (res?.status === 401 && !config.skipAuthRedirect && !url.startsWith('/api/v1/auth/login')) {
      notifyUnauthorized()
    }

    // 超时或网络连接异常
    if (!res) {
      if (axiosErr.code === 'ECONNABORTED' || axiosErr.code === 'ETIMEDOUT') {
        return Promise.reject(
          handleApiError(
            new ApiError(
              // 请求超时，请稍后重试
              config.errorMessage || i18n.global.t('common.httpError.timeout'),
              408,
              408,
              'TIMEOUT',
              undefined,
              url
            ),
            { silent: config.silent }
          )
        )
      }
      return Promise.reject(
        handleApiError(
          new ApiError(
            // 网络连接异常，请检查网络或服务状态
            config.errorMessage || i18n.global.t('common.httpError.network'),
            0,
            0,
            'NETWORK',
            undefined,
            url
          ),
          { silent: config.silent }
        )
      )
    }

    const traceId = getHeaderString(res.headers, 'X-Trace-Id')
    const json = await extractErrorPayload(res.data)
    const code = typeof json?.code === 'number' ? json.code : res.status
    const messageCode = typeof json?.messageCode === 'string' && json.messageCode.trim()
      ? json.messageCode.trim()
      : undefined
    const message =
      (typeof json?.message === 'string' && json.message.trim()) ||
      resolveHttpErrorMessage(res.status, config.errorMessage)
    const kind = resolveErrorKind(res.status, code)
    return Promise.reject(
      handleApiError(new ApiError(message, code, res.status, kind, traceId, url, messageCode), {
        silent: config.silent
      })
    )
  }
)

async function extractErrorPayload(data: unknown): Promise<Partial<ApiResponse<unknown>> | null> {
  if (!data) return null
  if (data instanceof Blob) {
    try {
      const text = await data.text()
      return JSON.parse(text) as Partial<ApiResponse<unknown>>
    } catch {
      return null
    }
  }
  if (typeof data === 'string') {
    try {
      return JSON.parse(data) as Partial<ApiResponse<unknown>>
    } catch {
      return null
    }
  }
  if (typeof data === 'object') {
    return data as Partial<ApiResponse<unknown>>
  }
  return null
}

function normalizeHeaders(extra?: HeadersInit): Record<string, string> {
  const headers: Record<string, string> = {}
  if (!extra) return headers
  if (extra instanceof Headers) {
    extra.forEach((v, k) => {
      headers[k] = v
    })
  } else if (Array.isArray(extra)) {
    for (const [k, v] of extra) headers[k] = v
  } else {
    Object.assign(headers, extra)
  }
  return headers
}

/**
 * 统一底层 fetch 调度器（供 SSE 流式对话与直传等需要原生 ReadableStream 的场景复用）。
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
        new ApiError(
          // 请求超时，请稍后重试
          errorMessage || i18n.global.t('common.httpError.timeout'),
          408,
          408,
          'TIMEOUT',
          undefined,
          url
        ),
        { silent }
      )
    }
    if (isAbortError(err)) {
      // 请求已取消
      throw new ApiError(i18n.global.t('common.httpError.canceled'), 0, 0, 'ABORT', undefined, url)
    }
    throw handleApiError(
      new ApiError(
        // 网络连接异常，请检查网络或服务状态
        errorMessage || i18n.global.t('common.httpError.network'),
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

  syncRefreshedTokenFromHeaders(res.headers.get('X-Refresh-Token') || undefined)

  if (res.status === 401 && canAttemptSilentRefresh(url, { skipAuthRedirect, _retried })) {
    const newToken = await tryRefreshOAuth2Token()
    if (newToken) {
      const normalized = normalizeHeaders(fetchInit.headers)
      delete normalized.Authorization
      delete normalized.authorization
      const retryHeaders = buildAuthHeaders(normalized)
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
 * 解析失败响应体并抛出已统一处理的 ApiError（供 SSE 流式请求复用）。
 */
export async function throwHttpError(
  res: Response,
  url: string,
  options?: Pick<RequestOptions, 'silent' | 'errorMessage'>
): Promise<never> {
  const traceId = extractTraceIdFromResponse(res)
  let json: Partial<ApiResponse<unknown>> | null = null
  try {
    json = (await res.json()) as Partial<ApiResponse<unknown>>
  } catch {
    // 非 JSON 响应兜底
  }
  const code = typeof json?.code === 'number' ? json.code : res.status
  const messageCode = typeof json?.messageCode === 'string' && json.messageCode.trim()
    ? json.messageCode.trim()
    : undefined
  const message =
    (typeof json?.message === 'string' && json.message.trim()) ||
    resolveHttpErrorMessage(res.status, options?.errorMessage)
  const kind = resolveErrorKind(res.status, code)
  throw handleApiError(new ApiError(message, code, res.status, kind, traceId, url, messageCode), {
    silent: options?.silent
  })
}

function unwrapApiResponse<T>(
  res: AxiosResponse<ApiResponse<T>>,
  url: string,
  options?: Pick<RequestOptions, 'silent' | 'errorMessage'>
): T {
  const traceId = getHeaderString(res.headers, 'X-Trace-Id')
  const json = res.data
  if (!json || json.code !== 0) {
    const code = typeof json?.code === 'number' ? json.code : res.status
    const messageCode = typeof json?.messageCode === 'string' && json.messageCode.trim()
      ? json.messageCode.trim()
      : undefined
    const message =
      (typeof json?.message === 'string' && json.message.trim()) ||
      resolveHttpErrorMessage(res.status, options?.errorMessage)
    const kind = resolveErrorKind(res.status, code)
    throw handleApiError(new ApiError(message, code, res.status, kind, traceId, url, messageCode), {
      silent: options?.silent
    })
  }
  return json.data
}

/**
 * 统一 JSON API 请求入口（基于全局 {@link httpClient} Axios 实例，自动支持加密拦截器与双 Token 无感续期）。
 */
export async function request<T>(url: string, options?: RequestOptions): Promise<T> {
  const { silent, timeoutMs = DEFAULT_TIMEOUT_MS, errorMessage, skipAuthRedirect, signal, method, body, headers, params } =
    options || {}

  const res = await httpClient.request<ApiResponse<T>>({
    url,
    method: (method || 'GET').toUpperCase(),
    params,
    data: body,
    timeout: timeoutMs,
    signal: signal ?? undefined,
    headers: {
      'Content-Type': 'application/json',
      ...normalizeHeaders(headers)
    },
    silent,
    errorMessage,
    skipAuthRedirect
  } as CudxAxiosRequestConfig)

  return unwrapApiResponse<T>(res, url, { silent, errorMessage })
}

export async function uploadFormData<T>(
  url: string,
  form: FormData,
  options?: RequestOptions
): Promise<T> {
  const { silent, timeoutMs = 0, errorMessage = '文件上传失败，请稍后重试', skipAuthRedirect, signal, headers } =
    options || {}

  const res = await httpClient.request<ApiResponse<T>>({
    url,
    method: 'POST',
    data: form,
    timeout: timeoutMs,
    signal: signal ?? undefined,
    headers: normalizeHeaders(headers),
    silent,
    errorMessage,
    skipAuthRedirect
  } as CudxAxiosRequestConfig)

  return unwrapApiResponse<T>(res, url, { silent, errorMessage })
}

export async function downloadFile(
  url: string,
  fallbackName: string,
  options?: RequestOptions
): Promise<void> {
  const { silent, timeoutMs = 0, errorMessage = '文件导出失败，请稍后重试', skipAuthRedirect, signal, headers } =
    options || {}

  const res = await httpClient.request<Blob>({
    url,
    method: 'GET',
    responseType: 'blob',
    timeout: timeoutMs,
    signal: signal ?? undefined,
    headers: normalizeHeaders(headers),
    silent,
    errorMessage,
    skipAuthRedirect
  } as CudxAxiosRequestConfig)

  const disposition = getHeaderString(res.headers, 'Content-Disposition') || ''
  const match = disposition.match(/filename\*?=(?:UTF-8'')?"?([^";]+)"?/i)
  const filename = match ? decodeURIComponent(match[1]) : fallbackName
  const blobUrl = URL.createObjectURL(res.data)
  const link = document.createElement('a')
  link.href = blobUrl
  link.download = filename
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(blobUrl)
}

export interface FileBlobResult {
  blob: Blob
  contentType: string
  filename?: string
}

/**
 * 通过全局鉴权 Axios 实例拉取二进制文件流（用于在线预览，支持 AbortSignal 取消与双 Token 无感续期）。
 */
export async function fetchFileBlob(
  url: string,
  options?: RequestOptions
): Promise<FileBlobResult> {
  const { silent, timeoutMs = 60_000, errorMessage = '加载文件内容失败，请稍后重试', skipAuthRedirect, signal, headers } =
    options || {}

  const res = await httpClient.request<Blob>({
    url,
    method: 'GET',
    responseType: 'blob',
    timeout: timeoutMs,
    signal: signal ?? undefined,
    headers: normalizeHeaders(headers),
    silent,
    errorMessage,
    skipAuthRedirect
  } as CudxAxiosRequestConfig)

  const contentType = getHeaderString(res.headers, 'Content-Type') || res.data.type || 'application/octet-stream'
  const disposition = getHeaderString(res.headers, 'Content-Disposition') || ''
  const match = disposition.match(/filename\*?=(?:UTF-8'')?"?([^";]+)"?/i)
  const filename = match ? decodeURIComponent(match[1]) : undefined
  return {
    blob: res.data,
    contentType,
    filename
  }
}
