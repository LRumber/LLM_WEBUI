<script setup lang="ts">
import { computed } from 'vue'
import ReportSectionReview from './ReportSectionReview.vue'
import ReportIssueCard from './ReportIssueCard.vue'
import type { ReportContent, ReportReviewEdit, ReportSection } from './reportSkill'

const props = defineProps<{ content: ReportContent; editable: boolean; saving: boolean }>()
const emit = defineEmits<{ save: [edit: ReportReviewEdit, done: (success: boolean) => void]; dirty: [key: string, value: boolean] }>()
const sections = [
  { key: 'overview', label: '概述' },
  { key: 'stages', label: '试验流程' },
  { key: 'vacuum', label: '真空度' },
  { key: 'cryo', label: '热沉温度' },
  { key: 'turntable', label: '转台温度' },
  { key: 'collimator', label: '平行光管温度' },
  { key: 'contamination', label: '污染测试' },
  { key: 'compliance', label: '符合性' },
  { key: 'issues', label: '问题及对策' },
  { key: 'conclusion', label: '总结' },
]
const sectionStates = computed(() => new Map(props.content.sections?.map(section => [section.section_id, section])))
const visibleSections = computed(() => sections.flatMap(({ key, label }) => {
  if (key === 'issues' && !props.content.issues?.length) return []
  const state = sectionStates.value.get(key)
  const fallback: ReportSection = { section_id: key, status: props.content.sections ? 'pending' : 'ready' }
  if (['skipped', 'pending', 'running'].includes((state ?? fallback).status)
    || (!props.content.sections && key === 'contamination' && !props.content.contamination?.provider && !props.content.contamination?.enabled)) return []
  return [{ key, label, state: state ?? fallback }]
}))
const complianceHeaders = ['指标项目', '要求值', '实际值', '符合性'] as const

function stageTime([name, start, end, displayTime]: string[]) {
  if (displayTime) return displayTime
  return name?.startsWith('试验准备') && start && end && start !== end ? `${start}-${end}` : start
}

const superscriptCharacters: Record<string, string> = {
  '+': '⁺', '-': '⁻', '−': '⁻', '0': '⁰', '1': '¹', '2': '²', '3': '³', '4': '⁴',
  '5': '⁵', '6': '⁶', '7': '⁷', '8': '⁸', '9': '⁹',
}

function formatComplianceCell(value: string | undefined) {
  return value?.replace(/([×xX*]\s*10)\s*\^\s*(?:\{([+\-−]?\d+)\}|([+\-−]?\d+))/g,
    (_, base: string, braced: string | undefined, plain: string) =>
      base + Array.from(braced ?? plain, digit => superscriptCharacters[digit]).join(''))
}
const contaminationFields = [
  { key: 'initial_hz', label: '初始差频（Hz）' },
  { key: 'extreme_hz', label: '偏离初始值最大的差频（Hz）' },
  { key: 'delta_hz', label: '差值（Hz）' },
  { key: 'deposition_display', label: '沉降量（g/cm²）' },
] as const
const measurements = computed(() => props.content.contamination?.measurements ?? [])
const contaminationImages = computed(() => (props.content.contamination?.images ?? []).flatMap(image => {
  if (!image.content_base64 || !/^[A-Za-z0-9+/]+={0,2}$/.test(image.content_base64)) return []
  const png = image.media_type === 'image/png' && image.content_base64.startsWith('iVBORw0KGgo')
  const jpeg = image.media_type === 'image/jpeg' && image.content_base64.startsWith('/9j/')
  return png || jpeg ? [{ src: `data:${image.media_type};base64,${image.content_base64}`, caption: image.caption }] : []
}))

function chartSource(kind: string) {
  const png = props.content.charts?.[kind]?.png
  return png && png.startsWith('iVBORw0KGgo') ? `data:image/png;base64,${png}` : undefined
}
</script>

<template>
  <section class="report-content-preview" aria-label="试验报告内容预览">
    <h2 v-if="content.title">{{ content.title }}</h2>
    <section v-for="{ key, label, state } in visibleSections" :key="key" class="report-content-section">
      <h3>{{ label }} <small v-if="state.status === 'needs_review'">待核实</small></h3>
      <template v-if="key === 'overview'">
        <p class="report-device-prose">{{ content.narrative?.overview }}</p>
      </template>
      <div v-else-if="key === 'stages'" class="report-preview-table">
          <table aria-label="试验流程">
            <thead><tr><th scope="col">时间</th><th scope="col">进度</th></tr></thead>
            <tbody><tr v-for="(row, index) in content.stages" :key="index">
              <td>{{ stageTime(row) }}</td>
              <td>{{ row[0] }}</td>
            </tr></tbody>
          </table>
      </div>
      <template v-else-if="key === 'contamination' && content.contamination?.provider === 'product'">
        <p>由产品测试方提供</p>
        <p>{{ content.contamination.conclusion }}</p>
      </template>
      <template v-else-if="key === 'contamination' && (content.contamination?.provider === 'internal' || content.contamination?.enabled)">
        <p v-if="content.contamination.provider === 'internal'">由我方提供</p>
        <p>{{ content.contamination.introduction }}</p>
        <p>{{ content.contamination.inspection_text }}</p>
        <div v-if="measurements.length" class="report-preview-table">
          <table aria-label="污染测试测量数据">
            <thead><tr><th scope="col">测试项目</th>
              <th v-for="(item, index) in measurements" :key="index" scope="col">{{ item.label }}</th>
            </tr></thead>
            <tbody><tr v-for="field in contaminationFields" :key="field.key">
              <th scope="row">{{ field.label }}</th>
              <td v-for="(item, index) in measurements" :key="index">{{ item[field.key] }}</td>
            </tr></tbody>
          </table>
        </div>
        <p>{{ content.contamination.formula }}</p>
        <figure v-for="(image, index) in contaminationImages" :key="index">
          <img :src="image.src" :alt="image.caption || `污染测试照片 ${index + 1}`" loading="lazy">
          <figcaption v-if="image.caption">{{ image.caption }}</figcaption>
        </figure>
        <p>{{ content.contamination.conclusion }}</p>
      </template>
      <div v-else-if="key === 'compliance'" class="report-preview-table">
        <table aria-label="符合性判定">
          <thead><tr><th v-for="field in complianceHeaders" :key="field" scope="col">{{ field }}</th></tr></thead>
          <tbody><tr v-for="(row, index) in content.compliance" :key="index">
            <td v-for="field in complianceHeaders" :key="field">{{ formatComplianceCell(row[field]) }}</td>
          </tr></tbody>
        </table>
      </div>
      <ReportIssueCard v-else-if="key === 'issues'" v-for="issue in content.issues" :key="issue.issue_id"
        :issue="issue" :editable="editable" :saving="saving" @save="(edit, done) => emit('save', edit, done)"
        @dirty="value => emit('dirty', `issue:${issue.issue_id}`, value)" />
      <template v-else-if="key === 'conclusion'">
        <p class="report-device-prose">{{ content.narrative?.conclusion }}</p>
      </template>
      <template v-else>
        <p v-if="!editable || state.editable_field !== 'text'" class="report-device-prose">{{ content.narrative?.device_summaries?.[key] }}</p>
      </template>
      <ReportSectionReview v-if="content.sections && key !== 'overview' && key !== 'conclusion'
        && (state.status === 'ready' || state.status === 'needs_review')"
        :section="state" :anomalies="(content.anomalies ?? []).filter(item => item.section_id === key)"
        :editable="editable" :saving="saving" :published="content.publishedReview" @save="(edit, done) => emit('save', edit, done)"
        @dirty="value => emit('dirty', state.section_id, value)" />
      <template v-if="['vacuum', 'cryo', 'turntable', 'collimator'].includes(key)">
        <img v-if="chartSource(key)" :src="chartSource(key)" :alt="`${label}曲线`" loading="lazy">
        <p v-else-if="content.charts?.[key]?.message">{{ content.charts[key]?.message }}</p>
      </template>
    </section>
  </section>
</template>
