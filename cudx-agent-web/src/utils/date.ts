/**
 * 全局日期时间格式化工具。
 * <p>
 * 统一处理后端 ISO-8601（含时区偏移 / UTC Z）、时间戳与 Date 对象，按浏览器本地时区输出。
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
