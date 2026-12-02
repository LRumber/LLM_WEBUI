type TimelineMessage = { role: 'user' | 'assistant'; createdAt?: string }
type TimelineJob = { id: string; createdAt: string }

type TimelineEntry<Message, Job> =
  | { key: string; index: number; message: Message; job?: never }
  | { key: string; index: number; job: Job; message?: never }

function timestamp(createdAt?: string) {
  const value = Date.parse(createdAt ?? '')
  return Number.isFinite(value) ? value : Infinity
}

export function mergeConversationTimeline<Message extends TimelineMessage, Job extends TimelineJob>(
  messages: Message[], jobs: Job[],
): TimelineEntry<Message, Job>[] {
  const cards = jobs.map(job => ({ job, time: timestamp(job.createdAt) }))
    .sort((left, right) => left.time - right.time)
  const entries: TimelineEntry<Message, Job>[] = []
  let nextCard = 0
  function appendCards(until: number) {
    while (nextCard < cards.length && cards[nextCard].time <= until) {
      const { job } = cards[nextCard++]
      entries.push({ key: `report-${job.id}`, index: -1, job })
    }
  }
  messages.forEach((message, index) => {
    // An answer belongs to its user turn even when it was regenerated later.
    if (message.role === 'user' || index === 0) appendCards(timestamp(message.createdAt))
    entries.push({ key: `message-${index}`, index, message })
  })
  appendCards(Infinity)
  return entries
}
