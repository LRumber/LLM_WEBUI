export interface McpStatsChart {
  device: string
  experiment: string
  unit: string
  metrics: { min?: number; mean?: number; max?: number }
}

const devices: Record<string, string> = { vacuum: '真空度', cryo: '热沉', turntable: '转台', collimator: '平行光管' }
export const chartDevice = (kind: string) => devices[kind] ?? ''
const block = /(?:^|\n)\x60{3}lmweb-mcp-stats[ \t]*\r?\n([^\r\n]{1,1000})\r?\n\x60{3}(?=\r?\n|$)/g

export function parseMcpStats(content: string) {
  const charts: McpStatsChart[] = []
  const text = content.replace(block, (_, source: string) => {
    try {
      const item = JSON.parse(source)
      if (charts.length >= 4 || !Object.hasOwn(devices, item.device) || typeof item.experiment !== 'string'
          || item.experiment.length > 160 || typeof item.unit !== 'string' || item.unit.length > 12) return ''
      const metrics: McpStatsChart['metrics'] = {}
      for (const key of ['min', 'mean', 'max'] as const) {
        if (Number.isFinite(item.metrics?.[key])) metrics[key] = item.metrics[key]
      }
      if (Object.keys(metrics).length >= 2) charts.push({ device: item.device, experiment: item.experiment, unit: item.unit, metrics })
    } catch { /* Ignore invalid chart data. */ }
    return ''
  }).trimEnd()
  return { text, charts }
}
