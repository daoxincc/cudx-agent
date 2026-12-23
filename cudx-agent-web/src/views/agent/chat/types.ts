import type { CitationItem } from '../../../api/kb'

export type ThinkingUiStatus = 'start' | 'thinking' | 'end' | 'error' | 'cancel'

export interface ThoughtStepItem {
  id: string
  title: string
  status: 'loading' | 'success' | 'error'
  isCanExpand: boolean
  thinkContent: string
}

export interface ChatMessageItem {
  key: string
  role: 'user' | 'assistant'
  placement: 'end' | 'start'
  content: string
  isMarkdown?: boolean
  loading?: boolean
  thinkingContent?: string
  thinkingStatus?: ThinkingUiStatus
  thinkingExpanded?: boolean
  thinkingToggledManually?: boolean
  thoughtSteps?: ThoughtStepItem[]
  citations?: CitationItem[]
}

export type RequestPhase =
  | 'idle'
  | 'sending'
  | 'received'
  | 'streaming'
  | 'done'
  | 'cancelled'
  | 'error'

export interface RequestStatusState {
  phase: RequestPhase
  label: string
  runId: string | null
  receivedAt: string | null
}

export interface PendingAttachmentItem {
  id: string
  fileName: string
  chunkCount: number
}

export interface SessionTokenStats {
  prompt: number
  completion: number
  cached: number
}
