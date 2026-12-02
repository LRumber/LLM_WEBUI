import type { ReportExperiment } from './reportSkill'

function recordedMonth(value: string | undefined) {
  // Use the calendar date supplied by the service without shifting it to the browser's time zone.
  const date = value?.match(/^(\d{4})-(0[1-9]|1[0-2])-\d{2}(?:[T\s]|$)/)
  return date ? Number(date[1]) * 12 + Number(date[2]) - 1 : undefined
}

function experimentPeriod(experiment: ReportExperiment) {
  const started = recordedMonth(experiment.startedAt)
  const finished = recordedMonth(experiment.finishedAt)
  const first = started ?? finished
  return first === undefined ? undefined : { first, last: Math.max(first, finished ?? first) }
}

export function experimentYears(experiments: ReportExperiment[]) {
  const years = new Set<number>()
  for (const experiment of experiments) {
    const period = experimentPeriod(experiment)
    if (!period) continue
    for (let year = Math.floor(period.first / 12); year <= Math.floor(period.last / 12); year++) years.add(year)
  }
  return [...years].sort((a, b) => b - a)
}

export function filterExperiments(experiments: ReportExperiment[], year: number | '', month: number | '') {
  if (year === '') return experiments
  const first = year * 12 + (month === '' ? 0 : month - 1)
  const last = month === '' ? first + 11 : first
  return experiments.filter(experiment => {
    const period = experimentPeriod(experiment)
    return period && period.first <= last && period.last >= first
  })
}
