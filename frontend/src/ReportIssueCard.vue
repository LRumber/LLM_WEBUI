<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { ReportIssue, ReportReviewEdit } from './reportSkill'

const props = defineProps<{ issue: ReportIssue; editable: boolean; saving: boolean }>()
const emit = defineEmits<{ save: [edit: ReportReviewEdit, done: (success: boolean) => void]; dirty: [value: boolean] }>()
const saved = computed(() => ({
  problem: props.issue.values?.problem ?? '',
  cause: props.issue.values?.cause ?? '',
  countermeasure: props.issue.values?.countermeasure ?? '',
}))
const values = ref({ ...saved.value })
const keys = ['problem', 'cause', 'countermeasure'] as const
const changed = computed(() => keys.some(key => values.value[key].trim() !== saved.value[key].trim()))
const savedDraft = ref<typeof saved.value>()
watch(saved, (canonical, previous) => {
  for (const key of keys) {
    if (values.value[key] === previous[key] || values.value[key] === savedDraft.value?.[key])
      values.value[key] = canonical[key]
  }
  savedDraft.value = undefined
})
watch(changed, value => emit('dirty', value))
onBeforeUnmount(() => emit('dirty', false))
const fields = computed(() => props.issue.required_fields?.length ? props.issue.required_fields : [
  { key: 'problem' as const, label: '问题' },
  { key: 'cause' as const, label: '原因' },
  { key: 'countermeasure' as const, label: '对策' },
])
function submit() {
  if (!props.editable || props.saving || !changed.value || keys.some(key => !values.value[key].trim())) return
  const submitted = { ...values.value }
  savedDraft.value = submitted
  emit('save', { sectionId: 'issues', issueId: props.issue.issue_id, ...submitted }, success => {
    if (!success) savedDraft.value = undefined
  })
}
</script>

<template>
  <section class="report-anomaly" :aria-label="issue.title">
    <strong>{{ issue.title }} · {{ issue.status === 'needs_review' ? '待补充' : '已补充' }}</strong>
    <p v-for="(reason, index) in issue.reasons" :key="index">{{ reason }}</p>
    <form v-if="editable" class="report-review-form" @submit.prevent="submit">
      <label v-for="field in fields" :key="field.key">{{ field.label }}
        <textarea v-model="values[field.key]" :disabled="saving" required maxlength="1000" rows="2" />
      </label>
      <div v-if="changed || issue.status === 'needs_review'" class="report-review-actions">
        <button type="submit" class="report-secondary" :disabled="saving || !changed || keys.some(key => !values[key].trim())">
          {{ saving ? '正在保存…' : '保存补录' }}
        </button>
        <button v-if="changed" type="button" class="report-secondary" :disabled="saving" @click="values = { ...saved }">撤销修改</button>
      </div>
    </form>
    <template v-else>
      <template v-for="field in fields" :key="field.key">
        <p v-if="issue.values?.[field.key]">{{ field.label }}　{{ issue.values[field.key] }}</p>
      </template>
    </template>
  </section>
</template>
