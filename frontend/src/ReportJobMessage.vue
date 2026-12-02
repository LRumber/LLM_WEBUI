<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Bot, Check, ChevronRight, LoaderCircle, X } from 'lucide-vue-next'
import { ElDrawer } from 'element-plus'
import 'element-plus/es/components/drawer/style/css'
import ReportContentPreview from './ReportContentPreview.vue'
import { reportFilename, reportRequest, reportRoot, reportTotalTime, terminalReport, type ReportJob, type ReportContent, type ReportReviewEdit, type ReportToolActivity } from './reportSkill'
const props = defineProps<{ job: ReportJob; retryDisabled?: boolean; retrying?: boolean }>()
const emit = defineEmits<{ retry: [job: ReportJob]; updated: [job: ReportJob] }>()
const downloadError = ref('')
const downloading = ref(false)
const preview = ref<ReportContent>()
const previewOpen = ref(false)
const jobHeading = ref<HTMLElement>()
const loadingPreview = ref(false)
const saving = ref(false)
const exporting = ref(false)
const dirtySections = ref(new Set<string>())
const hasUnsavedEdits = computed(() => dirtySections.value.size > 0)
const reviewError = ref('')
const steps: Record<string, string> = {
  CONNECTING_MCP: '连接报告服务', WAITING_MODEL: '等待模型启动报告流程', PREPARING_REPORT: '报告服务正在汇总试验数据', READING_ARTIFACT: '接收 Word 文件', ANALYZE_VACUUM: '分析真空度', ANALYZE_CRYO: '分析热沉',
  ANALYZE_TURNTABLE: '分析转台', ANALYZE_COLLIMATOR: '分析光管',
  READING_CONTEXT: '读取试验和阶段', CHECKING_DATA: '检查数据完整性', ANALYZING: '分析设备数据',
  CHECKING_COMPLIANCE: '检查符合性', GENERATING_TEXT: '编制报告概述和设备说明', REVISING_TEXT: '校验并改写报告文字', RENDERING_DOCUMENT: '生成 Word 文档',
  REVIEWING_REPORT: '等待核对报告预览', EXPORT_QUEUED: '等待生成 Word',
  SAVING_REVIEW: '保存报告修改',
  PUBLISHING_SECTIONS: '接收报告小节',
  AWAITING_SUPPLEMENT: '待补充',
}
const statusLabels: Record<string, string> = {
  SUBMITTING: '已提交报告任务', RUNNING: '处理报告任务', PREVIEW_READY: '报告内容已可核对',
  FAILED: '报告任务中断', COMPLETED: 'Word 报告已就绪',
}
const activity = computed(() => {
  const events = props.job.activity?.length ? props.job.activity : [{
    status: props.job.status, step: props.job.step, at: props.job.createdAt,
  }]
  const entries = events.filter((event, index) => {
    const next = events[index + 1]
    return 'tool' in event || !next || 'tool' in next || next.status !== 'FAILED' || next.step !== event.step
  })
  const requests = new Set(entries.flatMap(event => 'tool' in event && event.phase === 'sent' ? [event.callId] : []))
  const responses = new Map<string, ReportToolActivity>(entries.flatMap(event =>
    'tool' in event && event.phase !== 'sent' ? [[event.callId, event]] : []))
  const rows = entries.filter(event => !('tool' in event) || event.phase === 'sent' || !requests.has(event.callId))
  return rows.map((event, index) => {
    const last = index === rows.length - 1
    if ('tool' in event) {
      const response = responses.get(event.callId)
      const failed = response?.phase === 'failed'
      const running = !response && ['RUNNING', 'EDITING_PREVIEW'].includes(props.job.status)
      return { key: event.callId, label: event.tool, failed, running, last, tool: event.tool,
        request: event.phase === 'sent' ? event.detail : undefined, response,
        toolStatus: failed ? '调用失败' : response ? '已返回' : running ? '等待 MCP 返回' : '未收到结果' }
    }
    const failed = event.status === 'FAILED'
    const running = last && ['SUBMITTING', 'CREATED', 'RUNNING', 'EXPORT_QUEUED', 'EDITING_PREVIEW'].includes(event.status)
    const stepLabel = steps[event.step ?? '']
    const label = failed && stepLabel ? `${stepLabel}失败`
      : failed || event.status === 'COMPLETED' ? statusLabels[event.status]
        : stepLabel ?? statusLabels[event.status] ?? '等待报告服务'
    return { key: `${event.at}/${event.status}/${event.step}`, label, failed, running, last }
  })
})
const jobUrl = computed(() => `${reportRoot}/jobs/${props.job.id}`)
const awaitingReview = computed(() => ['PREVIEW_READY', 'NEEDS_REVIEW'].includes(props.job.status))
const exportingWord = computed(() => exporting.value || props.job.status === 'EXPORT_QUEUED'
  || (props.job.status === 'RUNNING' && ['RENDERING_DOCUMENT', 'READING_ARTIFACT'].includes(props.job.step ?? '')))
const now = ref(Date.now())
const totalTime = computed(() => reportTotalTime(props.job, now.value))
watch(() => terminalReport(props.job), (finished, _, onCleanup) => {
  if (finished) return
  now.value = Date.now()
  const timer = window.setInterval(() => { now.value = Date.now() }, 1000)
  onCleanup(() => window.clearInterval(timer))
}, { immediate: true })
const canReview = computed(() => awaitingReview.value && preview.value
  && preview.value.previewRevision === props.job.previewRevision)
const canExport = computed(() => props.job.status === 'PREVIEW_READY' && canReview.value
  && !saving.value && !exporting.value && !hasUnsavedEdits.value && preview.value?.exportReady !== false)
let loadSequence = 0
async function loadPreview() {
  const sequence = ++loadSequence
  loadingPreview.value = true
  reviewError.value = ''
  try {
    const content = await reportRequest<ReportContent>(`${jobUrl.value}/report-preview`)
    if (sequence === loadSequence) preview.value = content
  }
  catch (error) {
    if (sequence === loadSequence) reviewError.value = (error as Error).message
  } finally { if (sequence === loadSequence) loadingPreview.value = false }
}
watch(() => props.job.previewRevision, revision => {
  if (!revision) return
  if (previewOpen.value && preview.value?.previewRevision !== revision) void loadPreview()
})
async function openPreview() {
  previewOpen.value = true
  if (!preview.value || preview.value.previewRevision !== props.job.previewRevision) await loadPreview()
}
function closePreview(done: () => void) {
  if (!saving.value && !exporting.value) done()
}
function setDirty(key: string, dirty: boolean) {
  if (dirty) dirtySections.value.add(key)
  else dirtySections.value.delete(key)
}
async function savePreview(edit: ReportReviewEdit, done: (success: boolean) => void) {
  if (saving.value || exporting.value || !canReview.value) return done(false)
  saving.value = true
  reviewError.value = ''
  try {
    const job = await reportRequest<ReportJob>(`${jobUrl.value}/report-preview`, {
      method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Workshop-Action': 'update-report-preview' },
      body: JSON.stringify({ ...edit, revision: props.job.previewRevision }),
    })
    emit('updated', job)
    done(true)
  } catch (error) {
    const current = await reportRequest<ReportJob>(jobUrl.value).catch(() => null)
    if (current) emit('updated', current)
    reviewError.value = (error as Error).message
    done(false)
  } finally { saving.value = false }
}
async function exportWord() {
  if (!canExport.value) return
  exporting.value = true
  reviewError.value = ''
  try {
    const job = await reportRequest<ReportJob>(`${jobUrl.value}/export?revision=${props.job.previewRevision}`, {
      method: 'POST', headers: { 'X-Workshop-Action': 'export-report' },
    })
    previewOpen.value = false
    emit('updated', job)
    await nextTick()
    jobHeading.value?.focus({ preventScroll: true })
    jobHeading.value?.scrollIntoView({ block: 'nearest' })
  } catch (error) {
    reviewError.value = (error as Error).message
    const current = await reportRequest<ReportJob>(jobUrl.value).catch(() => null)
    if (current) emit('updated', current)
  } finally { exporting.value = false }
}
async function download() {
  downloading.value = true
  downloadError.value = ''
  try {
    const response = await fetch(`${reportRoot}/jobs/${props.job.id}/download`)
    if (!response.ok) throw new Error()
    const url = URL.createObjectURL(await response.blob())
    const link = document.createElement('a')
    link.href = url
    link.download = reportFilename(response.headers.get('Content-Disposition'), props.job.experimentCode)
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 10_000)
  } catch { downloadError.value = 'Word 下载失败，请重试；若仍失败，请联系报告服务维护人员。' }
  finally { downloading.value = false }
}
</script>
<template>
  <article class="message assistant" aria-label="试验报告回复">
    <div class="message-avatar"><Bot :size="17" aria-hidden="true" /></div>
    <div class="message-column message-body report-flow">
    <header ref="jobHeading" class="report-job-heading" tabindex="-1">
      <strong>{{ job.title }} · {{ job.experimentCode }}</strong>
      <span v-if="totalTime" class="report-job-duration" title="从提交任务开始计时，包含预览确认时间">总用时 {{ totalTime }}</span>
    </header>
    <ol class="report-activity" role="log" aria-label="报告编制活动">
      <li v-for="entry in activity" :key="entry.key" :class="{ running: entry.running, failed: entry.failed }">
        <X v-if="entry.failed" :size="15" aria-hidden="true" />
        <LoaderCircle v-else-if="entry.running" :size="15" aria-hidden="true" class="report-activity-spinner" />
        <ChevronRight v-else-if="entry.last && awaitingReview" :size="15" aria-hidden="true" />
        <Check v-else :size="15" aria-hidden="true" />
        <details v-if="entry.tool" class="report-tool-activity">
          <summary><code>{{ entry.label }}</code> <span>{{ entry.toolStatus }}</span>
            <small v-if="entry.response?.durationMs !== undefined">{{ (entry.response.durationMs / 1000).toFixed(1) }} 秒</small>
          </summary>
          <template v-if="entry.request">
            <strong>调用参数</strong>
            <pre>{{ JSON.stringify(entry.request, null, 2) }}</pre>
          </template>
          <template v-if="entry.response">
            <strong>MCP 返回摘要</strong>
            <pre>{{ JSON.stringify(entry.response.detail, null, 2) }}</pre>
          </template>
        </details>
        <span v-else>{{ entry.label }}</span>
      </li>
    </ol>
    <template v-if="job.status === 'FAILED'">
      <p class="report-error" role="status">生成失败。{{ job.reason }}</p>
      <button type="button" class="report-secondary" :disabled="retryDisabled || retrying" @click="emit('retry', job)">
        {{ retrying ? '正在读取任务…' : '重试' }}
      </button>
    </template>
    <template v-else-if="awaitingReview">
      <p role="status">{{ job.status === 'NEEDS_REVIEW' ? '待补充。请填写预览中的问题、原因和对策，或核实待确认的异常读数。' : '报告预览已生成。请核对内容后再导出 Word。' }}</p>
      <p v-if="job.reason" class="report-error" role="status">{{ job.reason }}</p>
      <div class="report-review-actions">
        <button type="button" class="report-secondary" aria-haspopup="dialog" @click="openPreview">查看报告预览</button>
        <button v-if="canReview && preview?.exportReady !== false" type="button" class="primary-button report-confirm"
          :disabled="!canExport" @click="exportWord">确认并导出 Word</button>
      </div>
    </template>
    <div v-if="job.status === 'COMPLETED' || exportingWord" class="report-review-actions">
      <template v-if="job.status === 'COMPLETED'">
        <p role="status">{{ job.reason || 'Word 报告已生成。' }}</p>
        <button type="button" class="primary-button report-confirm" :disabled="downloading" @click="download">
          {{ downloading ? '正在下载…' : '下载 Word 报告' }}
        </button>
        <p v-if="downloadError" role="alert" class="report-error">{{ downloadError }}</p>
      </template>
      <button v-else-if="exportingWord" type="button" class="primary-button report-confirm" disabled>
        正在生成 Word…
      </button>
    </div>
    <p v-if="reviewError && awaitingReview && !previewOpen" class="report-error" role="alert">{{ reviewError }}</p>
    <p v-if="job.traceId">追踪编号：<code>{{ job.traceId }}</code></p>
    <p v-else-if="job.status === 'FAILED'">平台任务编号：<code>{{ job.id }}</code></p>
    </div>
    <ElDrawer v-model="previewOpen" title="试验报告预览" direction="rtl" size="min(860px, 100vw)"
      append-to-body class="report-preview-drawer" :close-on-click-modal="false" :before-close="closePreview">
      <div class="report-flow">
        <p v-if="loadingPreview" role="status">正在加载报告预览…</p>
        <p v-if="reviewError && !preview" class="report-error" role="alert">{{ reviewError }}</p>
        <button v-if="!loadingPreview && preview?.previewRevision !== job.previewRevision" type="button"
          class="report-secondary" @click="loadPreview">重新加载预览</button>
        <p v-if="preview && !preview.sections">这份预览为只读。</p>
        <ReportContentPreview v-if="preview" :content="preview" :editable="Boolean(canReview)"
          :saving="saving || exporting" @save="savePreview" @dirty="setDirty" />
      </div>
      <template #footer>
        <div class="report-preview-footer">
          <p v-if="preview?.exportReady === false" role="status">请完成异常核实后再导出。</p>
          <p v-else-if="hasUnsavedEdits" role="status">请先保存或撤销修改。</p>
          <p v-if="reviewError && preview" class="report-error" role="alert">{{ reviewError }}</p>
          <button type="button" class="primary-button report-confirm" :disabled="!canExport" @click="exportWord">
            {{ exporting ? '正在提交…' : '确认并导出 Word' }}
          </button>
        </div>
      </template>
    </ElDrawer>
  </article>
</template>
