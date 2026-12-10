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

export class ApiError extends Error {
  readonly code: number
  readonly status: number

  constructor(message: string, code: number, status: number) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.status = status
  }
}

const TOKEN_STORAGE_KEY = 'cudx_access_token'
let unauthorizedHandler: (() => void) | null = null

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

export function setUnauthorizedHandler(fn: (() => void) | null) {
  unauthorizedHandler = fn
}

export function notifyUnauthorized() {
  setAccessToken(null)
  unauthorizedHandler?.()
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

export async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    ...init,
    headers: buildAuthHeaders({
      'Content-Type': 'application/json',
      ...(init?.headers as Record<string, string> | undefined)
    })
  })
  if (res.status === 401 && !url.startsWith('/api/v1/auth/login')) {
    notifyUnauthorized()
  }
  const refreshedToken = res.headers.get('X-Refresh-Token')
  if (refreshedToken) {
    setAccessToken(refreshedToken)
  }
  let json: ApiResponse<T> | null = null
  try {
    json = (await res.json()) as ApiResponse<T>
  } catch {
    // 非 JSON 响应兜底
  }
  if (!res.ok || !json || json.code !== 0) {
    throw new ApiError(json?.message || `HTTP ${res.status}`, json?.code ?? res.status, res.status)
  }
  return json.data
}

export async function uploadFormData<T>(url: string, form: FormData): Promise<T> {
  const res = await fetch(url, {
    method: 'POST',
    headers: buildAuthHeaders(),
    body: form
  })
  if (res.status === 401) {
    notifyUnauthorized()
  }
  let json: ApiResponse<T> | null = null
  try {
    json = (await res.json()) as ApiResponse<T>
  } catch {
    // 非 JSON 响应兜底
  }
  if (!res.ok || !json || json.code !== 0) {
    throw new ApiError(json?.message || `Upload failed: HTTP ${res.status}`, json?.code ?? res.status, res.status)
  }
  return json.data
}
