import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h } from 'vue'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { Delete, Edit, Key, View } from '@element-plus/icons-vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import { useAuthStore } from '@/stores/auth'
import type { UserProfile } from '@/api/auth'

const StubElButton = defineComponent({
  name: 'ElButton',
  props: {
    link: Boolean,
    size: String,
    type: String,
    icon: [Object, Function, String],
    disabled: Boolean,
    loading: Boolean
  },
  setup(props, { slots, attrs }) {
    return () =>
      h(
        'button',
        {
          ...attrs,
          class: ['stub-el-button', attrs.class],
          'data-link': String(Boolean(props.link)),
          'data-size': props.size ?? '',
          'data-type': props.type ?? '',
          'data-icon-name':
            typeof props.icon === 'object' && props.icon && 'name' in props.icon
              ? String((props.icon as { name?: string }).name)
              : '',
          disabled: props.disabled
        },
        slots.default?.()
      )
  }
})

function seedPermissions(permissions: string[]) {
  const authStore = useAuthStore()
  authStore.setUserSession({
    id: 'u-1',
    username: 'tester',
    nickname: 'Tester',
    email: 'tester@example.com',
    status: 'ACTIVE',
    isAdmin: false,
    activeOrgId: 'org-1',
    activeOrgCode: 'ROOT',
    activeOrgName: 'Root',
    dataScope: 'ALL',
    allowedOrgIds: ['org-1'],
    availableOrgs: [],
    roles: [],
    permissions,
    allowedSkills: [],
    menus: []
  } as UserProfile)
}

describe('CudxLinkButton', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('renders link small primary button by default and resolves preset icon and type', () => {
    const wrapper = mount(CudxLinkButton, {
      props: { preset: 'delete' },
      slots: { default: '删除' },
      global: { stubs: { 'el-button': StubElButton } }
    })

    const btn = wrapper.find('.stub-el-button')
    expect(btn.exists()).toBe(true)
    expect(btn.attributes('data-link')).toBe('true')
    expect(btn.attributes('data-size')).toBe('small')
    expect(btn.attributes('data-type')).toBe('danger')
    expect(btn.attributes('data-icon-name')).toBe(Delete.name)
    expect(btn.text()).toBe('删除')
  })

  it('allows explicit icon and type to override preset defaults', () => {
    const wrapper = mount(CudxLinkButton, {
      props: {
        preset: 'edit',
        type: 'warning',
        icon: Key
      },
      slots: { default: '重置密码' },
      global: { stubs: { 'el-button': StubElButton } }
    })

    const btn = wrapper.find('.stub-el-button')
    expect(btn.attributes('data-type')).toBe('warning')
    expect(btn.attributes('data-icon-name')).toBe(Key.name)
  })

  it('enforces perm and permMode via authStore', () => {
    seedPermissions(['sys:user:edit'])

    const allowedWrapper = mount(CudxLinkButton, {
      props: { perm: 'sys:user:edit', preset: 'edit' },
      slots: { default: '编辑' },
      global: { stubs: { 'el-button': StubElButton } }
    })
    expect(allowedWrapper.find('.stub-el-button').exists()).toBe(true)
    expect(allowedWrapper.find('.stub-el-button').attributes('data-icon-name')).toBe(Edit.name)

    const deniedWrapper = mount(CudxLinkButton, {
      props: { perm: 'sys:user:delete', preset: 'delete' },
      slots: { default: '删除' },
      global: { stubs: { 'el-button': StubElButton } }
    })
    expect(deniedWrapper.find('.stub-el-button').exists()).toBe(false)

    const allModeDenied = mount(CudxLinkButton, {
      props: { perm: ['sys:user:edit', 'sys:user:delete'], permMode: 'all', preset: 'view' },
      slots: { default: '查看' },
      global: { stubs: { 'el-button': StubElButton } }
    })
    expect(allModeDenied.find('.stub-el-button').exists()).toBe(false)
  })

  it('forwards click events and disabled attribute to el-button', async () => {
    const onClick = vi.fn()
    const wrapper = mount(CudxLinkButton, {
      props: { preset: 'view', disabled: false },
      attrs: { onClick },
      slots: { default: '详情' },
      global: { stubs: { 'el-button': StubElButton } }
    })

    const btn = wrapper.find('.stub-el-button')
    expect(btn.attributes('data-icon-name')).toBe(View.name)
    await btn.trigger('click')
    expect(onClick).toHaveBeenCalledTimes(1)
  })
})
