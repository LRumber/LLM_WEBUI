<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { reportRequest } from './reportSkill'

interface Service {
  id: string; title: string; url: string; paused: boolean; reason: string | null
  outcome: string | null; checkedAt: string | null; failures: number; timeouts: number
}
const root = '/api/admin/workshop/mcp-operations'
const services = ref<Service[]>([])
const networks = ref('')
const busy = ref(false)
const error = ref('')
const notice = ref('')
const pausing = ref('')
const reason = ref('')
const outcomes: Record<string, string> = { ok: '正常', error: '失败', timeout: '超时', blocked: '连接规则拦截' }

async function load() {
  busy.value = true
  error.value = ''
  try {
    const [rows, rules] = await Promise.all([reportRequest<Service[]>(root), reportRequest<string[]>(root + '/networks')])
    services.value = rows
    networks.value = rules.join('\n')
  } catch (e) { error.value = (e as Error).message }
  finally { busy.value = false }
}
async function update(path: string, action: string, body: unknown, message: string) {
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await reportRequest<void>(root + path, { method: 'PUT',
      headers: { 'Content-Type': 'application/json', 'X-Workshop-Action': action },
      body: JSON.stringify(body) })
    pausing.value = ''
    notice.value = message
    await load()
  } catch (e) { error.value = (e as Error).message }
  finally { busy.value = false }
}
function saveNetworks() {
  void update('/networks', 'save-mcp-networks', networks.value.split(/[\s,，]+/).filter(Boolean), '连接规则已保存。')
}
function toggle(service: Service, paused: boolean) {
  void update('/' + service.id + '/pause', 'set-mcp-pause', { paused, reason: reason.value },
    paused ? '已暂停该服务。' : '已恢复该服务。')
}
onMounted(load)
</script>

<template>
  <section class="chat-mcp-admin">
    <h2>连接规则</h2>
    <p>规则检查 MCP 服务地址中的 IP。例如服务地址是 <code>http://192.168.10.24:8000/mcp</code>，可填写 <code>192.168.10.0/24</code>。每行填一个 IP 或网段。</p>
    <form @submit.prevent="saveNetworks">
      <label>允许连接的 MCP 服务 IP 和网段
        <textarea v-model="networks" :disabled="busy" rows="5" placeholder="192.168.10.0/24&#10;10.12.2.18" />
      </label>
      <button type="submit" :disabled="busy">保存连接规则</button>
    </form>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <h2 class="service-status-heading">服务运行情况</h2>
    <button type="button" :disabled="busy" @click="load">刷新状态</button>
    <p v-if="!services.length">暂无已登记的 MCP。</p>
    <article v-for="service in services" :key="service.id">
      <strong>{{ service.title }}</strong><small>{{ service.url }}</small>
      <p>{{ service.paused ? '已暂停' : outcomes[service.outcome ?? ''] ?? '暂无连接记录' }}
        <small v-if="service.checkedAt">最近记录 {{ new Date(service.checkedAt).toLocaleString() }} · 失败 {{ service.failures }} 次（含超时 {{ service.timeouts }} 次）</small>
      </p>
      <p v-if="service.paused && service.reason">{{ service.reason }}</p>
      <button v-if="service.paused" type="button" :disabled="busy" @click="toggle(service, false)">恢复调用</button>
      <button v-else type="button" :disabled="busy" @click="pausing = service.id; reason = ''">暂停调用</button>
      <form v-if="pausing === service.id" @submit.prevent="toggle(service, true)">
        <label>暂停原因 <input v-model.trim="reason" required maxlength="500" :disabled="busy" /></label>
        <button type="submit" :disabled="busy || !reason">确认暂停</button>
        <button type="button" :disabled="busy" @click="pausing = ''">取消</button>
      </form>
    </article>
  </section>
</template>

<style scoped>
.chat-mcp-admin { margin-top: 24px; }
.service-status-heading { margin-top: var(--admin-section-gap, 28px); padding-top: 20px; border-top: 1px solid #dce6e4; }
.chat-mcp-admin article { margin-block: 10px; padding: 16px 18px; border: 1px solid #dce6e4; border-radius: 13px; background: #fafdfb; }
.chat-mcp-admin small, .chat-mcp-admin label, .chat-mcp-admin textarea { display: block; margin: 6px 0; overflow-wrap: anywhere; }
.chat-mcp-admin p, .chat-mcp-admin small { color: #50645e; }
.chat-mcp-admin textarea, .chat-mcp-admin input { font: inherit; padding: 8px 10px; border: 1px solid #cbdcd5; border-radius: 9px; background: #fff; }
.chat-mcp-admin textarea { width: min(100%, 500px); }
.chat-mcp-admin button { margin-right: 8px; padding: 8px 12px; border-radius: 8px; border: 1px solid #c7d7cf; background: #f5faf7; color: #155e4d; cursor: pointer; }
.chat-mcp-admin button[type=submit] { background: #086957; border-color: #086957; color: #fff; }
</style>
