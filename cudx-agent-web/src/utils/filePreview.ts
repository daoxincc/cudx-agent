import type { FileObjectItem } from '@/api/file'

export type FilePreviewKind =
  | 'image'
  | 'pdf'
  | 'markdown'
  | 'docx'
  | 'xlsx'
  | 'csv'
  | 'json'
  | 'text'
  | 'audio'
  | 'video'
  | 'unsupported'

export interface FilePreviewTarget {
  /** 文件服务主键 ID（必填，用于拉取预览流与下载） */
  fileId: string
  /** 展示文件名 */
  fileName: string
  /** 文件扩展名（不含点号，可选） */
  extension?: string | null
  /** MIME 类型（可选） */
  contentType?: string | null
  /** 文件字节数（可选） */
  sizeBytes?: number | null
  /** 公开访问地址（仅 PUBLIC 文件存在） */
  publicUrl?: string | null
  /** 可选扩展元信息（文件管理中心传入） */
  bucketName?: string | null
  objectKey?: string | null
  sha256?: string | null
}

export interface TabularPreviewSheet {
  name: string
  columns: { key: string; label: string }[]
  rows: Record<string, string>[]
  totalRows: number
  truncated: boolean
}

const IMAGE_EXTS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'svg', 'ico', 'avif'])
const MARKDOWN_EXTS = new Set(['md', 'markdown', 'mdx'])
const TEXT_EXTS = new Set([
  'txt',
  'log',
  'xml',
  'yaml',
  'yml',
  'html',
  'htm',
  'css',
  'scss',
  'less',
  'js',
  'jsx',
  'ts',
  'tsx',
  'vue',
  'java',
  'py',
  'go',
  'rs',
  'sql',
  'sh',
  'bash',
  'ps1',
  'ini',
  'conf',
  'properties',
  'toml',
  'env'
])
const AUDIO_EXTS = new Set(['mp3', 'wav', 'ogg', 'm4a', 'aac', 'flac'])
const VIDEO_EXTS = new Set(['mp4', 'webm', 'ogv', 'mov'])

/** 各类预览模式的安全体积上限（字节），避免浏览器主线程卡顿 */
export const PREVIEW_SIZE_LIMITS: Record<Exclude<FilePreviewKind, 'unsupported'>, number> = {
  image: 30 * 1024 * 1024,
  pdf: 50 * 1024 * 1024,
  markdown: 5 * 1024 * 1024,
  docx: 25 * 1024 * 1024,
  xlsx: 20 * 1024 * 1024,
  csv: 5 * 1024 * 1024,
  json: 5 * 1024 * 1024,
  text: 5 * 1024 * 1024,
  audio: 50 * 1024 * 1024,
  video: 100 * 1024 * 1024
}

/** 表格预览默认最大渲染行数 */
export const MAX_TABLE_PREVIEW_ROWS = 500
/** 文本/代码预览默认最大展示字符数 */
export const MAX_TEXT_PREVIEW_CHARS = 300_000

/**
 * 将 {@link FileObjectItem} 转换为标准预览目标对象。
 */
export function fromFileObjectItem(item: FileObjectItem): FilePreviewTarget {
  return {
    fileId: item.id,
    fileName: item.originalName,
    extension: item.extension,
    contentType: item.contentType,
    sizeBytes: item.sizeBytes,
    publicUrl: item.publicUrl,
    bucketName: item.bucketName,
    objectKey: item.objectKey,
    sha256: item.sha256
  }
}

/**
 * 提取小写扩展名（不含点号）。
 */
export function extractFileExtension(fileName?: string | null, explicitExt?: string | null): string {
  const cleanExplicit = (explicitExt || '').trim().replace(/^\./, '').toLowerCase()
  if (cleanExplicit) return cleanExplicit
  const name = (fileName || '').trim()
  const dot = name.lastIndexOf('.')
  if (dot < 0 || dot >= name.length - 1) return ''
  return name.slice(dot + 1).toLowerCase()
}

/**
 * 根据文件名后缀与 MIME 类型判定在线预览渲染策略。
 */
export function resolveFilePreviewKind(
  fileName?: string | null,
  contentType?: string | null,
  explicitExt?: string | null
): FilePreviewKind {
  const ext = extractFileExtension(fileName, explicitExt)
  const mime = (contentType || '').split(';')[0].trim().toLowerCase()

  if (IMAGE_EXTS.has(ext) || mime.startsWith('image/')) return 'image'
  if (ext === 'pdf' || mime === 'application/pdf') return 'pdf'
  if (ext === 'docx' || mime === 'application/vnd.openxmlformats-officedocument.wordprocessingml.document') {
    return 'docx'
  }
  if (ext === 'xlsx' || mime === 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet') {
    return 'xlsx'
  }
  if (MARKDOWN_EXTS.has(ext) || mime === 'text/markdown') return 'markdown'
  if (ext === 'csv' || mime === 'text/csv') return 'csv'
  if (ext === 'json' || mime === 'application/json') return 'json'
  if (AUDIO_EXTS.has(ext) || mime.startsWith('audio/')) return 'audio'
  if (VIDEO_EXTS.has(ext) || mime.startsWith('video/')) return 'video'
  if (TEXT_EXTS.has(ext) || mime.startsWith('text/') || mime === 'application/xml') return 'text'
  return 'unsupported'
}

/**
 * 格式化文件体积为可读字符串。
 */
export function formatFileBytes(bytes?: number | null): string {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  const idx = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1)
  const value = bytes / Math.pow(1024, idx)
  return `${value >= 100 || idx === 0 ? value.toFixed(0) : value.toFixed(2)} ${units[idx]}`
}

/**
 * 美化 JSON 字符串；若内容非合法 JSON 则返回原始文本并标记失败。
 */
export function formatJsonPretty(raw: string): { formatted: string; valid: boolean } {
  try {
    const parsed = JSON.parse(raw)
    return { formatted: JSON.stringify(parsed, null, 2), valid: true }
  } catch {
    return { formatted: raw, valid: false }
  }
}

/**
 * 解析 RFC 4180 CSV 文本为二维字符串矩阵（支持双引号字段、转义双引号与字段内换行）。
 */
export function parseCsvMatrix(text: string): string[][] {
  const input = text.replace(/^\uFEFF/, '')
  const rows: string[][] = []
  let row: string[] = []
  let field = ''
  let inQuotes = false

  for (let i = 0; i < input.length; i++) {
    const ch = input[i]
    if (inQuotes) {
      if (ch === '"') {
        if (input[i + 1] === '"') {
          field += '"'
          i++
        } else {
          inQuotes = false
        }
      } else {
        field += ch
      }
    } else if (ch === '"') {
      inQuotes = true
    } else if (ch === ',') {
      row.push(field)
      field = ''
    } else if (ch === '\r') {
      if (input[i + 1] === '\n') i++
      row.push(field)
      rows.push(row)
      row = []
      field = ''
    } else if (ch === '\n') {
      row.push(field)
      rows.push(row)
      row = []
      field = ''
    } else {
      field += ch
    }
  }

  if (field.length > 0 || row.length > 0) {
    row.push(field)
    rows.push(row)
  }

  return rows.filter((r) => r.some((cell) => cell.trim() !== ''))
}

/**
 * 格式化电子表格单元格值为人类可读文本。
 */
export function formatSpreadsheetCell(value: unknown): string {
  if (value === null || value === undefined) return ''
  if (value instanceof Date) {
    if (Number.isNaN(value.getTime())) return ''
    const pad = (n: number) => String(n).padStart(2, '0')
    const y = value.getFullYear()
    const m = pad(value.getMonth() + 1)
    const d = pad(value.getDate())
    const hh = pad(value.getHours())
    const mm = pad(value.getMinutes())
    const ss = pad(value.getSeconds())
    return hh === '00' && mm === '00' && ss === '00' ? `${y}-${m}-${d}` : `${y}-${m}-${d} ${hh}:${mm}:${ss}`
  }
  if (typeof value === 'boolean') return value ? 'TRUE' : 'FALSE'
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value)
    } catch {
      return String(value)
    }
  }
  return String(value)
}

/**
 * 将二维矩阵（CSV 或 XLSX 工作表）构建为 Element Plus 表格数据结构。
 */
export function buildTabularSheet(
  name: string,
  matrix: unknown[][],
  maxRows: number = MAX_TABLE_PREVIEW_ROWS
): TabularPreviewSheet {
  if (!matrix || matrix.length === 0) {
    return { name, columns: [], rows: [], totalRows: 0, truncated: false }
  }

  const maxCols = matrix.reduce((acc, r) => Math.max(acc, Array.isArray(r) ? r.length : 0), 0)
  if (maxCols === 0) {
    return { name, columns: [], rows: [], totalRows: 0, truncated: false }
  }

  const headerRow = matrix[0] || []
  const columns = Array.from({ length: maxCols }, (_, idx) => {
    const rawHeader = formatSpreadsheetCell(headerRow[idx]).trim()
    return {
      key: `c_${idx}`,
      label: rawHeader || `列 ${idx + 1}`
    }
  })

  const dataRows = matrix.slice(1)
  const totalRows = dataRows.length
  const truncated = totalRows > maxRows
  const visibleSlice = truncated ? dataRows.slice(0, maxRows) : dataRows

  const rows = visibleSlice.map((r) => {
    const record: Record<string, string> = {}
    for (let idx = 0; idx < maxCols; idx++) {
      record[`c_${idx}`] = formatSpreadsheetCell(r?.[idx])
    }
    return record
  })

  return { name, columns, rows, totalRows, truncated }
}
