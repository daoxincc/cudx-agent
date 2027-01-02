import { request, type PageResult } from '@/utils/http'

export interface DictTypeItem {
  id: string
  tenantId: string
  dictCode: string
  dictName: string
  status: 'ACTIVE' | 'DISABLED' | string
  systemBuiltIn: boolean
  itemCount: number
  remark: string
  createdBy: string
  createdAt: string
  updatedBy: string
  updatedAt: string
}

export interface DictTypeSavePayload {
  dictCode: string
  dictName: string
  status: 'ACTIVE' | 'DISABLED' | string
  remark: string
}

export interface DictTypeQuery {
  keyword?: string
  status?: string
  pageNum?: number
  pageSize?: number
}

export interface DictItemEntity {
  id: string
  tenantId: string
  dictCode: string
  itemLabel: string
  i18nLabels?: Record<string, string> | string | null
  itemValue: string
  tagType: '' | 'primary' | 'success' | 'warning' | 'danger' | 'info' | string
  cssClass: string
  isDefault: boolean
  sortOrder: number
  status: 'ACTIVE' | 'DISABLED' | string
  remark: string
  createdBy: string
  createdAt: string
  updatedBy: string
  updatedAt: string
}

export interface DictItemSavePayload {
  itemLabel: string
  i18nLabels?: Record<string, string>
  itemValue: string
  tagType: string
  cssClass: string
  isDefault: boolean
  sortOrder: number
  status: 'ACTIVE' | 'DISABLED' | string
  remark: string
}

export interface DictOptionVO {
  dictCode: string
  label: string
  value: string
  tagType: '' | 'primary' | 'success' | 'warning' | 'danger' | 'info' | string
  cssClass: string
  isDefault: boolean
  sortOrder: number
}

export const dictApi = {
  /** 分页查询字典类型列表 */
  pageTypes(params: DictTypeQuery) {
    const query = new URLSearchParams()
    if (params.keyword) query.set('keyword', params.keyword)
    if (params.status) query.set('status', params.status)
    if (params.pageNum) query.set('pageNum', String(params.pageNum))
    if (params.pageSize) query.set('pageSize', String(params.pageSize))
    const qs = query.toString()
    return request<PageResult<DictTypeItem>>(`/api/v1/system/dicts/types${qs ? `?${qs}` : ''}`)
  },

  /** 新增字典类型 */
  createType(payload: DictTypeSavePayload) {
    return request<DictTypeItem>('/api/v1/system/dicts/types', {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  },

  /** 编辑字典类型 */
  updateType(id: string, payload: DictTypeSavePayload) {
    return request<DictTypeItem>(`/api/v1/system/dicts/types/${id}`, {
      method: 'PUT',
      body: JSON.stringify(payload)
    })
  },

  /** 级联逻辑删除字典类型及其下属全部字典项 */
  deleteType(id: string) {
    return request<number>(`/api/v1/system/dicts/types/${id}`, {
      method: 'DELETE'
    })
  },

  /** 查询指定字典类型下的字典项列表 */
  listItems(dictCode: string, params?: { keyword?: string; status?: string }) {
    const query = new URLSearchParams()
    if (params?.keyword) query.set('keyword', params.keyword)
    if (params?.status) query.set('status', params.status)
    const qs = query.toString()
    return request<DictItemEntity[]>(
      `/api/v1/system/dicts/types/${encodeURIComponent(dictCode)}/items${qs ? `?${qs}` : ''}`
    )
  },

  /** 新增字典项 */
  createItem(dictCode: string, payload: DictItemSavePayload) {
    return request<DictItemEntity>(`/api/v1/system/dicts/types/${encodeURIComponent(dictCode)}/items`, {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  },

  /** 编辑字典项 */
  updateItem(id: string, payload: DictItemSavePayload) {
    return request<DictItemEntity>(`/api/v1/system/dicts/items/${id}`, {
      method: 'PUT',
      body: JSON.stringify(payload)
    })
  },

  /** 逻辑删除字典项 */
  deleteItem(id: string) {
    return request<void>(`/api/v1/system/dicts/items/${id}`, {
      method: 'DELETE'
    })
  },

  /** 手动刷新当前租户的字典缓存 */
  refreshCache() {
    return request<number>('/api/v1/system/dicts/cache/refresh', {
      method: 'POST'
    })
  },

  /** 业务端按字典编码查询启用状态的字典项（任意已登录用户可用，优先读取缓存） */
  getActiveData(dictCode: string) {
    return request<DictOptionVO[]>(`/api/v1/system/dicts/data/${encodeURIComponent(dictCode)}`)
  },

  /** 业务端批量按字典编码查询启用状态的字典项（任意已登录用户可用，减少首屏请求数） */
  batchGetActiveData(codes: string[]) {
    const query = new URLSearchParams({ codes: codes.join(',') })
    return request<Record<string, DictOptionVO[]>>(`/api/v1/system/dicts/data/batch?${query.toString()}`)
  }
}
