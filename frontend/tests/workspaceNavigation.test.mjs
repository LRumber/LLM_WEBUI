import { test } from 'node:test'
import assert from 'node:assert/strict'
import { workspaceReturnTarget, workspaceLink } from '../src/workspaceNavigation.ts'

const id = '005a161a-2a3d-459d-89e6-33f9301c6fb0'

test('side pages preserve the report workspace and active conversation', () => {
  for (const target of ['/app/report-agent', `/app/report-agent?conversation=${id}`, `/app?conversation=${id}`]) {
    const link = workspaceLink('/app/knowledge', target)
    assert.equal(workspaceReturnTarget(new URL(link, 'http://local').search), target)
  }
})

test('return links only permit chat workspaces and known parameters', () => {
  assert.equal(workspaceReturnTarget('?returnTo=https%3A%2F%2Fexample.test'), '/app')
  assert.equal(workspaceReturnTarget('?returnTo=%2Fapp%2Freport-agent%3Fconversation%3Dwrong%26unknown%3D1'), '/app/report-agent')
})
