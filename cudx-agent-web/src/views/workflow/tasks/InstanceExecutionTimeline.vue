<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useIntervalFn } from '@vueuse/core'
import { logWarn } from '@/utils/errorLog'
import type {
  WorkflowGraphData,
  WorkflowGraphNode,
  WorkflowNodeExecution,
  WorkflowTask
} from '@/api/workflow'
import {
  formatDateTime,
  formatDuration,
  formatTimeRange,
  formatWaitDuration,
  parseDateMs
} from '@/utils/date'
import {
  getWorkflowStatusLabel,
  getWorkflowStatusTagType,
  resolveParallelBranchMap,
  resolveWorkflowNodeDisplayMeta,
  type ParallelBranchInfo,
  type WorkflowNodeDisplayMeta,
  type WorkflowStatusTagType
} from '@/utils/workflowStatus'

interface FormChangeItem {
  field: string
  label: string
  oldValue: unknown
  newValue: unknown
}

interface FormChangeEntry {
  operatorName: string
  handledAt: string
  changes: FormChangeItem[]
}

interface TimelineRowVM {
  exec: WorkflowNodeExecution
  nodeMeta: WorkflowNodeDisplayMeta
  statusLabel: string
  statusTagType: WorkflowStatusTagType
  branchInfo: ParallelBranchInfo | null
  timestampText: string
  actorSegments: string[]
  progressHint: string
  comments: Array<{ actor: string; comment: string }>
  formChanges: FormChangeEntry[]
  nonChangeOutputJson: string
}

const props = withDefaults(
  defineProps<{
    executions: WorkflowNodeExecution[]
    tasks?: WorkflowTask[]
    graphJson?: string
    starterName?: string
    showExecutionJson?: boolean
  }>(),
  {
    tasks: () => [],
    graphJson: '',
    starterName: '',
    showExecutionJson: false
  }
)

const { t } = useI18n()

const nowMs = shallowRef(Date.now())

function isOngoingStatus(status?: string): boolean {
  const normalized = (status || '').toUpperCase()
  return normalized === 'WAITING' || normalized === 'WAITING_JOIN' || normalized === 'RUNNING'
}

const hasOngoingExecution = computed(() =>
  (props.executions || []).some((exec) => isOngoingStatus(exec.status) && !exec.finishedAt)
)

const { pause: pauseTicker, resume: resumeTicker } = useIntervalFn(
  () => {
    nowMs.value = Date.now()
  },
  1000,
  { immediate: false }
)

watch(
  hasOngoingExecution,
  (active) => {
    if (active) {
      nowMs.value = Date.now()
      resumeTicker()
    } else {
      pauseTicker()
    }
  },
  { immediate: true }
)

const graphNodeMap = computed<Map<string, WorkflowGraphNode>>(() => {
  const map = new Map<string, WorkflowGraphNode>()
  if (!props.graphJson) return map
  try {
    const parsed = JSON.parse(props.graphJson) as WorkflowGraphData
    if (Array.isArray(parsed?.nodes)) {
      for (const n of parsed.nodes) {
        map.set(n.id, n)
      }
    }
  } catch (err: unknown) {
    logWarn('InstanceExecutionTimeline', '解析流程执行时间线节点图 JSON 失败，已降级为空映射', err)
    return map
  }
  return map
})

const parallelBranchMap = computed(() => resolveParallelBranchMap(props.graphJson))

const tasksByExecId = computed<Map<string, WorkflowTask[]>>(() => {
  const map = new Map<string, WorkflowTask[]>()
  for (const task of props.tasks || []) {
    if (!task.nodeExecutionId) continue
    const list = map.get(task.nodeExecutionId) || []
    list.push(task)
    map.set(task.nodeExecutionId, list)
  }
  return map
})

function parseOutputObject(raw?: string): Record<string, unknown> {
  if (!raw || raw === '{}') return {}
  try {
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : {}
  } catch (err: unknown) {
    logWarn('InstanceExecutionTimeline', '解析节点输出 JSON 失败，已降级为空对象', err)
    return {}
  }
}

function extractFormChanges(outputObj: Record<string, unknown>): FormChangeEntry[] {
  return Array.isArray(outputObj.formChanges) ? (outputObj.formChanges as FormChangeEntry[]) : []
}

function formatNonChangeOutput(outputObj: Record<string, unknown>): string {
  const rest = { ...outputObj }
  delete rest.formChanges
  if (Object.keys(rest).length === 0) return ''
  return JSON.stringify(rest, null, 2)
}

function formatChangeVal(val: unknown): string {
  // （空）
  if (val === undefined || val === null || val === '') return t('common.emptyParen')
  // 、
  if (Array.isArray(val)) return val.join(t('workflow.tasks.timeline.listSeparator'))
  // 是 / 否
  if (typeof val === 'boolean') return val ? t('common.yes') : t('common.no')
  if (typeof val === 'object') return JSON.stringify(val)
  return String(val)
}

function buildDurationSegment(
  exec: WorkflowNodeExecution,
  nodeMeta: WorkflowNodeDisplayMeta,
  currentNowMs: number
): string {
  const normalizedStatus = (exec.status || '').toUpperCase()
  const startMs = parseDateMs(exec.startedAt)
  const endMs = parseDateMs(exec.finishedAt)
  const ongoing = isOngoingStatus(normalizedStatus) && endMs === null

  if (ongoing) {
    const elapsed = startMs !== null ? Math.max(0, currentNowMs - startMs) : 0
    if (normalizedStatus === 'RUNNING') {
      // 执行中 · 已耗时 {duration}
      return t('workflow.tasks.timeline.runningElapsed', { duration: formatWaitDuration(elapsed) })
    }
    // 进行中 · 已等待 {duration}
    return t('workflow.tasks.timeline.ongoingWaited', { duration: formatWaitDuration(elapsed) })
  }

  const effectiveMs =
    startMs !== null && endMs !== null && endMs >= startMs ? endMs - startMs : exec.durationMs
  const formatted = formatDuration(effectiveMs, '')
  if (!formatted) return ''

  if (nodeMeta.isParallelJoin && effectiveMs >= 1000) {
    // 累计等待 {duration}
    return t('workflow.tasks.timeline.totalWaited', { duration: formatted })
  }
  // 耗时 {duration}
  return t('workflow.tasks.timeline.durationCost', { duration: formatted })
}

function buildActorSegments(
  exec: WorkflowNodeExecution,
  outputObj: Record<string, unknown>,
  matchedTasks: WorkflowTask[],
  starterName: string
): { segments: string[]; comments: Array<{ actor: string; comment: string }> } {
  const segments: string[] = []
  const comments: Array<{ actor: string; comment: string }> = []
  const normalizedType = (exec.nodeType || '').toUpperCase()
  const normalizedStatus = (exec.status || '').toUpperCase()
  // 、
  const sep = t('workflow.tasks.timeline.listSeparator')

  if (normalizedType === 'START') {
    const pendingTask = matchedTasks.find((task) => task.status === 'PENDING')
    const handledTask = matchedTasks.find((task) => task.status === 'APPROVED')
    if (normalizedStatus === 'WAITING' && pendingTask) {
      // 当前待办：{names}
      segments.push(t('workflow.tasks.timeline.currentPending', { names: pendingTask.assigneeName || starterName || '-' }))
    } else if (handledTask) {
      // 重新提交：{name}
      segments.push(t('workflow.tasks.timeline.resubmittedBy', { name: handledTask.assigneeName || starterName || '-' }))
      if (handledTask.comment?.trim()) {
        comments.push({
          // 发起人
          actor: handledTask.assigneeName || starterName || t('workflow.tasks.timeline.starterFallback'),
          comment: handledTask.comment.trim()
        })
      }
    } else if (starterName) {
      // 发起人：{name}
      segments.push(t('workflow.tasks.timeline.starterLabel', { name: starterName }))
    }
    return { segments, comments }
  }

  if (normalizedType === 'APPROVAL' && matchedTasks.length > 0) {
    const pendingNames = Array.from(
      new Set(
        matchedTasks
          .filter((task) => task.status === 'PENDING')
          .map((task) => task.assigneeName)
          .filter(Boolean)
      )
    )
    const waitingTurnNames = Array.from(
      new Set(
        matchedTasks
          .filter((task) => task.status === 'WAITING_TURN')
          .map((task) => task.assigneeName)
          .filter(Boolean)
      )
    )
    const handledTasks = matchedTasks.filter(
      (task) => task.status === 'APPROVED' || task.status === 'REJECTED' || task.status === 'TRANSFERRED'
    )

    if (handledTasks.length > 0) {
      const handledSummary = handledTasks
        .map((task) =>
          // {name}（{status}）
          t('workflow.tasks.timeline.handledItem', {
            name: task.assigneeName,
            status: getWorkflowStatusLabel(task.status)
          })
        )
        .join(sep)
      segments.push(
        pendingNames.length > 0
          // 已处理：{summary}
          ? t('workflow.tasks.timeline.handledBy', { summary: handledSummary })
          // 实际处理人：{summary}
          : t('workflow.tasks.timeline.actualHandler', { summary: handledSummary })
      )
      for (const task of handledTasks) {
        if (task.comment?.trim()) {
          comments.push({ actor: task.assigneeName, comment: task.comment.trim() })
        }
      }
    }
    if (pendingNames.length > 0) {
      // 当前待办：{names}
      segments.push(t('workflow.tasks.timeline.currentPending', { names: pendingNames.join(sep) }))
    }
    if (waitingTurnNames.length > 0) {
      // 待轮到：{names}
      segments.push(t('workflow.tasks.timeline.waitingTurn', { names: waitingTurnNames.join(sep) }))
    }
    return { segments, comments }
  }

  if (normalizedType === 'CC') {
    const ccNames = Array.isArray(outputObj.ccUserNames)
      ? (outputObj.ccUserNames as unknown[]).map((v) => String(v)).filter(Boolean)
      : []
    const ccCount = typeof outputObj.ccCount === 'number' ? outputObj.ccCount : ccNames.length
    if (ccNames.length > 0) {
      // 抄送对象：{names}
      segments.push(t('workflow.tasks.timeline.ccTargets', { names: ccNames.join(sep) }))
    } else if (ccCount > 0) {
      // 已抄送 {count} 人
      segments.push(t('workflow.tasks.timeline.ccCount', { count: ccCount }))
    }
  }

  return { segments, comments }
}

function buildProgressHint(
  exec: WorkflowNodeExecution,
  nodeMeta: WorkflowNodeDisplayMeta,
  outputObj: Record<string, unknown>
): string {
  const normalizedStatus = (exec.status || '').toUpperCase()
  if (nodeMeta.isParallelFork) {
    const branchCount = typeof outputObj.branchCount === 'number' ? outputObj.branchCount : 0
    // 同时派发 {count} 条并行分支
    return branchCount > 0 ? t('workflow.tasks.timeline.parallelForkHint', { count: branchCount }) : ''
  }
  if (nodeMeta.isParallelJoin) {
    const arrived = typeof outputObj.arrivedBranches === 'number' ? outputObj.arrivedBranches : null
    const required = typeof outputObj.requiredBranches === 'number' ? outputObj.requiredBranches : null
    if (arrived !== null && required !== null && required > 0) {
      if (normalizedStatus === 'WAITING_JOIN') {
        // 汇聚进度：已到达 {arrived} / {required} 条分支，等待其余分支完成
        return t('workflow.tasks.timeline.parallelJoinWaiting', { arrived, required })
      }
      // 已汇聚 {arrived} / {required} 条分支
      return t('workflow.tasks.timeline.parallelJoinDone', { arrived, required })
    }
  }
  return ''
}

const timelineRows = computed<TimelineRowVM[]>(() => {
  const currentNow = nowMs.value
  return (props.executions || []).map((exec) => {
    const graphNode = graphNodeMap.value.get(exec.nodeId)
    const outputObj = parseOutputObject(exec.outputData)
    const nodeMeta = resolveWorkflowNodeDisplayMeta(exec.nodeType, graphNode?.config, outputObj)
    const normalizedStatus = (exec.status || '').toUpperCase()
    const isOngoing = isOngoingStatus(normalizedStatus) && !exec.finishedAt
    const rangeText = formatTimeRange(exec.startedAt, isOngoing ? null : exec.finishedAt)
    const durationSegment = buildDurationSegment(exec, nodeMeta, currentNow)
    const timestampText = durationSegment ? `${rangeText} · ${durationSegment}` : rangeText
    const matchedTasks = tasksByExecId.value.get(exec.id) || []
    const { segments, comments } = buildActorSegments(exec, outputObj, matchedTasks, props.starterName)
    const progressHint = buildProgressHint(exec, nodeMeta, outputObj)

    return {
      exec,
      nodeMeta,
      statusLabel: getWorkflowStatusLabel(exec.status, exec.nodeType),
      statusTagType: getWorkflowStatusTagType(exec.status),
      branchInfo: parallelBranchMap.value[exec.nodeId] || null,
      timestampText,
      actorSegments: segments,
      progressHint,
      comments,
      formChanges: props.showExecutionJson ? extractFormChanges(outputObj) : [],
      nonChangeOutputJson: props.showExecutionJson ? formatNonChangeOutput(outputObj) : ''
    }
  })
})

function branchAccentClass(branchInfo: ParallelBranchInfo | null): string {
  if (!branchInfo) return ''
  const paletteIndex = ((branchInfo.branchIndex - 1) % 4) + 1
  return `exec-card--branch exec-card--branch-${paletteIndex}`
}
</script>

<template>
  <el-timeline>
    <el-timeline-item
      v-for="row in timelineRows"
      :key="row.exec.id"
      :type="row.statusTagType"
      :timestamp="row.timestampText"
    >
      <div class="exec-card" :class="branchAccentClass(row.branchInfo)">
        <div class="exec-card__header">
          <strong class="exec-card__title">{{ row.exec.nodeName || row.nodeMeta.typeLabel }}</strong>
          <el-tag size="small" effect="plain" type="info">{{ row.nodeMeta.badgeLabel }}</el-tag>
          <el-tag
            v-if="row.branchInfo"
            size="small"
            effect="light"
            class="branch-tag"
          >
            {{ row.branchInfo.label }}
          </el-tag>
          <el-tag :type="row.statusTagType" size="small">
            {{ row.statusLabel }}
          </el-tag>
        </div>

        <div
          v-if="row.actorSegments.length > 0 || row.progressHint"
          class="exec-card__meta"
        >
          <span v-for="(seg, idx) in row.actorSegments" :key="idx" class="meta-item">
            {{ seg }}
          </span>
          <span v-if="row.progressHint" class="meta-item meta-item--hint">
            {{ row.progressHint }}
          </span>
        </div>

        <div v-if="row.comments.length > 0" class="exec-card__comments">
          <div v-for="(item, idx) in row.comments" :key="idx" class="comment-row">
            <!-- ： -->
            <span class="comment-actor">{{ item.actor }}{{ t('workflow.tasks.timeline.colon') }}</span>
            <span>{{ item.comment }}</span>
          </div>
        </div>

        <template v-if="showExecutionJson">
          <div
            v-for="(entry, eIdx) in row.formChanges"
            :key="eIdx"
            class="change-audit-box"
          >
            <div class="change-audit-box__title">
              <!-- 表单修改留痕 · {operator}（{time}） -->
              {{ t('workflow.tasks.timeline.formChangeAuditTitle', { operator: entry.operatorName, time: formatDateTime(entry.handledAt) }) }}
            </div>
            <div v-for="(chg, cIdx) in entry.changes" :key="cIdx" class="change-audit-row">
              <!-- ： -->
              <span class="change-field">{{ chg.label || chg.field }}{{ t('workflow.tasks.timeline.colon') }}</span>
              <span class="change-old">{{ formatChangeVal(chg.oldValue) }}</span>
              <span class="change-arrow">→</span>
              <span class="change-new">{{ formatChangeVal(chg.newValue) }}</span>
            </div>
          </div>

          <pre v-if="row.nonChangeOutputJson" class="exec-json">{{ row.nonChangeOutputJson }}</pre>
        </template>
        <div v-if="row.exec.errorMessage" class="exec-error">{{ row.exec.errorMessage }}</div>
      </div>
    </el-timeline-item>
  </el-timeline>
</template>

<style scoped>
.exec-card {
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  padding: 10px 12px;
  background: var(--cudx-bg-subtle);
}

.exec-card--branch {
  margin-left: 16px;
  border-left-width: 3px;
  background: var(--cudx-bg-surface);
}

.exec-card--branch-1 {
  border-left-color: #6366f1;
}

.exec-card--branch-2 {
  border-left-color: #0d9488;
}

.exec-card--branch-3 {
  border-left-color: #a855f7;
}

.exec-card--branch-4 {
  border-left-color: #f97316;
}

.exec-card__header {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.exec-card__title {
  color: var(--cudx-text-primary);
  font-size: 13.5px;
}

.branch-tag {
  --el-tag-bg-color: var(--cudx-indigo-bg);
  --el-tag-border-color: var(--cudx-indigo-border);
  --el-tag-text-color: var(--cudx-indigo-text);
}

.exec-card__meta {
  margin-top: 6px;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 14px;
  font-size: 12.5px;
  color: var(--cudx-text-secondary);
}

.meta-item {
  line-height: 1.5;
}

.meta-item--hint {
  color: var(--cudx-text-muted);
}

.exec-card__comments {
  margin-top: 6px;
  padding: 6px 8px;
  border-radius: 6px;
  background: var(--cudx-bg-muted);
  font-size: 12px;
  color: var(--cudx-text-regular);
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.comment-actor {
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.change-audit-box {
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 6px;
  background: var(--cudx-warning-bg);
  border: 1px solid var(--cudx-warning-border);
}

.change-audit-box__title {
  font-size: 12px;
  font-weight: 600;
  color: var(--cudx-warning-text);
  margin-bottom: 4px;
}

.change-audit-row {
  font-size: 12px;
  line-height: 1.6;
  color: var(--cudx-text-regular);
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
}

.change-field {
  font-weight: 600;
}

.change-old {
  color: var(--cudx-text-muted);
  text-decoration: line-through;
}

.change-arrow {
  color: var(--cudx-text-placeholder);
}

.change-new {
  color: var(--cudx-success-text);
  font-weight: 600;
}

.exec-json {
  margin: 8px 0 0;
  padding: 8px 10px;
  border-radius: 6px;
  background: var(--cudx-bg-code);
  border: 1px solid var(--cudx-border-color);
  color: var(--cudx-text-regular);
  font-family: var(--cudx-font-mono);
  font-size: 12px;
  overflow-x: auto;
  line-height: 1.5;
}

.exec-error {
  margin-top: 6px;
  color: var(--cudx-danger-text);
  font-size: 12.5px;
}
</style>
