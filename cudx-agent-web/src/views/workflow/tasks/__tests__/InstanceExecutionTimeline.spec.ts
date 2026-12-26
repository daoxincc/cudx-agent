import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { i18n } from '@/locales'
import InstanceExecutionTimeline from '../InstanceExecutionTimeline.vue'
import type { WorkflowNodeExecution, WorkflowTask } from '@/api/workflow'

const GRAPH_JSON = JSON.stringify({
  nodes: [
    { id: 'start', type: 'START', label: '提交申请', position: { x: 0, y: 0 }, config: {} },
    { id: 'fork-1', type: 'PARALLEL', label: '并行分叉', position: { x: 100, y: 0 }, config: { mode: 'FORK' } },
    {
      id: 'app-a',
      type: 'APPROVAL',
      label: '法务审批',
      position: { x: 200, y: 0 },
      config: { approvalMode: 'ANY' }
    },
    {
      id: 'app-b',
      type: 'APPROVAL',
      label: '财务审批',
      position: { x: 200, y: 120 },
      config: { approvalMode: 'ALL' }
    },
    {
      id: 'join-1',
      type: 'PARALLEL',
      label: '并行汇聚',
      position: { x: 320, y: 60 },
      config: { mode: 'JOIN', joinStrategy: 'ALL' }
    }
  ],
  edges: [
    { id: 'e1', source: 'start', target: 'fork-1' },
    { id: 'e2', source: 'fork-1', target: 'app-a', label: '法务线' },
    { id: 'e3', source: 'fork-1', target: 'app-b', label: '财务线' },
    { id: 'e4', source: 'app-a', target: 'join-1' },
    { id: 'e5', source: 'app-b', target: 'join-1' }
  ]
})

describe('InstanceExecutionTimeline', () => {
  beforeEach(() => {
    i18n.global.locale.value = 'zh-CN'
    vi.useFakeTimers()
    vi.setSystemTime(new Date(2026, 11, 24, 16, 8, 0))
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('renders readable durations, ongoing wait time, branch tags, actors, and Chinese join status', () => {
    const executions: WorkflowNodeExecution[] = [
      {
        id: 'exec-start',
        instanceId: 'inst-1',
        nodeId: 'start',
        nodeName: '提交申请',
        nodeType: 'START',
        status: 'COMPLETED',
        inputData: '{}',
        outputData: '{}',
        tokenUsage: '{}',
        durationMs: 12,
        startedAt: new Date(2026, 11, 24, 16, 6, 22).toISOString(),
        finishedAt: new Date(2026, 11, 24, 16, 6, 22, 12).toISOString()
      },
      {
        id: 'exec-a',
        instanceId: 'inst-1',
        nodeId: 'app-a',
        nodeName: '法务审批',
        nodeType: 'APPROVAL',
        status: 'COMPLETED',
        inputData: '{}',
        outputData: '{}',
        tokenUsage: '{}',
        durationMs: 98000,
        startedAt: new Date(2026, 11, 24, 16, 6, 22).toISOString(),
        finishedAt: new Date(2026, 11, 24, 16, 8, 0).toISOString()
      },
      {
        id: 'exec-b',
        instanceId: 'inst-1',
        nodeId: 'app-b',
        nodeName: '财务审批',
        nodeType: 'APPROVAL',
        status: 'WAITING',
        inputData: '{}',
        outputData: '{}',
        tokenUsage: '{}',
        durationMs: 52,
        startedAt: new Date(2026, 11, 24, 16, 6, 22).toISOString()
      },
      {
        id: 'exec-join',
        instanceId: 'inst-1',
        nodeId: 'join-1',
        nodeName: '并行汇聚',
        nodeType: 'PARALLEL',
        status: 'WAITING_JOIN',
        inputData: '{}',
        outputData: JSON.stringify({ mode: 'JOIN', joinStrategy: 'ALL', arrivedBranches: 1, requiredBranches: 2 }),
        tokenUsage: '{}',
        durationMs: 0,
        startedAt: new Date(2026, 11, 24, 16, 7, 15).toISOString()
      }
    ]

    const tasks: WorkflowTask[] = [
      {
        id: 'task-a',
        instanceId: 'inst-1',
        nodeExecutionId: 'exec-a',
        flowName: '合同审批',
        instanceTitle: '合同审批单',
        starterName: '张三',
        nodeId: 'app-a',
        nodeName: '法务审批',
        assigneeId: 'u-legal',
        assigneeName: '李法务',
        approvalMode: 'ANY',
        sequenceOrder: 1,
        status: 'APPROVED',
        comment: '条款合规，同意',
        createdAt: new Date(2026, 11, 24, 16, 6, 22).toISOString(),
        handledAt: new Date(2026, 11, 24, 16, 8, 0).toISOString()
      },
      {
        id: 'task-b',
        instanceId: 'inst-1',
        nodeExecutionId: 'exec-b',
        flowName: '合同审批',
        instanceTitle: '合同审批单',
        starterName: '张三',
        nodeId: 'app-b',
        nodeName: '财务审批',
        assigneeId: 'u-fin',
        assigneeName: '王财务',
        approvalMode: 'ALL',
        sequenceOrder: 1,
        status: 'PENDING',
        comment: '',
        createdAt: new Date(2026, 11, 24, 16, 6, 22).toISOString()
      }
    ]

    const wrapper = mount(InstanceExecutionTimeline, {
      props: {
        executions,
        tasks,
        graphJson: GRAPH_JSON,
        starterName: '张三',
        showExecutionJson: false
      },
      global: {
        plugins: [i18n],
        stubs: {
          'el-timeline': { template: '<div class="timeline"><slot /></div>' },
          'el-timeline-item': {
            props: ['timestamp', 'type'],
            template: '<div class="timeline-item"><span class="ts">{{ timestamp }}</span><slot /></div>'
          },
          'el-tag': { template: '<span class="tag"><slot /></span>' }
        }
      }
    })

    const text = wrapper.text()
    // 1. 不透出裸英文 WAITING_JOIN，展示中文“等待汇聚”与“并行汇聚 · 全部到达”
    expect(text).not.toContain('WAITING_JOIN')
    expect(text).toContain('等待汇聚')
    expect(text).toContain('并行汇聚 · 全部到达')
    expect(text).toContain('汇聚进度：已到达 1 / 2 条分支')

    // 2. 进行中人工审批节点不展示 52ms 引擎耗时，改为展示实时已等待时长与当前待办人
    expect(text).not.toContain('52ms')
    expect(text).toContain('进行中 · 已等待 1分38秒')
    expect(text).toContain('当前待办：王财务')

    // 3. 已完成人工审批节点展示起止时间区间、1分38秒、实际处理人与审批意见
    expect(text).toContain('2026-12-24 16:06:22 ~ 16:08:00 · 耗时 1分38秒')
    expect(text).toContain('实际处理人：李法务（已同意）')
    expect(text).toContain('条款合规，同意')

    // 4. 系统开始节点保留毫秒与发起人
    expect(text).toContain('耗时 12ms')
    expect(text).toContain('发起人：张三')

    // 5. 并行分支节点具备分支标签与缩进样式
    expect(text).toContain('并行分支 1 · 法务线')
    expect(text).toContain('并行分支 2 · 财务线')
    expect(wrapper.findAll('.exec-card--branch').length).toBe(2)

    wrapper.unmount()
  })
})
