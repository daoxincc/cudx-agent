import { buildAuthHeaders, executeFetch, request, type PageResult } from '@/utils/http'
import { logWarn } from '@/utils/errorLog'

export interface NoticeInboxItem {
  recipientRecordId: string
  messageId: string
  category: string
  level: string
  title: string
  content: string
  bizType?: string | null
  bizId?: string | null
  linkUrl?: string | null
  senderId?: string | null
  senderName: string
  read: boolean
  readAt?: string | null
  extra?: Record<string, unknown>
  createdAt: string
}

export interface NoticeInboxQuery {
  onlyUnread?: boolean
  category?: string
  keyword?: string
  pageNum?: number
  pageSize?: number
}

export interface AdminSendNoticePayload {
  title: string
  content: string
  category?: string
  level?: string
  linkUrl?: string
  targetType: 'USER' | 'ALL'
  recipientIds?: string[]
}

export interface NoticePushEvent {
  tenantId: string
  recipientId: string
  unreadCount: number
  item: NoticeInboxItem
}

export const notifyApi = {
  pageInbox(params: NoticeInboxQuery) {
    const query = new URLSearchParams()
    if (params.onlyUnread) query.set('onlyUnread', 'true')
    if (params.category) query.set('category', params.category)
    if (params.keyword) query.set('keyword', params.keyword)
    if (params.pageNum) query.set('pageNum', String(params.pageNum))
    if (params.pageSize) query.set('pageSize', String(params.pageSize))
    const qs = query.toString()
    return request<PageResult<NoticeInboxItem>>(`/api/v1/notify/inbox${qs ? `?${qs}` : ''}`)
  },

  countUnread() {
    return request<{ unreadCount: number }>('/api/v1/notify/unread-count')
  },

  markRead(recipientRecordId: string) {
    return request<void>(`/api/v1/notify/${recipientRecordId}/read`, { method: 'POST' })
  },

  markAllRead() {
    return request<{ updatedCount: number }>('/api/v1/notify/read-all', { method: 'POST' })
  },

  deleteNotice(recipientRecordId: string) {
    return request<void>(`/api/v1/notify/${recipientRecordId}`, { method: 'DELETE' })
  },

  sendNotice(payload: AdminSendNoticePayload) {
    return request<{ accepted: boolean; recipientCount: number }>('/api/v1/notify/send', {
      method: 'POST',
      body: JSON.stringify(payload)
    })
  }
}

/**
 * 建立站内信 SSE 实时推送连接（复用鉴权 fetch 链路，自动解析 event/data 帧）。
 */
export async function subscribeNotifyStream(
  handlers: {
    onConnected?: (unreadCount: number) => void
    onNotice?: (event: NoticePushEvent) => void
  },
  signal: AbortSignal
) {
  const resp = await executeFetch('/api/v1/notify/stream', {
    method: 'GET',
    timeoutMs: 0,
    silent: true,
    headers: buildAuthHeaders({ Accept: 'text/event-stream' }),
    signal
  })
  if (!resp.ok || !resp.body) {
    throw new Error(`SSE stream failed with status ${resp.status}`)
  }

  const reader = resp.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  while (!signal.aborted) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    const blocks = buffer.split(/\r?\n\r?\n/)
    buffer = blocks.pop() || ''

    for (const block of blocks) {
      let eventName = 'message'
      const dataLines: string[] = []
      for (const line of block.split(/\r?\n/)) {
        if (!line || line.startsWith(':')) continue
        if (line.startsWith('event:')) {
          eventName = line.slice(6).trim()
        } else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5).trim())
        }
      }
      if (dataLines.length === 0) continue
      const rawData = dataLines.join('\n')
      try {
        const parsed = JSON.parse(rawData)
        if (eventName === 'connected' && typeof parsed.unreadCount === 'number') {
          handlers.onConnected?.(parsed.unreadCount)
        } else if (eventName === 'notice') {
          handlers.onNotice?.(parsed as NoticePushEvent)
        }
      } catch (err: unknown) {
        logWarn('NotifySSE', '解析通知 SSE 消息体失败，已跳过该帧', err)
      }
    }
  }
}
