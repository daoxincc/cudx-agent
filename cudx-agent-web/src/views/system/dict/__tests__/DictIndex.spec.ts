import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createPinia } from 'pinia'
import { describe, expect, it, vi } from 'vitest'
import { dictApi, type DictItemEntity, type DictTypeItem } from '@/api/dict'
import { i18n } from '@/locales'
import DictIndex from '../Index.vue'
import DictTypePane from '../DictTypePane.vue'

function makeType(id: string, dictCode: string, dictName: string): DictTypeItem {
  return {
    id,
    tenantId: 'default',
    dictCode,
    dictName,
    status: 'ACTIVE',
    systemBuiltIn: false,
    remark: '',
    itemCount: 1,
    createdBy: 'admin',
    createdAt: '2026-01-01T00:00:00',
    updatedBy: 'admin',
    updatedAt: '2026-01-01T00:00:00'
  }
}

function makeItem(id: string, dictCode: string, itemLabel: string, itemValue: string): DictItemEntity {
  return {
    id,
    tenantId: 'default',
    dictCode,
    itemLabel,
    itemValue,
    tagType: '',
    cssClass: '',
    sortOrder: 10,
    status: 'ACTIVE',
    isDefault: false,
    remark: '',
    createdBy: 'admin',
    createdAt: '2026-01-01T00:00:00',
    updatedBy: 'admin',
    updatedAt: '2026-01-01T00:00:00'
  }
}

describe('SystemDictsView 主从联动刷新', () => {
  it('初始化自动选中首个字典类型后立即加载对应字典项，切换类型与同类型刷新均准确拉取', async () => {
    const typeA = makeType('t-1', 'sys_status', '通用状态')
    const typeB = makeType('t-2', 'sys_yes_no', '是否枚举')
    const dictSingleSpy = vi.spyOn(dictApi, 'getActiveData').mockResolvedValue([])
    const dictBatchSpy = vi.spyOn(dictApi, 'batchGetActiveData').mockResolvedValue({})
    const pageTypesSpy = vi.spyOn(dictApi, 'pageTypes').mockResolvedValue({
      records: [typeA, typeB],
      total: 2,
      pageNum: 1,
      pageSize: 20
    })
    const listItemsSpy = vi.spyOn(dictApi, 'listItems').mockImplementation(async (dictCode) => {
      if (dictCode === 'sys_status') {
        return [makeItem('i-1', 'sys_status', '启用', 'ENABLED')]
      }
      if (dictCode === 'sys_yes_no') {
        return [makeItem('i-2', 'sys_yes_no', '是', 'YES')]
      }
      return []
    })

    const wrapper = mount(DictIndex, {
      global: {
        plugins: [createPinia(), i18n, ElementPlus],
        stubs: {
          AuthPermission: { inheritAttrs: false, template: '<slot />' },
          BizDictSelect: true,
          BizDictTag: true,
          TypeForm: true,
          ItemForm: true
        }
      }
    })

    try {
      await flushPromises()
      // 1. 初始化默认选中第一个类型，并自动请求其字典项（仅 1 次）
      expect(pageTypesSpy).toHaveBeenCalledTimes(1)
      expect(listItemsSpy).toHaveBeenCalledTimes(1)
      expect(listItemsSpy).toHaveBeenLastCalledWith('sys_status', {
        keyword: undefined,
        status: undefined
      })
      expect(wrapper.text()).toContain('启用')

      // 2. 切换选中第二个类型，应拉取第二个类型的字典项而非错位拉取第一个类型
      wrapper.findComponent(DictTypePane).vm.$emit('select', typeB)
      await flushPromises()
      expect(listItemsSpy).toHaveBeenCalledTimes(2)
      expect(listItemsSpy).toHaveBeenLastCalledWith('sys_yes_no', {
        keyword: undefined,
        status: undefined
      })
      expect(wrapper.text()).toContain('是')

      // 3. 点击顶部刷新列表（当前仍选中 typeB），右侧应原地刷新且仅新增 1 次请求
      const refreshBtn = wrapper
        .findAll('button')
        .find((btn) => btn.text().trim() === i18n.global.t('common.refresh'))
      expect(refreshBtn).toBeTruthy()
      await refreshBtn!.trigger('click')
      await flushPromises()
      expect(pageTypesSpy).toHaveBeenCalledTimes(2)
      expect(listItemsSpy).toHaveBeenCalledTimes(3)
      expect(listItemsSpy).toHaveBeenLastCalledWith('sys_yes_no', {
        keyword: undefined,
        status: undefined
      })
    } finally {
      wrapper.unmount()
      pageTypesSpy.mockRestore()
      listItemsSpy.mockRestore()
      dictSingleSpy.mockRestore()
      dictBatchSpy.mockRestore()
    }
  })

  it('左侧字典类型为空时不发起无效字典项请求，列表清空时同步清空右侧', async () => {
    const typeA = makeType('t-1', 'sys_status', '通用状态')
    let currentTypes: DictTypeItem[] = [typeA]
    const dictSingleSpy = vi.spyOn(dictApi, 'getActiveData').mockResolvedValue([])
    const dictBatchSpy = vi.spyOn(dictApi, 'batchGetActiveData').mockResolvedValue({})
    const pageTypesSpy = vi.spyOn(dictApi, 'pageTypes').mockImplementation(async () => ({
      records: currentTypes,
      total: currentTypes.length,
      pageNum: 1,
      pageSize: 20
    }))
    const listItemsSpy = vi.spyOn(dictApi, 'listItems').mockResolvedValue([
      makeItem('i-1', 'sys_status', '启用', 'ENABLED')
    ])

    const wrapper = mount(DictIndex, {
      global: {
        plugins: [createPinia(), i18n, ElementPlus],
        stubs: {
          AuthPermission: { inheritAttrs: false, template: '<slot />' },
          BizDictSelect: true,
          BizDictTag: true,
          TypeForm: true,
          ItemForm: true
        }
      }
    })

    try {
      await flushPromises()
      expect(listItemsSpy).toHaveBeenCalledTimes(1)
      expect(wrapper.text()).toContain('启用')

      // 模拟左侧筛选后为空并重新加载
      currentTypes = []
      const refreshBtn = wrapper
        .findAll('button')
        .find((btn) => btn.text().trim() === i18n.global.t('common.refresh'))
      await refreshBtn!.trigger('click')
      await flushPromises()

      // 不再发起额外的 listItems 请求，且旧数据已清空
      expect(listItemsSpy).toHaveBeenCalledTimes(1)
      expect(wrapper.text()).not.toContain('启用')
    } finally {
      wrapper.unmount()
      pageTypesSpy.mockRestore()
      listItemsSpy.mockRestore()
      dictSingleSpy.mockRestore()
      dictBatchSpy.mockRestore()
    }
  })
})
