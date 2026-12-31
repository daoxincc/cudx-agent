import { createPinia, setActivePinia } from 'pinia'
import { describe, expect, it } from 'vitest'
import { useAuthStore } from '@/stores/auth'
import { canUseJobHandler } from '../handlerAccess'

describe('租户日志清理任务权限', () => {
  it('权限和数据范围必须同时满足，切换账号后立即重新判断', () => {
    setActivePinia(createPinia())
    const auth = useAuthStore()
    expect(canUseJobHandler('demoHandler')).toBe(true)
    expect(canUseJobHandler('jobLogCleanJob')).toBe(false)
    auth.$patch({ currentUser: { isAdmin: true, permissions: [], dataScope: 'ALL' } })
    expect(canUseJobHandler(' jobLogCleanJob ')).toBe(false)
    auth.$patch({ currentUser: { isAdmin: false, permissions: ['job:log:clean'], dataScope: 'ORG' } })
    expect(canUseJobHandler('jobLogCleanJob')).toBe(false)
    auth.$patch({ currentUser: { dataScope: 'ALL' } })
    expect(canUseJobHandler('jobLogCleanJob')).toBe(true)
  })
})
