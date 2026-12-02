import test from 'node:test'
import assert from 'node:assert/strict'
import { isReportGenerationRequest } from '../src/reportSkill.ts'

test('recognizes explicit report requests and keeps questions in ordinary chat', () => {
  for (const text of ['生成报告预览', '生成 Word 报告', '帮我生成一份 Word 报告。', '请把这场试验导出 Word 文件', '麻烦帮我生成试验报告', '生成Ｗｏｒｄ']) {
    assert.equal(isReportGenerationRequest(text), true, text)
  }
  for (const text of ['怎么生成 Word 报告？', '不要生成 Word 报告', '能生成 Word 报告吗？', '先分析一下，再生成 Word 报告']) {
    assert.equal(isReportGenerationRequest(text), false, text)
  }
})

test('confirmation phrases do not activate a new report card', () => {
  for (const text of ['确认生成', '我确认生成 Word 报告！', '确认', '取消生成']) {
    assert.equal(isReportGenerationRequest(text), false, text)
  }
})
