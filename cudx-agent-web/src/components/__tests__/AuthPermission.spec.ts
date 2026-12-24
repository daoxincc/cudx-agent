import { beforeEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import AuthPermission from '@/components/AuthPermission.vue'
import { useAuthStore } from '@/stores/auth'
import type { UserProfile } from '@/api/client'

function setPermissions(permissions: string[]) {
  const store = useAuthStore()
  store.setUserSession({
    id: 'u-1',
    username: 'tester',
    nickname: '测试账号',
    roles: ['USER'],
    isAdmin: false,
    permissions,
    menus: []
  } as unknown as UserProfile)
}

describe('AuthPermission.vue', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
  })

  it('renders slot when user has the required permission', () => {
    setPermissions(['sys:user:create'])
    const wrapper = mount(AuthPermission, {
      props: { perm: 'sys:user:create' },
      slots: { default: '<button class="create-btn">新增用户</button>' }
    })

    expect(wrapper.find('.create-btn').exists()).toBe(true)
    expect(wrapper.text()).toContain('新增用户')
  })

  it('hides slot when user lacks the required permission', () => {
    setPermissions(['sys:user:view'])
    const wrapper = mount(AuthPermission, {
      props: { perm: 'sys:user:delete' },
      slots: { default: '<button class="delete-btn">删除用户</button>' }
    })

    expect(wrapper.find('.delete-btn').exists()).toBe(false)
  })

  it('supports mode="all" and mode="any" for permission arrays', () => {
    setPermissions(['sys:user:view'])

    const anyWrapper = mount(AuthPermission, {
      props: { perm: ['sys:user:view', 'sys:user:edit'], mode: 'any' },
      slots: { default: '<span class="allowed">允许</span>' }
    })
    expect(anyWrapper.find('.allowed').exists()).toBe(true)

    const allWrapper = mount(AuthPermission, {
      props: { perm: ['sys:user:view', 'sys:user:edit'], mode: 'all' },
      slots: { default: '<span class="denied">拒绝</span>' }
    })
    expect(allWrapper.find('.denied').exists()).toBe(false)
  })
})
