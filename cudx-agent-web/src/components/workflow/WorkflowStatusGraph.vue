<script setup lang="ts">
import { computed, markRaw } from 'vue'
import { Background, VueFlow, type Edge, type Node } from '@xyflow/vue'
import '@xyflow/vue/dist/style.css'
import type { WorkflowGraphData, WorkflowNodeExecution } from '@/api/workflow'
import { i18n } from '@/locales'
import { logWarn } from '@/utils/errorLog'
import FlowNodeCard from '@/views/workflow/definitions/FlowNodeCard.vue'

defineOptions({
  name: 'WorkflowStatusGraph'
})

const t = i18n.global.t

const props = defineProps<{
  graphJson: string
  executions: WorkflowNodeExecution[]
}>()

const nodeTypes = {
  workflowNode: markRaw(FlowNodeCard) as any
}

const latestExecStatusMap = computed<Record<string, string>>(() => {
  const map: Record<string, string> = {}
  for (const exec of props.executions || []) {
    map[exec.nodeId] = exec.status
  }
  return map
})

const parsedGraph = computed<WorkflowGraphData>(() => {
  try {
    return JSON.parse(props.graphJson || '{"nodes":[],"edges":[]}')
  } catch (err: unknown) {
    logWarn('WorkflowStatusGraph', '解析流程状态图 JSON 失败，已回退为空画布', err)
    return { nodes: [], edges: [] }
  }
})

const flowNodes = computed<Node[]>(() =>
  (parsedGraph.value.nodes || []).map((n) => ({
    id: n.id,
    type: 'workflowNode',
    position: n.position || { x: 100, y: 100 },
    draggable: false,
    selectable: false,
    connectable: false,
    data: {
      nodeType: n.type,
      label: n.label,
      config: n.config || {},
      execStatus: latestExecStatusMap.value[n.id] || ''
    }
  }))
)

const flowEdges = computed<Edge[]>(() =>
  (parsedGraph.value.edges || []).map((e) => ({
    id: e.id,
    source: e.source,
    target: e.target,
    sourceHandle: e.sourceHandle || undefined,
    label: e.label || undefined,
    animated: latestExecStatusMap.value[e.source] === 'COMPLETED'
  }))
)
</script>

<template>
  <div class="wf-status-graph">
    <div class="wf-status-graph__legend">
      <!-- 已完成 -->
      <span class="legend-item"><i class="dot dot--done" />{{ t('components.workflow.legendDone') }}</span>
      <!-- 等待审批 / 等待汇聚 -->
      <span class="legend-item"><i class="dot dot--wait" />{{ t('components.workflow.legendWait') }}</span>
      <!-- 执行中 -->
      <span class="legend-item"><i class="dot dot--run" />{{ t('components.workflow.legendRun') }}</span>
      <!-- 失败 / 驳回 -->
      <span class="legend-item"><i class="dot dot--fail" />{{ t('components.workflow.legendFail') }}</span>
      <!-- 未执行 -->
      <span class="legend-item"><i class="dot dot--idle" />{{ t('components.workflow.legendIdle') }}</span>
    </div>
    <div class="wf-status-graph__canvas">
      <VueFlow
        :nodes="flowNodes"
        :edges="flowEdges"
        :node-types="nodeTypes"
        :nodes-draggable="false"
        :nodes-connectable="false"
        :elements-selectable="false"
        fit-view
      >
        <Background color="#cbd5e1" :gap="18" />
      </VueFlow>
    </div>
  </div>
</template>

<style scoped>
.wf-status-graph {
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  overflow: hidden;
  background: var(--cudx-bg-subtle);
}

.wf-status-graph__legend {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 6px 12px;
  background: var(--cudx-bg-surface);
  border-bottom: 1px solid var(--cudx-border-color);
  font-size: 11.5px;
  color: var(--cudx-text-secondary);
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  display: inline-block;
}

.dot--done {
  background: #10b981;
}

.dot--wait {
  background: #f59e0b;
}

.dot--run {
  background: #3b82f6;
}

.dot--fail {
  background: #ef4444;
}

.dot--idle {
  background: #cbd5e1;
}

.wf-status-graph__canvas {
  height: 260px;
  width: 100%;
}
</style>
