import test from 'node:test'
import assert from 'node:assert/strict'
import { reportFilename } from '../src/reportSkill.ts'

test('uses the report filename supplied by the server', () => {
  const name = '光校试验运行报告.docx'
  assert.equal(reportFilename(`attachment; filename="old.docx"; filename*=UTF-8''${encodeURIComponent(name)}`, 'K5'), name)
})

test('uses the experiment code if the server filename cannot be parsed', () => {
  assert.equal(reportFilename("attachment; filename*=UTF-8''%XX", 'K5'), 'K5试验运行报告.docx')
})
