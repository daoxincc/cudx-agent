import type { CitationItem } from '@/api/kb'
import { logWarn } from '@/utils/errorLog'
import type { ChatMessageItem, ThinkingUiStatus } from './types'

/**
 * 安全解析历史消息中的 JSON 数组字段（兼容字符串、PGobject 包装对象或已解析数组）。
 */
export function safeParseJsonArray(raw: unknown): unknown[] {
  if (Array.isArray(raw)) return raw
  let text: string | null = null
  if (typeof raw === 'string') {
    text = raw
  } else if (
    raw &&
    typeof raw === 'object' &&
    'value' in raw &&
    typeof (raw as { value: unknown }).value === 'string'
  ) {
    text = (raw as { value: string }).value
  }
  if (text && text.trim()) {
    try {
      const parsed = JSON.parse(text)
      return Array.isArray(parsed) ? parsed : []
    } catch (err: unknown) {
      logWarn('AgentChat', '解析消息附加 JSON 数组失败，已降级为空数组', err)
      return []
    }
  }
  return []
}

/**
 * 将服务端 ISO 时间格式化为本地时分秒字符串。
 */
export function formatServerTime(iso?: string): string {
  const date = iso ? new Date(iso) : new Date()
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleTimeString('zh-CN', { hour12: false })
}

/**
 * 更新或追加单条助手消息的思考执行步骤。
 */
export function upsertThoughtStep(
  msg: ChatMessageItem,
  stepId: string,
  title: string,
  rawStatus?: string
): void {
  if (!msg.thoughtSteps) {
    msg.thoughtSteps = []
  }
  const status: 'loading' | 'success' | 'error' =
    rawStatus === 'ERROR' ? 'error' : rawStatus === 'RUNNING' ? 'loading' : 'success'
  const existing = msg.thoughtSteps.find((item) => item.id === stepId)
  if (existing) {
    existing.title = title
    existing.status = status
  } else {
    msg.thoughtSteps.push({ id: stepId, title, status, isCanExpand: false, thinkContent: '' })
  }
}

/**
 * 将后端返回的会话历史消息列表映射为前端渲染模型。
 */
export function mapHistoryMessages(list: Array<Record<string, any>>): ChatMessageItem[] {
  return list.map((m) => {
    const rawSteps = safeParseJsonArray(m.thought_steps) as Array<Record<string, any>>
    const thoughtSteps = rawSteps.map((s, idx) => ({
      id: s.stepId || String(idx),
      title: s.title || '',
      status: (s.status === 'RUNNING'
        ? 'loading'
        : s.status === 'ERROR' || s.status === 'CANCELLED'
          ? 'error'
          : 'success') as 'loading' | 'success' | 'error',
      isCanExpand: false,
      thinkContent: ''
    }))
    const rawCitations = safeParseJsonArray(m.citations) as CitationItem[]
    const citations: CitationItem[] = []
    for (const item of rawCitations) {
      if (
        item &&
        !citations.some((c) => c.id === item.id && c.urlOrFileName === item.urlOrFileName)
      ) {
        citations.push(item)
      }
    }
    const hasError = m.status === 'ERROR'
    return {
      key: m.id,
      role: m.role === 'USER' ? 'user' : 'assistant',
      placement: m.role === 'USER' ? 'end' : 'start',
      content: m.content || '',
      isMarkdown: m.role !== 'USER',
      thinkingContent: m.thinking_content || '',
      thinkingStatus: (hasError ? 'error' : 'end') as ThinkingUiStatus,
      thinkingExpanded: false,
      thoughtSteps,
      citations
    }
  })
}
