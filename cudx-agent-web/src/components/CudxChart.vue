<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { usePreferredReducedMotion, useResizeObserver } from '@vueuse/core'
import * as echarts from 'echarts/core'
import type { EChartsCoreOption, EChartsType } from 'echarts/core'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

echarts.use([BarChart, LineChart, PieChart, GridComponent, TooltipComponent, LegendComponent, CanvasRenderer])

defineOptions({ name: 'CudxChart' })

const props = withDefaults(
  defineProps<{
    /** ECharts 配置项 */
    option: EChartsCoreOption
    /** 图表容器高度 */
    height?: string
    /** 是否显示加载态 */
    loading?: boolean
  }>(),
  {
    height: '220px',
    loading: false
  }
)

const containerRef = ref<HTMLElement | null>(null)
const chartInstance = shallowRef<EChartsType | null>(null)
const preferredMotion = usePreferredReducedMotion()

function renderChart() {
  if (!chartInstance.value || !props.option) return
  const reducedMotion = preferredMotion.value === 'reduce'
  chartInstance.value.setOption(
    {
      animation: !reducedMotion,
      animationDuration: reducedMotion ? 0 : 300,
      ...props.option
    },
    { notMerge: true, lazyUpdate: true }
  )
}

function initChart() {
  if (!containerRef.value || chartInstance.value) return
  chartInstance.value = echarts.init(containerRef.value, undefined, { renderer: 'canvas' })
  renderChart()
}

function resize() {
  chartInstance.value?.resize()
}

useResizeObserver(containerRef, () => {
  if (!chartInstance.value && containerRef.value && containerRef.value.clientWidth > 0) {
    initChart()
    return
  }
  chartInstance.value?.resize()
})

watch(
  () => props.option,
  () => {
    renderChart()
  }
)

watch(preferredMotion, () => {
  renderChart()
})

onMounted(() => {
  initChart()
})

onBeforeUnmount(() => {
  chartInstance.value?.dispose()
  chartInstance.value = null
})

defineExpose({
  resize,
  getInstance: () => chartInstance.value
})
</script>

<template>
  <div v-loading="loading" class="cudx-chart" :style="{ height }">
    <div ref="containerRef" class="cudx-chart__canvas" />
  </div>
</template>

<style scoped>
.cudx-chart {
  width: 100%;
  min-width: 0;
  position: relative;
}

.cudx-chart__canvas {
  width: 100%;
  height: 100%;
}
</style>
