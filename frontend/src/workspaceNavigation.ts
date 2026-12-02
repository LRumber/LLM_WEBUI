export function workspaceReturnTarget(search: string) {
  const value = new URLSearchParams(search).get('returnTo')
  if (!value) return '/app'
  const [path, query] = value.split('?')
  if (path !== '/app' && path !== '/app/report-agent') return '/app'
  const safe = new URLSearchParams()
  const params = new URLSearchParams(query)
  for (const key of path === '/app' ? ['conversation'] : ['conversation', 'mcp', 'version']) {
    const parameter = params.get(key)
    if (parameter && (key === 'version' ? parameter.length <= 40 : /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(parameter))) {
      safe.set(key, parameter)
    }
  }
  return path + (safe.size ? '?' + safe.toString() : '')
}

export function workspaceLink(path: string, returnTo: string) {
  const url = new URL(path, 'http://localhost')
  url.searchParams.set('returnTo', returnTo)
  return url.pathname + url.search
}
