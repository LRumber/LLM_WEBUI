import test from 'node:test'
import assert from 'node:assert/strict'
import { mergeConversationTimeline } from '../src/conversationTimeline.ts'

const at = seconds => `2026-12-01T10:00:${seconds}+08:00`
const job = { id: 'report-id', createdAt: at('20') }

test('shows the report between turns on reload and while a new reply is pending', () => {
  const prior = [
    { role: 'user', createdAt: at('10') },
    { role: 'assistant', createdAt: at('12') },
  ]
  for (const followup of [
    [{ role: 'user' }, { role: 'assistant' }],
    [{ role: 'user', createdAt: at('30') }, { role: 'assistant', createdAt: at('32') }],
  ]) {
    const entries = mergeConversationTimeline([...prior, ...followup], [job])
    assert.deepEqual(entries.map(row => row.job?.id ?? row.index), [0, 1, 'report-id', 2, 3])
  }
})

test('keeps a regenerated answer with its original turn and sorts multiple cards', () => {
  const entries = mergeConversationTimeline([
    { role: 'user', createdAt: at('10') },
    { role: 'assistant', createdAt: at('50') },
  ], [{ id: 'later', createdAt: at('30') }, job])
  assert.deepEqual(entries.map(row => row.job?.id ?? row.index), [0, 1, 'report-id', 'later'])
})
