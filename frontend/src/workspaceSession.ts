export function observeWorkspaceSession(
  browser: Pick<Window, 'fetch' | 'location'>,
  onExpired: () => void,
) {
  const originalFetch = browser.fetch
  const send = originalFetch.bind(browser)
  let active = true
  let check: Promise<boolean> | undefined

  const observedFetch: typeof fetch = async (input, init) => {
    const response = await send(input, init)
    if (!active || response.status !== 401) return response
    const url = new URL(typeof input === 'string' || input instanceof URL ? input : input.url, browser.location.href)
    if (url.origin !== browser.location.origin || !url.pathname.startsWith('/api/')
      || /^\/api\/(auth|admin|v1)(\/|$)/.test(url.pathname)) return response

    check ??= send('/api/auth/me', { cache: 'no-store' })
      .then(result => result.status === 401, () => false)
      .finally(() => { check = undefined })
    if (await check && active) onExpired()
    return response
  }

  browser.fetch = observedFetch
  return () => {
    active = false
    if (browser.fetch === observedFetch) browser.fetch = originalFetch
  }
}

const draftKey = (userId: number) => `lm-expired-chat-draft:${userId}`
export type ExpiredChatDraft = { text: string; conversationId: string | null }

export function saveExpiredChatDraft(storage: Storage, userId: number, draft: ExpiredChatDraft) {
  try {
    if (draft.text.trim()) storage.setItem(draftKey(userId), JSON.stringify(draft))
  } catch { /* Storage may be disabled. */ }
}

export function readExpiredChatDraft(storage: Storage, userId: number): ExpiredChatDraft | undefined {
  try {
    const draft = JSON.parse(storage.getItem(draftKey(userId)) ?? 'null')
    if (typeof draft?.text === 'string' && draft.text.trim()
      && (draft.conversationId === null || typeof draft.conversationId === 'string')) return draft
  } catch { /* An unavailable or malformed draft does not prevent login. */ }
}

export function clearExpiredChatDraft(storage: Storage, userId: number) {
  try { storage.removeItem(draftKey(userId)) } catch { /* Storage may be disabled. */ }
}
