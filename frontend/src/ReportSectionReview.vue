<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { ReportAnomaly, ReportReviewEdit, ReportSection } from './reportSkill'

const props = defineProps<{ section: ReportSection; anomalies: ReportAnomaly[]; editable: boolean; saving: boolean; published?: boolean }>()
const emit = defineEmits<{ save: [edit: ReportReviewEdit, done: (success: boolean) => void]; dirty: [value: boolean] }>()
const editing = ref<string | null>(null)
const savedText = computed(() => props.section.editable_text ?? '')
const text = ref(savedText.value)
const explanation = ref('')
const actualValue = ref('')
const basis = ref('')
const disposition = ref<'' | 'real_exceedance' | 'invalid_record'>('')
const editsNotes = computed(() => props.published && props.section.editable_field !== 'text')
const changed = computed(() => text.value.trim() !== savedText.value.trim())
const savedDraft = ref<string>()
watch(savedText, (value, previous) => {
  if (text.value === previous || text.value === savedDraft.value) text.value = value
  savedDraft.value = undefined
})
watch(changed, value => emit('dirty', value))
onBeforeUnmount(() => emit('dirty', false))

function open(key: string) {
  explanation.value = ''
  actualValue.value = ''
  basis.value = ''
  disposition.value = ''
  editing.value = key
}

function saveText() {
  if (!props.editable || props.saving || !changed.value || (!editsNotes.value && !text.value.trim())) return
  const submitted = text.value
  savedDraft.value = submitted
  emit('save', { sectionId: props.section.section_id, text: submitted }, success => {
    if (!success) savedDraft.value = undefined
  })
}

function saveAnomaly(anomalyId: string) {
  if (!props.editable || props.saving) return
  emit('save', {
    sectionId: props.section.section_id, anomalyId,
    explanation: explanation.value, actualValue: actualValue.value, basis: basis.value,
    ...(disposition.value ? { disposition: disposition.value } : {}),
  }, success => { if (success) editing.value = null })
}
</script>

<template>
  <div v-if="section.editable_text !== undefined && editable" class="report-section-edit">
    <form class="report-review-form report-inline-editor" @submit.prevent="saveText">
      <textarea v-model="text" :disabled="saving" :required="!editsNotes" :maxlength="editsNotes ? 2000 : 4000"
        :aria-label="editsNotes ? '人工备注' : '正文'" :placeholder="editsNotes ? '填写备注' : undefined" rows="2" />
      <div v-if="changed" class="report-review-actions">
        <button class="report-secondary" type="submit" :disabled="saving || (!editsNotes && !text.trim())">保存修改</button>
        <button class="report-secondary" type="button" :disabled="saving" @click="text = savedText">撤销修改</button>
      </div>
    </form>
  </div>
  <div v-for="anomaly in anomalies" :key="anomaly.anomaly_id" class="report-anomaly">
    <strong>{{ anomaly.status === 'pending' ? '异常待核实' : '异常已核实' }}</strong>
    <p v-if="anomaly.point || anomaly.started_at">{{ [anomaly.point, anomaly.started_at, anomaly.ended_at].filter(Boolean).join(' · ') }}</p>
    <p v-if="anomaly.before_value && anomaly.after_value">
      {{ anomaly.before_value }} → {{ anomaly.after_value }} {{ anomaly.unit }}
      <span v-if="anomaly.ratio">（{{ anomaly.ratio }} 倍）</span>
    </p>
    <p v-if="anomaly.explanation">{{ anomaly.explanation }}</p>
    <p v-if="anomaly.actual_value">{{ anomaly.metric_label }}　{{ anomaly.actual_value }} {{ anomaly.unit }}</p>
    <p v-if="anomaly.basis">{{ anomaly.basis }}</p>
    <button v-if="editable && anomaly.status === 'pending' && (!published || anomaly.blocks_export) && editing !== anomaly.anomaly_id" type="button"
      class="report-secondary" :disabled="saving" @click="open(anomaly.anomaly_id)">补录异常</button>
    <form v-if="editable && anomaly.status === 'pending' && editing === anomaly.anomaly_id" class="report-review-form"
      @submit.prevent="saveAnomaly(anomaly.anomaly_id)">
      <label v-if="published">核实结果
        <select v-model="disposition" required>
          <option value="">请选择核实结果</option>
          <option value="real_exceedance">真实超限</option>
          <option value="invalid_record">无效记录</option>
        </select>
      </label>
      <label>异常说明<textarea v-model="explanation" required maxlength="2000" rows="2" /></label>
      <label>{{ anomaly.metric_label }}（{{ anomaly.unit }}）
        <input v-model="actualValue" required maxlength="80" placeholder="例如 0.001 或 1e-3">
      </label>
      <label>取值依据<textarea v-model="basis" required maxlength="2000" rows="2" /></label>
      <div class="report-review-actions">
        <button class="report-secondary" type="submit" :disabled="saving || (published && !disposition) || !explanation.trim() || !actualValue.trim() || !basis.trim()">
          {{ saving ? '正在保存…' : '提交并重新判定' }}
        </button>
        <button class="report-secondary" type="button" :disabled="saving" @click="editing = null">取消</button>
      </div>
    </form>
  </div>
</template>
