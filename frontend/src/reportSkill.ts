export interface ReportAgent { id: string; title: string; version: string }
export interface ReportExperiment { code: string; name: string; startedAt: string; finishedAt: string }
export interface ReportRetryDraft {
  agent: ReportAgent; experimentCode: string; templateId: string | null
}
export interface ReportJob {
  id: string; conversationId: string; title: string; experimentCode: string; status: string;
  step: string | null; progress: number; traceId: string | null; reason: string | null; createdAt: string;
  previewRevision: number
  commandText?: string | null
  activity?: ReportActivity[]
}
export type ReportActivity = { status: string; step: string | null; at: string } | ReportToolActivity
export interface ReportToolActivity {
  at: string; callId: string; tool: string; phase: 'sent' | 'returned' | 'failed'
  detail: Record<string, unknown>; durationMs?: number
}
export interface ReportSection {
  section_id: string
  status: 'pending' | 'running' | 'ready' | 'needs_review' | 'skipped'
  editable_text?: string
  editable_field?: 'text'
}
export interface ReportAnomaly {
  anomaly_id: string; section_id: string; status: 'pending' | 'resolved'; blocks_export: boolean
  point?: string; started_at?: string; ended_at?: string; before_value?: string; after_value?: string; ratio?: string
  metric_label: string; unit: string
  explanation?: string; actual_value?: string; basis?: string
}
export interface ReportReviewEdit {
  sectionId: string; text?: string; anomalyId?: string; explanation?: string; actualValue?: string; basis?: string
  disposition?: 'real_exceedance' | 'invalid_record'
  issueId?: string; problem?: string; cause?: string; countermeasure?: string
}
export interface ReportIssue {
  issue_id: string; title: string; reasons: string[]; status: 'needs_review' | 'ready'
  required_fields: { key: 'problem' | 'cause' | 'countermeasure'; label: string }[]
  values: Partial<Record<'problem' | 'cause' | 'countermeasure', string>>
}
export interface ReportContent {
  previewRevision: number
  title: string
  narrative: { overview: string; device_summaries: Record<string, string>; conclusion: string }
  stages: string[][]
  compliance: { 指标项目: string; 要求值: string; 实际值: string; 符合性: string }[]
  contamination: {
    enabled?: boolean; provider?: 'internal' | 'product'
    introduction?: string; inspection_text?: string; formula?: string; conclusion?: string
    images?: { media_type: string; content_base64: string; caption?: string }[]
    measurements?: { label: string; initial_hz: number; extreme_hz: number; delta_hz: number; deposition_display: string }[]
  }
  charts: Record<string, { png?: string; message?: string }>
  sections?: ReportSection[]
  anomalies?: ReportAnomaly[]
  exportReady?: boolean
  publishedReview?: boolean
  issues?: ReportIssue[]
}
export const reportRoot = '/api/report-skill'
export const reportAgentPath = '/app/report-agent'

export function reportFilename(disposition: string | null, experimentCode: string) {
  const encoded = /(?:^|;)\s*filename\*=UTF-8''([^;]+)/i.exec(disposition ?? '')?.[1]?.trim()
  if (encoded) {
    try { return decodeURIComponent(encoded) } catch { /* Use the experiment code if the header is invalid. */ }
  }
  return `${experimentCode}试验运行报告.docx`
}

export function isReportGenerationRequest(content: string): boolean {
  const command = content.normalize('NFKC').trim().replace(/[。.!！]+$/u, '').replace(/\s+/gu, '').toLowerCase()
  const action = '(?:生成|导出|制作|出具)'
  const document = '(?:word(?:版|格式的?)?(?:(?:试验)?报告|文档|文件)?|docx|(?:试验)?报告(?:预览)?)'
  return new RegExp(`^(?:请|麻烦)?(?:(?:帮|给|替)我|我想|我要|可以|能否)?(?:把(?:这场|这次|当前)试验)?${action}(?:一下|一份|一个)?(?:(?:这场|这次|当前)试验的?)?${document}(?:吧|谢谢)?$`, 'u').test(command)
}

export function reportAgentUrl(agent: Pick<ReportAgent, 'id' | 'version'>) {
  return `${reportAgentPath}?${new URLSearchParams({ mcp: agent.id, version: agent.version })}`
}

export async function reportRequest<T>(url: string, init?: RequestInit): Promise<T> {
  const response = await fetch(url, init)
  if (!response.ok) {
    const error = await response.json().catch(() => ({}))
    throw Object.assign(new Error(error.message || '操作未完成，请重试。'), { status: response.status })
  }
  return (response.status === 204 ? undefined : await response.json()) as T
}

export function newReportRequestId() {
  // getRandomValues is also available on intranet HTTP pages.
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6]! & 15) | 64
  bytes[8] = (bytes[8]! & 63) | 128
  const s = Array.from(bytes, n => n.toString(16).padStart(2, '0')).join('')
  return `${s.slice(0, 8)}-${s.slice(8, 12)}-${s.slice(12, 16)}-${s.slice(16, 20)}-${s.slice(20)}`
}

export const terminalReport = (job: ReportJob) => job.status === 'FAILED' || job.status === 'COMPLETED'

export function reportTotalTime(job: Pick<ReportJob, 'createdAt' | 'status' | 'activity'>, now: number) {
  const status = job.status
  const finished = status === 'FAILED' || status === 'COMPLETED'
  const completion = finished ? job.activity?.filter(event => 'status' in event && event.status === status).pop() : undefined
  const startedAt = Date.parse(job.createdAt)
  const endedAt = finished ? Date.parse(completion?.at ?? '') : now
  if (!Number.isFinite(startedAt) || !Number.isFinite(endedAt)) return ''
  const seconds = Math.floor(Math.max(0, endedAt - startedAt) / 1000)
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor(seconds / 60) % 60
  return [hours && `${hours} 小时`, minutes && `${minutes} 分`, `${seconds % 60} 秒`].filter(Boolean).join(' ')
}
