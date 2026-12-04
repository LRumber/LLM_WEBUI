<script setup lang="ts">
import { workspaceLink } from './workspaceNavigation'
import { computed, nextTick, onMounted, ref } from 'vue'
import { ArrowLeft, Blocks, Plus, Search } from 'lucide-vue-next'

type Resource = {
  id: string; kind: string; title: string; description: string; version: string
  mcpUrl: string | null; publisher: string; owned: boolean; authMode: 'none' | 'bearer' | null; mcpApproved: boolean
  scope: string | null; teamIds: string[]; mcpPaused: boolean
}
type Team = { id: string; name: string }
type Tool = { name: string; description: string; chatSupported: boolean }

const { returnTo = '/app' } = defineProps<{ returnTo?: string }>()

const resources = ref<Resource[]>([])
const filter = ref<'all' | 'mine'>('all')
const filters = [{ key: 'all', label: '全部 MCP' }, { key: 'mine', label: '我的发布' }] as const
const keyword = ref('')
const editing = ref(false)
const editedResource = ref<Resource | null>(null)
const formElement = ref<HTMLFormElement | null>(null)
const detailElement = ref<HTMLElement | null>(null)
const form = ref({ title: '', version: '1.0.0', description: '', mcpUrl: '', authMode: 'none', key: '', scope: 'private', teamIds: [] as string[] })
const teams = ref<Team[]>([])
const teamError = ref('')
const addressChanged = computed(() => !!editedResource.value && form.value.mcpUrl.trim() !== editedResource.value.mcpUrl)
const keepKey = computed(() => editedResource.value?.authMode === 'bearer' && !addressChanged.value)
const replacingKey = ref(false)
const busy = ref(false)
const loading = ref(true)
const error = ref('')
const notice = ref('')
const selectedId = ref('')
const checking = ref(false)
const checkResult = ref<{ id: string; message: string; failed: boolean } | null>(null)
const detected = ref<Tool[]>([])
const chatTools = ref<string[]>([])
const workflowTools = ref<string[]>([])
const reportTools = ['list_experiments', 'get_experiment_context', 'list_report_templates',
  'prepare_report', 'render_report_document', 'read_report_artifact']
const reportReviewTools = ['start_report_preview', 'get_report_preview', 'update_report_preview']
const detectedReportTools = computed(() => reportReviewTools.every(name => detected.value.some(tool => tool.name === name))
  ? [...reportTools, ...reportReviewTools] : reportTools)
const supportsReport = computed(() => reportTools.every(name => detected.value.some(tool => tool.name === name)))
const scopeNames: Record<string, string> = { private: '仅自己', teams: '指定团队', everyone: '全员' }
const visible = computed(() => {
  const search = keyword.value.trim().toLowerCase()
  return resources.value.filter(item => item.kind === 'mcp' && (filter.value === 'all' || item.owned)
    && [item.title, item.description, item.publisher].some(value => value?.toLowerCase().includes(search)))
})
const selected = computed(() => resources.value.find(item => item.id === selectedId.value && item.kind === 'mcp'))
const config = computed(() => selected.value?.mcpUrl ? JSON.stringify({
  mcpServers: { [`workshop-${selected.value.id.slice(0, 8)}`]: { url: selected.value.mcpUrl } },
}, null, 2) : '')

async function check(response: Response) {
  if (!response.ok) {
    const payload = await response.json().catch(() => ({}))
    throw new Error(payload.message || `请求失败（${response.status}）`)
  }
  return response
}

async function refresh() {
  loading.value = true
  try {
    const response = await check(await fetch('/api/workshop'))
    resources.value = await response.json()
  } catch (cause) {
    error.value = (cause as Error).message
  } finally {
    loading.value = false
  }
}

async function openForm(item: Resource | null = null) {
  editedResource.value = item
  replacingKey.value = false
  form.value = item ? {
    title: item.title, version: item.version, description: item.description, mcpUrl: item.mcpUrl ?? '',
    authMode: item.authMode ?? '', key: '', scope: item.scope ?? '', teamIds: [...item.teamIds],
  } : { title: '', version: '1.0.0', description: '', mcpUrl: '', authMode: 'none', key: '', scope: 'private', teamIds: [] }
  editing.value = true
  error.value = ''
  notice.value = ''
  await nextTick()
  formElement.value?.scrollIntoView({ block: 'nearest' })
  formElement.value?.querySelector('input')?.focus({ preventScroll: true })
  teamError.value = ''
  try { teams.value = await (await check(await fetch('/api/teams'))).json() }
  catch (cause) { teamError.value = (cause as Error).message }
}

function closeForm() {
  editing.value = false
  editedResource.value = null
  form.value.key = ''
}

async function saveMcp() {
  const item = editedResource.value
  const { authMode, key, scope, teamIds, ...details } = form.value
  error.value = ''
  notice.value = ''
  try {
    const address = new URL(details.mcpUrl)
    if (!/^https?:\/\/[^/?#]+\//i.test(details.mcpUrl) || /[?#\s]/.test(details.mcpUrl)
      || address.username || address.password) throw new Error()
  } catch {
    error.value = '请填写完整的 HTTP(S) MCP 地址，例如 https://内网服务/mcp。地址中请勿填写凭据、查询参数或片段。'
    return
  }
  const newKey = keepKey.value && !replacingKey.value ? '' : key
  if (authMode === 'bearer' && newKey && !/^[!-~]{1,4096}$/.test(newKey)) {
    error.value = '请填写有效的 MCP Key，省略 Bearer 前缀和空格。'
    return
  }
  if (scope === 'teams' && !teamIds.length) {
    error.value = '请至少选择一个你所在的团队。'
    return
  }
  const fields = { ...details, ...(scope && { scope }), ...(authMode && { authMode }), ...(authMode === 'bearer' && newKey && { key: newKey }) }
  busy.value = true
  checkResult.value = null
  try {
    if (item) {
      await check(await fetch(`/api/workshop/${item.id}/mcp`, { method: 'PUT',
        headers: { 'Content-Type': 'application/json', 'X-Workshop-Action': 'edit-mcp' },
        body: JSON.stringify({ ...fields, teamIds: scope === 'teams' ? teamIds : [] }) }))
      selectedId.value = item.id
      notice.value = addressChanged.value ? '新地址已保存，请重新测试连接并选择工具。' : '修改已保存。'
    } else {
      const data = new FormData()
      data.set('kind', 'mcp')
      for (const [name, value] of Object.entries(fields)) data.set(name, value)
      if (scope === 'teams') for (const id of teamIds) data.append('teamIds', id)
      const response = await check(await fetch('/api/workshop', {
        method: 'POST', headers: { 'X-Workshop-Action': 'publish' }, body: data,
      }))
      selectedId.value = (await response.json()).id
      notice.value = '已发布。请在条目详情测试连接并选择要启用的工具。'
    }
    closeForm()
    filter.value = 'mine'
    keyword.value = ''
    await refresh()
    await nextTick()
    detailElement.value?.scrollIntoView({ block: 'start' })
    detailElement.value?.querySelector<HTMLButtonElement>('.connection-test')?.focus({ preventScroll: true })
  } catch (cause) {
    error.value = (cause as Error).message
  } finally {
    busy.value = false
  }
}

async function testConnection(item: Resource) {
  checking.value = true
  checkResult.value = null
  try {
    const response = await check(await fetch(`/api/workshop/${item.id}/mcp/check`, {
      method: 'POST', headers: { 'X-Workshop-Action': 'check-mcp' },
    }))
    const result = await response.json() as { tools: Tool[]; chatTools: string[]; workflowTools: string[] }
    detected.value = result.tools
    chatTools.value = result.chatTools.filter(name => result.tools.some(tool => tool.name === name && tool.chatSupported))
    workflowTools.value = result.workflowTools.filter(name => result.tools.some(tool => tool.name === name))
    checkResult.value = { id: item.id, message: `连接成功。服务返回 ${result.tools.length} 个工具。`, failed: false }
  } catch (cause) {
    checkResult.value = { id: item.id, message: (cause as Error).message, failed: true }
  } finally {
    checking.value = false
  }
}

async function saveTools(item: Resource) {
  checking.value = true
  try {
    await check(await fetch(`/api/workshop/${item.id}/mcp/tools`, {
      method: 'PUT', headers: { 'Content-Type': 'application/json', 'X-Workshop-Action': 'save-mcp-tools' },
      body: JSON.stringify({ tools: chatTools.value, workflowTools: workflowTools.value }),
    }))
    checkResult.value = { id: item.id, message: '工具设置已保存。', failed: false }
    await refresh()
  } catch (cause) {
    checkResult.value = { id: item.id, message: (cause as Error).message, failed: true }
  } finally {
    checking.value = false
  }
}

async function withdraw(item: Resource) {
  if (!window.confirm(`下架「${item.title}」？`)) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await check(await fetch(`/api/workshop/${item.id}`, {
      method: 'DELETE', headers: { 'X-Workshop-Action': 'withdraw' },
    }))
    selectedId.value = ''
    notice.value = '条目已下架。已经配置的客户端直连由服务维护方停用。'
    await refresh()
  } catch (cause) {
    error.value = (cause as Error).message
  } finally {
    busy.value = false
  }
}

async function copyConfig() {
  try {
    await navigator.clipboard.writeText(config.value)
    notice.value = '已复制接入示例。'
  } catch {
    error.value = '无法访问剪贴板，请手动选中并复制。'
  }
}

onMounted(refresh)
</script>

<template>
  <main class="workshop-page">
    <nav class="workshop-nav" aria-label="工作台导航">
      <a class="back" :href="returnTo"><ArrowLeft :size="18" /> 返回工作台</a>
      <a class="back" :href="workspaceLink('/app/agents', returnTo)">智能体</a>
    </nav>
    <header class="workshop-header">
      <div><h1>MCP 工具</h1><p>发现、发布和复用内网 MCP 工具。已授权的工具可在网页版对话里按需调用。</p></div>
      <button class="primary-button" type="button" :disabled="busy" @click="openForm()"><Plus :size="17" />发布 MCP</button>
    </header>

    <p v-if="error" role="alert" class="workshop-error">{{ error }}</p>
    <p v-if="notice" role="status" class="workshop-notice">{{ notice }}</p>

    <form v-if="editing" ref="formElement" class="workshop-panel publish-form" @submit.prevent="saveMcp">
      <h2>{{ editedResource ? '编辑 MCP' : '发布 MCP' }}</h2>
      <fieldset :disabled="busy">
        <div class="field-row">
          <label>资源名称 <input v-model.trim="form.title" required maxlength="100" placeholder="例如：试验报告生成" /></label>
          <label>版本 <input v-model.trim="form.version" required maxlength="40" /></label>
        </div>
        <label>使用说明 <textarea v-model.trim="form.description" required maxlength="2000" rows="3" /></label>
        <label>MCP 服务地址 <input v-model.trim="form.mcpUrl" type="url" maxlength="1000" required placeholder="https://内网服务/mcp" /></label>
        <small v-if="addressChanged">更换地址会清除旧 Key 和工具设置，请重新测试并选择工具。</small>
        <label>共享范围
          <select v-model="form.scope">
            <option v-if="editedResource && !editedResource.scope" value="">保留原组织范围</option>
            <option value="private">仅自己</option>
            <option value="teams">指定团队</option>
            <option value="everyone">全员</option>
          </select>
        </label>
        <div v-if="form.scope === 'teams'" class="team-options">
          <p v-if="teamError" role="alert">{{ teamError }}</p>
          <p v-else-if="!teams.length">你当前没有可选团队。</p>
          <label v-for="team in teams" :key="team.id">
            <input v-model="form.teamIds" type="checkbox" :value="team.id" />
            <span>{{ team.name }}</span>
          </label>
        </div>
        <label>认证方式
          <select v-model="form.authMode">
            <option v-if="editedResource && !editedResource.authMode" value="">沿用当前配置</option>
            <option value="none">无认证</option>
            <option value="bearer">MCP Key（Bearer）</option>
          </select>
        </label>
        <div v-if="form.authMode === 'bearer' && keepKey && !replacingKey" class="credential-state">
          <div><strong>MCP Key 已配置</strong><small>本次保存将保留原 Key。</small></div>
          <button type="button" class="secondary-button" @click="replacingKey = true">更换 Key</button>
        </div>
        <label v-if="form.authMode === 'bearer' && (!keepKey || replacingKey)">MCP Key
          <input v-model.trim="form.key" type="password" autocomplete="new-password" maxlength="4096" required />
          <small>填写服务提供方给你的 Key，省略 Bearer 前缀。Key 由平台加密保存。</small>
        </label>
        <button v-if="form.authMode === 'bearer' && keepKey && replacingKey" type="button" class="secondary-button"
          @click="replacingKey = false; form.key = ''">保留原 Key</button>
        <small v-if="form.authMode === 'none' && keepKey">保存为无认证会清除原 Key。</small>
        <div class="form-actions">
          <button class="primary-button" type="submit">{{ busy ? '正在提交…' : editedResource ? '保存修改' : '发布' }}</button>
          <button class="secondary-button" type="button" @click="closeForm">取消</button>
        </div>
      </fieldset>
    </form>

    <div class="workshop-toolbar">
      <div class="filters" aria-label="资源类型">
        <button v-for="tab in filters" :key="tab.key" type="button" :aria-pressed="filter === tab.key" @click="filter = tab.key">{{ tab.label }}</button>
      </div>
      <label class="search"><Search :size="17" /><input v-model="keyword" aria-label="搜索资源" placeholder="搜索工具或发布者" /></label>
    </div>

    <p v-if="loading">正在加载资源…</p>
    <p v-else-if="!visible.length && !error" class="workshop-panel">没有符合条件的资源。</p>
    <div class="resource-grid">
      <article v-for="item in visible" :key="item.id" class="workshop-panel resource-card-shell" :class="{ selected: item.id === selectedId }">
        <button type="button" class="resource-card" :aria-pressed="item.id === selectedId" @click="selectedId = item.id">
          <span class="resource-kind"><Blocks :size="17" /> MCP · {{ item.version }}</span>
          <strong>{{ item.title }}</strong>
          <span class="excerpt">{{ item.description }}</span>
          <small>{{ item.publisher }}</small>
          <small>{{ item.scope ? scopeNames[item.scope] : '原组织范围' }}<template v-if="item.mcpPaused"> · 平台已暂停</template></small>
        </button>
        <button v-if="item.owned" type="button" class="secondary-button" :disabled="busy" @click="openForm(item)">编辑</button>
      </article>
    </div>

    <section v-if="selected" ref="detailElement" class="workshop-panel resource-detail" aria-labelledby="workshop-detail-title">
      <div class="detail-heading"><h2 id="workshop-detail-title">{{ selected.title }}</h2><button v-if="selected.owned" type="button" class="secondary-button" :disabled="busy" @click="withdraw(selected)">下架</button></div>
      <p class="resource-description">{{ selected.description }}</p>
      <template v-if="selected.owned">
        <p>{{ selected.mcpPaused ? '平台已暂停调用。' : selected.mcpApproved ? '已启用平台工具。' : '请测试连接并启用所需工具。' }}</p>
        <button v-if="!selected.mcpPaused" type="button" class="primary-button connection-test" :disabled="checking || busy" @click="testConnection(selected)">
          {{ checking ? '正在处理…' : '测试连接并加载工具' }}
        </button>
        <p v-if="checkResult?.id === selected.id" :role="checkResult.failed ? 'alert' : 'status'"
          :class="checkResult.failed ? 'workshop-error' : 'workshop-notice'">{{ checkResult.message }}</p>
        <div v-if="checkResult?.id === selected.id && !checkResult.failed && detected.length" class="tool-settings">
          <nav class="tool-actions" aria-label="工具设置">
            <button v-if="supportsReport" type="button" class="secondary-button" :disabled="checking"
              @click="workflowTools = Array.from(new Set([...workflowTools, ...detectedReportTools]))">选中试验报告助手所需工具</button>
            <button type="button" class="primary-button" :disabled="checking || chatTools.length > 16 || workflowTools.length > 16" @click="saveTools(selected)">保存工具设置</button>
          </nav>
          <div v-for="tool in detected" :key="tool.name">
            <strong>{{ tool.name }}</strong><small>{{ tool.description }}</small>
            <label><input v-model="chatTools" type="checkbox" :value="tool.name" :disabled="!tool.chatSupported || checking" />聊天自动调用</label>
            <label><input v-model="workflowTools" type="checkbox" :value="tool.name" :disabled="checking" />智能体工作区调用</label>
          </div>
        </div>
      </template>
      <p>其他客户端可按服务维护方说明配置认证。团队和全员共享范围适用于 LM_web。</p>
      <pre>{{ config }}</pre>
      <button type="button" class="secondary-button" @click="copyConfig">复制接入示例</button>
    </section>
  </main>
</template>

<style scoped>
.workshop-page { --workshop-ink: #182629; --workshop-muted: #546668; --workshop-line: #dce6e4; --workshop-accent: #086957; width: 100%; height: 100dvh; overflow-y: auto; margin: 0 auto; padding: 30px max(20px, calc((100% - 1120px)/2)) 64px; background: #f5f8f7; color: var(--workshop-ink); }
.back, .resource-kind, .search, .workshop-page .primary-button { display: inline-flex; align-items: center; gap: 8px; }
.back { color: var(--workshop-accent); text-decoration: none; font-weight: 600; }
.workshop-header, .workshop-toolbar, .detail-heading { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
.workshop-header { margin: 26px 0 22px; padding: clamp(20px, 4vw, 38px); border: 1px solid #d8ebe5; border-radius: 22px; background: linear-gradient(115deg,#e9f7f2 0%,#fafffd 84%); }
.workshop-header h1, .workshop-panel h2 { margin: 0; }
.workshop-header h1 { font-size: clamp(26px, 4vw, 38px); letter-spacing: -.025em; }
.workshop-header p { margin: 8px 0 0; color: var(--workshop-muted); }
.workshop-panel { border: 1px solid var(--workshop-line); border-radius: 17px; background: #fff; padding: 22px; box-shadow: 0 6px 20px #193d3510; }
.workshop-page .primary-button, .workshop-page .secondary-button { min-height: 38px; padding: 8px 14px; font: inherit; font-weight: 600; border-radius: 9px; cursor: pointer; }
.workshop-page .primary-button { background: var(--workshop-accent); border: 1px solid var(--workshop-accent); color: #fff; }
.workshop-page .secondary-button { background: #fff; border: 1px solid var(--workshop-line); color: var(--workshop-accent); }
.workshop-page button:focus-visible, .workshop-page input:focus-visible, .workshop-page select:focus-visible, .workshop-page textarea:focus-visible { outline: 2px solid #229580; outline-offset: 2px; }
.workshop-page button:disabled { opacity: .55; cursor: default; }
.credential-state { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 10px; padding: 12px 14px; border-radius: 10px; background: #eef7f3; color: #165849; }
.credential-state small { display: block; margin-top: 3px; }
.publish-form { display: grid; gap: 14px; margin-bottom: 22px; }
.publish-form fieldset { display: grid; gap: 14px; margin: 0; border: 0; padding: 0; min-width: 0; }
.form-actions { display: flex; gap: 8px; }
.tool-settings { display: grid; gap: 9px; margin-block: 14px; }
.tool-actions { display: flex; gap: 8px; flex-wrap: wrap; }
.tool-settings > div { padding: 12px 14px; border: 1px solid var(--workshop-line); border-radius: 10px; background: #fbfdfc; }
.tool-settings > button { justify-self: start; }
.tool-settings label { display: inline-flex; gap: 5px; margin-right: 12px; }
.tool-settings small { display: block; margin: 3px 0; overflow-wrap: anywhere; }
.publish-form label { display: grid; gap: 6px; }
.publish-form button { justify-self: start; }
.field-row { display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 12px; }
.publish-form input:not([type="checkbox"]), .publish-form select, .publish-form textarea, .search input { font: inherit; border: 1px solid var(--workshop-line); border-radius: 9px; padding: 9px 12px; min-width: 0; color: var(--workshop-ink); background: #fbfdfc; }
.team-options { display: grid; gap: 8px; justify-items: start; }
.publish-form .team-options label { display: flex; align-items: center; gap: 8px; max-width: 100%; cursor: pointer; }
.team-options input { flex: none; margin: 0; }
.team-options span { overflow-wrap: anywhere; }
.workshop-toolbar { margin: 18px 0; }
.filters { display: flex; flex-wrap: wrap; gap: 3px; padding: 4px; border: 1px solid var(--workshop-line); border-radius: 11px; background: #eaf1ee; }
.filters button { border: 1px solid transparent; background: transparent; border-radius: 8px; padding: 8px 12px; cursor: pointer; color: var(--workshop-muted); }
.filters button[aria-pressed=true] { border-color: var(--workshop-line); background: #fff; color: var(--workshop-accent); font-weight: 650; }
.workshop-nav { display: flex; justify-content: space-between; align-items: center; gap: 12px; }
.resource-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 245px), 1fr)); gap: 12px; }
.resource-card-shell { display: flex; flex-direction: column; align-items: start; gap: 10px; }
.resource-card-shell { transition: border-color .15s, box-shadow .15s; }
.resource-card-shell:hover, .resource-card-shell.selected { border-color: #78b8a8; box-shadow: 0 7px 22px #193d3518; }
.resource-card-shell.selected { background: #f2faf7; }
.resource-card { display: grid; gap: 9px; text-align: left; cursor: pointer; min-width: 0; width: 100%; padding: 0; background: transparent; color: inherit; border: 0; }
.resource-card strong, .resource-description { overflow-wrap: anywhere; }
.resource-kind { color: var(--workshop-accent); font-size: .84rem; font-weight: 630; }
.excerpt { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; overflow-wrap: anywhere; }
.resource-detail { margin-top: 18px; scroll-margin-top: 18px; }
.resource-description { white-space: pre-wrap; }
.resource-detail pre { overflow-x: auto; background: #f1f5f9; padding: 12px; border-radius: 6px; }
.checksum { overflow-wrap: anywhere; }
.workshop-error { color: #a32127; }
.workshop-notice { color: #186a4a; }
</style>
