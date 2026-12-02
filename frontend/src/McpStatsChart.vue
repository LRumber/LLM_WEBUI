<script setup lang="ts">
import { computed } from 'vue'
import { chartDevice, type McpStatsChart } from './mcpStats'

const props = defineProps<{ chart: McpStatsChart }>()
const palette = { min: '#5e85b5', mean: '#177d69', max: '#ab644b' }
const labels = { min: '最小值', mean: '平均值', max: '最大值' }
const points = computed(() => {
  const values = (['min', 'mean', 'max'] as const).flatMap(key => {
    const value = props.chart.metrics[key]
    return value === undefined ? [] : [{ key, value, label: labels[key], color: palette[key] }]
  })
  const scale = Math.max(...values.map(point => Math.abs(point.value))) || 1
  const low = Math.min(...values.map(point => point.value / scale))
  const high = Math.max(...values.map(point => point.value / scale))
  return values.map(point => ({ ...point, x: high === low ? 50 : 4 + 92 * ((point.value / scale) - low) / (high - low) }))
})
const format = (value: number) => new Intl.NumberFormat('zh-CN', {
  notation: value !== 0 && (Math.abs(value) < 0.001 || Math.abs(value) >= 1e6) ? 'scientific' : 'standard',
  maximumSignificantDigits: 8,
}).format(value)
</script>

<template>
  <figure class="mcp-chart">
    <figcaption><strong>{{ chartDevice(chart.device) }}统计图</strong><span>{{ chart.experiment }} · 统计范围，非时序曲线</span></figcaption>
    <div class="chart-axis" role="img" aria-label="统计值在最小值和最大值之间的位置">
      <span v-for="point in points" :key="point.key" class="chart-dot" :title="`${point.label}：${format(point.value)} ${chart.unit}`"
        :style="{ left: `${point.x}%`, backgroundColor: point.color }" />
    </div>
    <dl>
      <div v-for="point in points" :key="point.key">
        <dt><span class="chart-key" :style="{ backgroundColor: point.color }" />{{ point.label }}</dt>
        <dd>{{ format(point.value) }} {{ chart.unit }}</dd>
      </div>
    </dl>
  </figure>
</template>

<style scoped>
.mcp-chart { border: 1px solid #dbe6e3; border-radius: 10px; background: #f7faf9; padding: 14px 16px; margin: 12px 0 0; }
.mcp-chart figcaption span { margin-left: 12px; color: #5b6c67; font-size: 12px; overflow-wrap: anywhere; }
.chart-axis { height: 4px; border-radius: 3px; background: #c7d8d4; position: relative; margin: 22px 0 18px; }
.chart-dot { width: 11px; height: 11px; border-radius: 50%; position: absolute; top: 50%; transform: translate(-50%, -50%); border: 1px solid #fff; }
.mcp-chart dl { display: flex; flex-wrap: wrap; gap: 8px 20px; margin: 0; }
.mcp-chart dl div { display: grid; gap: 3px; }
.mcp-chart dt { color: #5b6c67; font-size: 12px; }
.mcp-chart dd { margin: 0; font-variant-numeric: tabular-nums; }
.chart-key { display: inline-block; width: 7px; height: 7px; margin-right: 5px; border-radius: 50%; }
</style>
