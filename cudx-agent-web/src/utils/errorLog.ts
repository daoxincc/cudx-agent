/**
 * 前端统一异常日志与安全降级工具。
 * <p>
 * 用于替代无日志的静默 catch，确保降级不阻塞主流程的同时，在控制台保留清晰的模块标识与错误堆栈以便排查。
 */

/**
 * 判断异常是否属于用户主动取消交互（如 ElMessageBox 的 cancel / close）。
 */
export function isUserCancelError(err: unknown): boolean {
  return err === 'cancel' || err === 'close'
}

/**
 * 记录可恢复降级场景的警告日志（如辅助下拉加载失败、本地存储不可用、脏 JSON 兜底等）。
 */
export function logWarn(scope: string, message: string, err?: unknown): void {
  if (err !== undefined) {
    console.warn(`[${scope}] ${message}`, err)
  } else {
    console.warn(`[${scope}] ${message}`)
  }
}

/**
 * 记录关键链路失败的错误日志（如鉴权初始化、Token 刷新、SSE 异常等）。
 */
export function logError(scope: string, message: string, err?: unknown): void {
  if (err !== undefined) {
    console.error(`[${scope}] ${message}`, err)
  } else {
    console.error(`[${scope}] ${message}`)
  }
}

/**
 * 为辅助请求提供带日志记录的安全降级兜底，替代裸 `.catch(() => fallback)`。
 */
export function withFallback<T>(promise: Promise<T>, fallback: T, scope: string, message = '请求失败，已降级使用默认值'): Promise<T> {
  return promise.catch((err: unknown) => {
    logWarn(scope, message, err)
    return fallback
  })
}
