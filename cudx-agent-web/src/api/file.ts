import {
  downloadFile as httpDownloadFile,
  request,
  uploadFormData,
  type PageResult
} from '../utils/http'

export type FileAccessLevel = 'PRIVATE' | 'PUBLIC'
export type FileUploadStatus = 'UPLOADING' | 'READY'

export interface FileObjectItem {
  id: string
  tenantId: string
  bucketName: string
  objectKey: string
  originalName: string
  extension: string
  contentType: string
  sizeBytes: number
  sha256?: string | null
  bizType: string
  bizId?: string | null
  accessLevel: FileAccessLevel
  uploadStatus: FileUploadStatus
  uploaderId?: string | null
  uploaderName?: string | null
  remark?: string | null
  publicUrl?: string | null
  createdAt: string
  updatedAt: string
}

export interface FileListParams {
  keyword?: string
  bizType?: string
  bizId?: string
  accessLevel?: FileAccessLevel | ''
  page?: number
  pageSize?: number
}

export interface FileUploadOptions {
  bizType?: string
  bizId?: string
  accessLevel?: FileAccessLevel
  remark?: string
}

export interface PresignUploadPayload {
  originalName: string
  contentType?: string
  sizeBytes?: number
  bizType?: string
  bizId?: string
  accessLevel?: FileAccessLevel
  sha256?: string
  remark?: string
}

export interface PresignUploadResult {
  fileId: string
  bucketName: string
  objectKey: string
  uploadUrl?: string | null
  expirySeconds: number
  instantHit: boolean
  file?: FileObjectItem | null
}

export interface PresignDownloadResult {
  fileId: string
  originalName: string
  downloadUrl: string
  expirySeconds: number
}

/**
 * 计算浏览器 File 对象的 SHA-256 十六进制摘要（用于预签名秒传；非安全上下文回退为 undefined）。
 */
async function computeFileSha256(file: File): Promise<string | undefined> {
  if (typeof crypto === 'undefined' || !crypto.subtle) {
    return undefined
  }
  try {
    const buffer = await file.arrayBuffer()
    const hashBuffer = await crypto.subtle.digest('SHA-256', buffer)
    return Array.from(new Uint8Array(hashBuffer))
      .map((b) => b.toString(16).padStart(2, '0'))
      .join('')
  } catch {
    return undefined
  }
}

export const fileApi = {
  /** 分页检索当前租户下的文件列表 */
  listFiles(params?: FileListParams) {
    const qs = new URLSearchParams()
    if (params?.keyword?.trim()) qs.set('keyword', params.keyword.trim())
    if (params?.bizType) qs.set('bizType', params.bizType)
    if (params?.bizId?.trim()) qs.set('bizId', params.bizId.trim())
    if (params?.accessLevel) qs.set('accessLevel', params.accessLevel)
    if (params?.page) qs.set('page', String(params.page))
    if (params?.pageSize) qs.set('pageSize', String(params.pageSize))
    const query = qs.toString()
    return request<PageResult<FileObjectItem>>(`/api/v1/files${query ? `?${query}` : ''}`)
  },

  /** 服务端中转上传文件至 MinIO */
  uploadFile(file: File, options?: FileUploadOptions) {
    const form = new FormData()
    form.append('file', file)
    if (options?.bizType) form.append('bizType', options.bizType)
    if (options?.bizId) form.append('bizId', options.bizId)
    if (options?.accessLevel) form.append('accessLevel', options.accessLevel)
    if (options?.remark) form.append('remark', options.remark)
    return uploadFormData<FileObjectItem>('/api/v1/files/upload', form)
  },

  /** 申请 MinIO 预签名 PUT 直传地址 */
  createPresignedUpload(payload: PresignUploadPayload) {
    return request<PresignUploadResult>('/api/v1/files/presign/upload', {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  },

  /** 确认前端预签名直传完成 */
  confirmPresignedUpload(id: string) {
    return request<FileObjectItem>(`/api/v1/files/${id}/confirm`, {
      method: 'POST'
    })
  },

  /**
   * 一站式预签名直传：计算 SHA-256（支持秒传） -> 申请预签名 URL -> 直传 MinIO -> 确认元数据。
   */
  async uploadViaPresign(file: File, options?: FileUploadOptions): Promise<FileObjectItem> {
    const sha256 = await computeFileSha256(file)
    const presign = await this.createPresignedUpload({
      originalName: file.name,
      contentType: file.type || 'application/octet-stream',
      sizeBytes: file.size,
      bizType: options?.bizType,
      bizId: options?.bizId,
      accessLevel: options?.accessLevel,
      sha256,
      remark: options?.remark
    })

    if (presign.instantHit && presign.file) {
      return presign.file
    }

    if (!presign.uploadUrl) {
      throw new Error('未获取到有效的对象存储直传地址')
    }

    const putRes = await fetch(presign.uploadUrl, {
      method: 'PUT',
      headers: {
        'Content-Type': file.type || 'application/octet-stream'
      },
      body: file
    })
    if (!putRes.ok) {
      throw new Error(`对象存储直传失败（HTTP ${putRes.status}）`)
    }

    return this.confirmPresignedUpload(presign.fileId)
  },

  /** 获取临时 GET 预签名下载/预览链接 */
  getPresignedDownloadUrl(id: string, expirySeconds?: number) {
    const qs = expirySeconds ? `?expirySeconds=${expirySeconds}` : ''
    return request<PresignDownloadResult>(`/api/v1/files/${id}/presign-download${qs}`)
  },

  /** 通过网关流式下载文件 */
  downloadFile(id: string, fallbackName: string) {
    return httpDownloadFile(`/api/v1/files/${id}/download`, fallbackName)
  },

  /** 删除文件 */
  deleteFile(id: string) {
    return request<void>(`/api/v1/files/${id}`, {
      method: 'DELETE'
    })
  }
}
