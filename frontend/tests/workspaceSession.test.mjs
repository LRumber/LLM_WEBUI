import test from 'node:test'
import assert from 'node:assert/strict'
import { clearExpiredChatDraft, observeWorkspaceSession, readExpiredChatDraft, saveExpiredChatDraft } from '../src/workspaceSession.ts'

const browserWith = fetch => ({ fetch, location: new URL('https://workspace.test/app') })

test('concurrent workspace 401s confirm expiry once and uninstall the observer', async () => {
  const requests = []
  const original = async path => {
    requests.push(path)
    return { status: 401 }
  }
  const browser = browserWith(original)
  let expired = 0
  const stop = observeWorkspaceSession(browser, () => { expired++; stop() })
  await Promise.all([browser.fetch('/api/chat/stream'), browser.fetch('/api/developer/feedback')])
  assert.deepEqual(requests, ['/api/chat/stream', '/api/developer/feedback', '/api/auth/me'])
  assert.equal(expired, 1)
  assert.equal(browser.fetch, original)
})

test('other 401s, forbidden responses and network errors do not navigate to login', async () => {
  let checks = 0
  const browser = browserWith(async path => {
    if (path === '/api/auth/me') { checks++; return { status: 200 } }
    if (path === '/api/network') throw new Error('network')
    return { status: path === '/api/forbidden' ? 403 : 401 }
  })
  const stop = observeWorkspaceSession(browser, () => assert.fail('unexpected session expiry'))
  for (const path of ['/api/admin/auth/me', '/api/v1/models', '/api/auth/options',
    'https://elsewhere.test/api/chat', '/api/chat/stream', '/api/forbidden']) {
    const response = await browser.fetch(path)
    assert.equal(response.status, path === '/api/forbidden' ? 403 : 401)
  }
  await assert.rejects(browser.fetch('/api/network'), /network/)
  assert.equal(checks, 1)
  stop()
})

test('an expired chat draft is available only for the same account and can be consumed', () => {
  const data = new Map()
  const storage = { setItem: (k, v) => data.set(k, v), getItem: k => data.get(k), removeItem: k => data.delete(k) }
  const draft = { text: '  unfinished message\nsecond line', conversationId: 'chat-1' }
  saveExpiredChatDraft(storage, 10, draft)
  assert.equal(readExpiredChatDraft(storage, 20), undefined)
  assert.deepEqual(readExpiredChatDraft(storage, 10), draft)
  clearExpiredChatDraft(storage, 10)
  assert.equal(readExpiredChatDraft(storage, 10), undefined)
})
