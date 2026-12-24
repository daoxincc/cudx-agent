/**
 * 全局日期时间与耗时格式化工具（零外部重依赖）。
 * <p>
 * 统一处理后端 ISO-8601（含时区偏移 / UTC Z）、时间戳与 Date 对象，按浏览器本地时区输出，
 * 并提供面向系统节点与人工节点的自适应人类可读耗时格式化能力。
 */

export type DateInput = string | number | Date | null | undefined

function toValidDate(val: DateInput): Date | null {
  if (val === null || val === undefined || val === '') {
    return null
  }
  const date = val instanceof Date ? val : new Date(val)
  return Number.isNaN(date.getTime()) ? null : date
}

function pad2(n: number): string {
  return String(n).padStart(2, '0')
}

/**
 * 解析日期输入为毫秒时间戳；无效输入返回 null。
 */
export function parseDateMs(val: DateInput): number | null {
  const date = toValidDate(val)
  return date ? date.getTime() : null
}

/**
 * 格式化为完整日期时间：`YYYY-MM-DD HH:mm:ss`
 */
export function formatDateTime(val: DateInput, fallback = '-'): string {
  if (val === null || val === undefined || val === '') {
    return fallback
  }
  const date = toValidDate(val)
  if (!date) {
    return typeof val === 'string' ? val.replace('T', ' ').slice(0, 19) : fallback
  }
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(date.getHours())}:${pad2(date.getMinutes())}:${pad2(date.getSeconds())}`
}

/**
 * 格式化为日期：`YYYY-MM-DD`
 */
export function formatDate(val: DateInput, fallback = '-'): string {
  if (val === null || val === undefined || val === '') {
    return fallback
  }
  const date = toValidDate(val)
  if (!date) {
    return typeof val === 'string' ? val.slice(0, 10) : fallback
  }
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`
}

/**
 * 格式化为时间：`HH:mm:ss`
 */
export function formatTimeOnly(val: DateInput, fallback = '-'): string {
  if (val === null || val === undefined || val === '') {
    return fallback
  }
  const date = toValidDate(val)
  if (!date) {
    return fallback
  }
  return `${pad2(date.getHours())}:${pad2(date.getMinutes())}:${pad2(date.getSeconds())}`
}

/**
 * 格式化起止时间区间：
 * - 无结束时间时输出：`YYYY-MM-DD HH:mm:ss ~ 进行中`
 * - 起止同秒时输出单点：`YYYY-MM-DD HH:mm:ss`
 * - 同日不同秒输出：`YYYY-MM-DD HH:mm:ss ~ HH:mm:ss`
 * - 跨日输出：`YYYY-MM-DD HH:mm:ss ~ YYYY-MM-DD HH:mm:ss`
 */
export function formatTimeRange(
  start: DateInput,
  end: DateInput,
  options?: { ongoingLabel?: string; fallback?: string }
): string {
  const fallback = options?.fallback ?? '-'
  const ongoingLabel = options?.ongoingLabel ?? '进行中'
  const startText = formatDateTime(start, '')
  if (!startText) {
    return fallback
  }
  if (end === null || end === undefined || end === '') {
    return `${startText} ~ ${ongoingLabel}`
  }
  const endText = formatDateTime(end, '')
  if (!endText) {
    return `${startText} ~ ${ongoingLabel}`
  }
  if (startText === endText) {
    return startText
  }
  if (startText.slice(0, 10) === endText.slice(0, 10)) {
    return `${startText} ~ ${endText.slice(11)}`
  }
  return `${startText} ~ ${endText}`
}

function formatSecondsComposite(totalSeconds: number): string {
  const days = Math.floor(totalSeconds / 86400)
  const hours = Math.floor((totalSeconds % 86400) / 3600)
  const minutes = Math.floor((totalSeconds % 3600) / 60)
  const seconds = totalSeconds % 60

  if (days > 0) {
    if (hours > 0) return `${days}天${hours}小时`
    if (minutes > 0) return `${days}天${minutes}分`
    return `${days}天`
  }
  if (hours > 0) {
    if (minutes > 0) return `${hours}小时${minutes}分`
    if (seconds > 0) return `${hours}小时${seconds}秒`
    return `${hours}小时`
  }
  if (minutes > 0) {
    return seconds > 0 ? `${minutes}分${seconds}秒` : `${minutes}分`
  }
  return `${seconds}秒`
}

/**
 * 按数值大小自动格式化耗时：
 * - `< 1000ms`：保留毫秒（如 `52ms`，适合系统自动节点）
 * - `1s ~ <60s`：转为秒并保留至多 1 位小数（如 `45.2秒`、`12秒`）
 * - `>= 60s`：转为人类可读复合单位（如 `1分38秒`、`1小时5分`、`2天3小时`）
 */
export function formatDuration(ms: number | null | undefined, fallback = '-'): string {
  if (ms === null || ms === undefined || !Number.isFinite(ms) || ms < 0) {
    return fallback
  }
  if (ms < 1000) {
    return `${Math.round(ms)}ms`
  }
  if (ms < 60_000) {
    const roundedTenths = Math.round(ms / 100) / 10
    if (roundedTenths >= 60) {
      return '1分'
    }
    return `${Number.isInteger(roundedTenths) ? roundedTenths : roundedTenths.toFixed(1)}秒`
  }
  return formatSecondsComposite(Math.round(ms / 1000))
}

/**
 * 格式化进行中节点的实时等待时长（秒级粒度，避免毫秒抖动）：
 * - `< 1000ms`：`不足1秒`
 * - `>= 1000ms`：`12秒`、`1分38秒`、`1小时5分`
 */
export function formatWaitDuration(ms: number | null | undefined): string {
  if (ms === null || ms === undefined || !Number.isFinite(ms) || ms < 1000) {
    return '不足1秒'
  }
  return formatSecondsComposite(Math.floor(ms / 1000))
}
