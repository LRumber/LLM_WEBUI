<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { Bot } from 'lucide-vue-next'
import ReportExperimentPicker from './ReportExperimentPicker.vue'
import { newReportRequestId, reportRequest, reportRoot, type ReportJob, type ReportAgent, type ReportExperiment, type ReportRetryDraft } from './reportSkill'

const props = defineProps<{ agent: ReportAgent; conversationId: string | null; model: string; experiment?: ReportExperiment | null; retry?: ReportRetryDraft | null; commandText?: string }>()
const emit = defineEmits<{ close: []; created: [job: ReportJob, origin: string | null] }>()
interface Template { id: string; name: string; contamination: boolean }
interface Preview {
  ready: boolean
  issues: string[]
  stages: { code: string; name: string; occurrence: number; startedAt: string; endedAt: string }[]
  contamination?: { status: 'ready' | 'missing' | 'unavailable'; provider: string | null; issues: string[] }
}
const base = `${reportRoot}/agents/${props.agent.id}`
const endpoint = (path: string, params: Record<string, string> = {}) => `${base}/${path}?${new URLSearchParams({ version: props.agent.version, ...params })}`
const requestId = newReportRequestId()
const experiments = ref<ReportExperiment[]>(props.experiment ? [props.experiment] : [])
const templates = ref<Template[]>([])
const code = ref(props.retry?.experimentCode ?? props.experiment?.code ?? '')
const templateId = ref<string | null>(props.retry?.templateId ?? null)
const preview = ref<Preview | null>(null)
const contamination = computed(() => preview.value?.contamination)
const selectedExperiment = computed(() => experiments.value.find(item => item.code === code.value))
const selectedTemplate = computed(() => templates.value.find(item => item.id === templateId.value))
const loading = ref(false)
const checking = ref(false)
const submitting = ref(false)
const error = ref('')
const previewError = ref('')
let checkVersion = 0
const canSubmit = computed(() => selectedExperiment.value && preview.value?.ready && selectedTemplate.value?.contamination &&
  contamination.value?.status === 'ready' && !checking.value && !submitting.value)

async function load() {
  loading.value = true
  error.value = ''
  try {
    const [availableExperiments, availableTemplates] = await Promise.all([
      props.experiment ? Promise.resolve([props.experiment]) : reportRequest<ReportExperiment[]>(endpoint('experiments')),
      reportRequest<Template[]>(endpoint('templates')),
    ])
    experiments.value = availableExperiments
    templates.value = availableTemplates.filter(item => item.contamination)
    if (code.value && !selectedExperiment.value) code.value = ''
    if (templateId.value !== null && !selectedTemplate.value) templateId.value = null
  } catch (ex) { error.value = (ex as Error).message }
  finally { loading.value = false }
}

async function check() {
  const revision = ++checkVersion
  preview.value = null
  previewError.value = ''
  checking.value = Boolean(code.value)
  if (!code.value) return
  try {
    const result = await reportRequest<Preview>(endpoint('preview', { code: code.value }))
    if (revision === checkVersion) preview.value = result
  } catch (ex) { if (revision === checkVersion) previewError.value = (ex as Error).message }
  finally { if (revision === checkVersion) checking.value = false }
}

async function submit() {
  if (!canSubmit.value) return
  submitting.value = true
  error.value = ''
  const origin = props.conversationId
  try {
    const job = await reportRequest<ReportJob>(`${reportRoot}/jobs`, {
      method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Workshop-Action': 'prepare-report-preview' },
      body: JSON.stringify({ requestId, resourceId: props.agent.id, version: props.agent.version,
        conversationId: origin, model: props.model, experimentCode: code.value, templateId: templateId.value, confirmed: true,
        commandText: props.commandText || undefined }),
    })
    emit('created', job, origin)
  } catch (ex) {
    if ((ex as { status?: number }).status === 409) await check()
    error.value = (ex as Error).message
  } finally { submitting.value = false }
}


watch(code, () => void check(), { flush: 'sync' })
onMounted(() => { void load(); if (code.value) void check() })
</script>

<template>
  <article class="message assistant" aria-label="确认试验报告信息">
    <div class="message-avatar"><Bot :size="17" aria-hidden="true" /></div>
    <div class="message-column message-body report-flow">
    <header><strong>确认报告信息</strong>
      <button type="button" class="report-secondary" :disabled="submitting" @click="emit('close')">取消</button>
    </header>
    <p v-if="retry">核对或修改信息后，生成一版新的报告预览。</p>
    <p v-else>核对试验、阶段、模板和污染测试记录后，先生成报告预览。</p>
    <p v-if="loading" role="status">正在读取试验和模板…</p>
    <p v-if="error" class="report-error" role="alert">{{ error }}</p>
    <button v-if="error && !templates.length && !loading" class="report-secondary" type="button" @click="load">重新加载</button>
    <form v-if="!loading" @submit.prevent="submit">
      <fieldset :disabled="submitting">
        <p v-if="experiment || retry"><strong>当前试验</strong> {{ retry?.experimentCode ?? experiment?.code }} · {{ selectedExperiment?.name }}</p>
        <ReportExperimentPicker v-else v-model="code" :experiments="experiments" />
        <p v-if="retry && !code && !error" class="report-error">这场试验已不在可用列表中。</p>
        <p v-if="selectedExperiment">试验时间：{{ selectedExperiment.startedAt || '待确认' }} 至 {{ selectedExperiment.finishedAt || '待确认' }}</p>
        <div v-if="code" class="report-preview">
          <div class="report-preview-title"><strong>数据库阶段</strong><button type="button" class="report-secondary" :disabled="checking" @click="check">重新检查记录</button></div>
          <p v-if="checking" role="status">正在检查阶段和污染测试记录…</p>
          <p v-if="previewError" class="report-error" role="alert">{{ previewError }}</p>
          <template v-if="preview">
            <p v-if="preview.ready">阶段检查通过；提交后将检查设备数据。</p>
            <div v-else class="report-error" role="alert"><p>请到采集智能体补录或确认，然后重新检查。</p><ul><li v-for="(issue, index) in preview.issues" :key="index">{{ issue }}</li></ul></div>
            <ul v-if="preview.stages.length" class="report-stages" aria-label="已保存阶段">
              <li v-for="(stage, index) in preview.stages" :key="index"><strong>{{ stage.name || stage.code }}{{ stage.occurrence > 1 ? `（第${stage.occurrence}次）` : '' }}</strong><span>{{ stage.startedAt || '未记录' }} 至 {{ stage.endedAt || '未记录' }}</span></li>
            </ul>
          </template>
        </div>
        <section v-if="preview" class="report-contamination" aria-label="污染测试记录">
          <strong>污染测试记录</strong>
          <p v-if="contamination?.status === 'ready'">
            已确认 · {{ contamination.provider === 'internal' ? '我方提供' : '产品测试方提供' }}
          </p>
          <ul v-else-if="contamination" class="report-error">
            <li v-for="issue in contamination.issues" :key="issue">{{ issue }}</li>
          </ul>
          <p v-else class="report-error">当前 LM_web 后端未提供污染测试查询结果，请更新后端后重新检查。</p>
        </section>
        <label>Word 模板<select v-model="templateId"><option :value="null">请选择模板</option><option v-for="item in templates" :key="item.id" :value="item.id">{{ item.name }}</option></select></label>
        <p v-if="!templates.length && !error">暂无支持污染测试的模板，请联系报告服务维护人员。</p>
        <div class="report-preview-actions">
          <button type="submit" class="report-preview-submit" :disabled="!canSubmit">{{ submitting ? '正在提交…' : '生成报告预览' }}</button>
        </div>
      </fieldset>
    </form>
    </div>
  </article>
</template>
