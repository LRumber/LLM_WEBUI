import assert from 'node:assert/strict'
import test from 'node:test'
import { parseMcpStats } from '../src/mcpStats.ts'

test('extracts a device statistics chart while preserving the chat reply', () => {
  const block = { device: 'vacuum', experiment: 'K5-01', unit: 'Pa', metrics: { min: 1e-8, mean: 2e-8, max: 3e-8 } }
  const result = parseMcpStats(['真空度统计：', '', '```lmweb-mcp-stats', JSON.stringify(block), '```'].join('\n'))
  assert.deepEqual(result, { text: '真空度统计：', charts: [block] })
})

test('rejects invalid devices and fabricated string values', () => {
  const data = [
    { device: 'unknown', experiment: 'X', unit: 'Pa', metrics: { min: 1, max: 2 } },
    { device: 'cryo', experiment: 'X', unit: 'C', metrics: { min: '0', max: '5' } },
  ]
  assert.deepEqual(parseMcpStats(data.map(item => ['```lmweb-mcp-stats', JSON.stringify(item), '```'].join('\n')).join('\n\n')).charts, [])
})
