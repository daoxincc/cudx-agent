import { useAuthStore } from '@/stores/auth'

/** 内置清理任务会处理整个租户的日志，普通任务不额外限制。 */
export function canUseJobHandler(name: string): boolean {
  if (name.trim() !== 'jobLogCleanJob') return true
  const auth = useAuthStore()
  return auth.hasPermission('job:log:clean') && (auth.isAdmin || auth.dataScope === 'ALL')
}
