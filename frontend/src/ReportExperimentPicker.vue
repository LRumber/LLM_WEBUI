<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElOption, ElSelect } from 'element-plus'
import { CalendarDays, Search } from 'lucide-vue-next'
import { experimentYears, filterExperiments } from './reportExperimentDates'
import type { ReportExperiment } from './reportSkill'

const props = defineProps<{ experiments: ReportExperiment[] }>()
const code = defineModel<string>({ required: true })
const year = ref<number | ''>('')
const month = ref<number | ''>('')
const years = computed(() => experimentYears(props.experiments))
const filtered = computed(() => filterExperiments(props.experiments, year.value, month.value))

watch(year, value => { if (value === '') month.value = '' })
watch(years, values => { if (year.value !== '' && !values.includes(year.value)) year.value = '' })
watch(filtered, values => {
  if (code.value && !values.some(item => item.code === code.value)) code.value = ''
})
</script>

<template>
  <div class="report-experiment-picker">
    <div v-if="years.length" class="report-experiment-filters">
      <div class="report-experiment-field">
        <span class="report-experiment-label">年份</span>
        <ElSelect v-model="year" aria-label="年份" :empty-values="[null, undefined]"
          popper-class="report-experiment-dropdown" fit-input-width>
          <template #prefix><CalendarDays :size="16" aria-hidden="true" /></template>
          <ElOption value="" label="所有年份" />
          <ElOption v-for="item in years" :key="item" :value="item" :label="`${item}年`" />
        </ElSelect>
      </div>
      <div class="report-experiment-field">
        <span class="report-experiment-label">月份</span>
        <ElSelect v-model="month" aria-label="月份" :disabled="year === ''" :empty-values="[null, undefined]"
          popper-class="report-experiment-dropdown" fit-input-width>
          <template #prefix><CalendarDays :size="16" aria-hidden="true" /></template>
          <ElOption value="" label="全年" />
          <ElOption v-for="item in 12" :key="item" :value="item" :label="`${item}月`" />
        </ElSelect>
      </div>
    </div>
    <div class="report-experiment-field">
      <span class="report-experiment-label">试验</span>
      <ElSelect v-model="code" aria-label="选择试验" placeholder="搜索试验名称或编号"
        no-match-text="没有匹配的试验" :disabled="!filtered.length" filterable clearable
        :value-on-clear="''" popper-class="report-experiment-dropdown report-experiment-results" fit-input-width>
        <template #prefix><Search :size="17" aria-hidden="true" /></template>
        <ElOption v-for="item in filtered" :key="item.code" :value="item.code"
          :label="`${item.name || '未命名试验'} · ${item.code}`">
          <span class="report-experiment-option-name">{{ item.name || '未命名试验' }}</span>
          <span class="report-experiment-option-code">{{ item.code }}</span>
        </ElOption>
      </ElSelect>
    </div>
    <p v-if="!experiments.length" role="status">当前没有可选择的试验。</p>
    <p v-else-if="!filtered.length" role="status">所选时间范围内没有试验。</p>
  </div>
</template>
