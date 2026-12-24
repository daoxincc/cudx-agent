import { describe, expect, it } from 'vitest'
import {
  getWorkflowStatusLabel,
  getWorkflowStatusTagType,
  resolveParallelBranchMap,
  resolveWorkflowNodeDisplayMeta
} from '@/utils/workflowStatus'

describe('workflowStatus utils', () => {
  it('maps workflow statuses consistently including WAITING_JOIN and START resubmit', () => {
    expect(getWorkflowStatusLabel('WAITING_JOIN')).toBe('等待汇聚')
    expect(getWorkflowStatusLabel('WAITING')).toBe('等待审批')
    expect(getWorkflowStatusLabel('WAITING', 'START')).toBe('待重新提交')
    expect(getWorkflowStatusLabel('COMPLETED')).toBe('已完成')
    expect(getWorkflowStatusLabel('RUNNING')).toBe('执行中')
    expect(getWorkflowStatusLabel('FAILED')).toBe('执行失败')

    expect(getWorkflowStatusTagType('WAITING_JOIN')).toBe('warning')
    expect(getWorkflowStatusTagType('WAITING')).toBe('warning')
    expect(getWorkflowStatusTagType('RUNNING')).toBe('primary')
    expect(getWorkflowStatusTagType('COMPLETED')).toBe('success')
    expect(getWorkflowStatusTagType('REJECTED')).toBe('danger')
  })

  it('resolves business node labels and modes for PARALLEL and APPROVAL', () => {
    const forkMeta = resolveWorkflowNodeDisplayMeta('PARALLEL', { mode: 'FORK' })
    expect(forkMeta.badgeLabel).toBe('并行分叉')
    expect(forkMeta.isParallelFork).toBe(true)

    const joinAllMeta = resolveWorkflowNodeDisplayMeta('PARALLEL', { mode: 'JOIN', joinStrategy: 'ALL' })
    expect(joinAllMeta.badgeLabel).toBe('并行汇聚 · 全部到达')
    expect(joinAllMeta.isParallelJoin).toBe(true)

    const joinAnyMeta = resolveWorkflowNodeDisplayMeta('PARALLEL', {}, { mode: 'JOIN', joinStrategy: 'ANY' })
    expect(joinAnyMeta.badgeLabel).toBe('并行汇聚 · 任一到达')

    const approvalMeta = resolveWorkflowNodeDisplayMeta('APPROVAL', { approvalMode: 'ALL' })
    expect(approvalMeta.badgeLabel).toBe('人工审批 · 会签')
  })

  it('identifies parallel branch nodes between FORK and JOIN', () => {
    const graphJson = JSON.stringify({
      nodes: [
        { id: 'start', type: 'START', label: '开始', position: { x: 0, y: 0 }, config: {} },
        { id: 'fork', type: 'PARALLEL', label: '分叉', position: { x: 100, y: 0 }, config: { mode: 'FORK' } },
        { id: 'a1', type: 'APPROVAL', label: '法务审批', position: { x: 200, y: 0 }, config: {} },
        { id: 'b1', type: 'APPROVAL', label: '财务审批', position: { x: 200, y: 100 }, config: {} },
        { id: 'join', type: 'PARALLEL', label: '汇聚', position: { x: 300, y: 50 }, config: { mode: 'JOIN' } },
        { id: 'end', type: 'END', label: '结束', position: { x: 400, y: 50 }, config: {} }
      ],
      edges: [
        { id: 'e0', source: 'start', target: 'fork' },
        { id: 'e1', source: 'fork', target: 'a1', label: '法务线' },
        { id: 'e2', source: 'fork', target: 'b1' },
        { id: 'e3', source: 'a1', target: 'join' },
        { id: 'e4', source: 'b1', target: 'join' },
        { id: 'e5', source: 'join', target: 'end' }
      ]
    })

    const map = resolveParallelBranchMap(graphJson)
    expect(map.start).toBeUndefined()
    expect(map.fork).toBeUndefined()
    expect(map.join).toBeUndefined()
    expect(map.end).toBeUndefined()
    expect(map.a1?.label).toBe('并行分支 1 · 法务线')
    expect(map.b1?.label).toBe('并行分支 2')
  })
})
