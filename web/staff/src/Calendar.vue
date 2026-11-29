<script setup lang="ts">
import { computed, ref } from 'vue'
import { addDays, addMonths, dateKey, isDisabled, monthGrid, parseKey, startOfWeek, WEEK_START } from './calendar'

// A month grid of buttons. The parent owns the data: `counts` (free times per day) disables the days that have
// none; `marks` (items per day) only draws a dot. Arrow keys move between enabled days, PageUp/PageDown change month.
const props = defineProps<{
  month: Date
  today: string
  selected?: string
  disablePast: boolean
  counts?: Record<string, number>
  marks?: Record<string, number>
  busy?: boolean
  highlightWeek?: boolean
  canPrev: boolean
}>()
const emit = defineEmits<{ select: [key: string]; navigate: [month: Date] }>()

const root = ref<HTMLElement>()
const grid = computed(() => monthGrid(props.month.getFullYear(), props.month.getMonth()))
const title = computed(() => props.month.toLocaleDateString(undefined, { month: 'long', year: 'numeric' }))
const heads = computed(() =>
  Array.from({ length: 7 }, (_, i) => {
    const d = addDays(startOfWeek(new Date(2026, 10, 29), WEEK_START), i)
    return { short: d.toLocaleDateString(undefined, { weekday: 'narrow' }), long: d.toLocaleDateString(undefined, { weekday: 'long' }) }
  }),
)
const off = (key: string) => !!props.busy || (props.disablePast && isDisabled(key, props.today, props.counts))
const inSelectedWeek = (key: string) =>
  !!props.highlightWeek && !!props.selected && dateKey(startOfWeek(parseKey(key))) === dateKey(startOfWeek(parseKey(props.selected)))

const label = (key: string) => {
  const full = parseKey(key).toLocaleDateString(undefined, { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' })
  if (props.disablePast && key < props.today) return `${full}, past`
  if (props.counts) {
    const n = props.counts[key]
    return n ? `${full}, ${n} free ${n === 1 ? 'time' : 'times'}` : `${full}, no free times`
  }
  if (props.marks) {
    const n = props.marks[key]
    return n ? `${full}, ${n} ${n === 1 ? 'booking' : 'bookings'}` : full
  }
  return full
}

// roving tabindex: one tab stop for the whole grid
const tabKey = computed(() => {
  const keys = grid.value.flat().filter((c) => c.inMonth && !off(c.key)).map((c) => c.key)
  if (props.selected && keys.includes(props.selected)) return props.selected
  if (keys.includes(props.today)) return props.today
  return keys[0]
})

function move(from: string, step: number) {
  let d = parseKey(from)
  for (let i = 0; i < 42; i++) {
    d = addDays(d, step)
    const el = root.value?.querySelector<HTMLButtonElement>(`button[data-key="${dateKey(d)}"]:not(:disabled)`)
    if (el) return el.focus()
  }
}
function onKey(e: KeyboardEvent, key: string) {
  const steps: Record<string, number> = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 }
  if (e.key in steps) { e.preventDefault(); move(key, steps[e.key]!) }
  else if (e.key === 'PageUp' && props.canPrev) { e.preventDefault(); emit('navigate', addMonths(props.month, -1)) }
  else if (e.key === 'PageDown') { e.preventDefault(); emit('navigate', addMonths(props.month, 1)) }
}
</script>

<template>
  <div ref="root" class="cal" :aria-busy="busy ? 'true' : 'false'">
    <div class="cal-head">
      <button type="button" class="cal-nav" aria-label="Previous month" :disabled="!canPrev" @click="emit('navigate', addMonths(month, -1))">&lsaquo;</button>
      <h3 class="cal-title" aria-live="polite">{{ title }}</h3>
      <button type="button" class="cal-nav" aria-label="Next month" @click="emit('navigate', addMonths(month, 1))">&rsaquo;</button>
    </div>
    <div class="cal-grid" role="grid" :aria-label="title">
      <div class="cal-row" role="row">
        <span v-for="h in heads" :key="h.long" class="cal-dow" role="columnheader" :aria-label="h.long">{{ h.short }}</span>
      </div>
      <div v-for="(week, i) in grid" :key="i" class="cal-row" :class="{ 'in-week': week.some((c) => inSelectedWeek(c.key)) }" role="row">
        <template v-for="c in week" :key="c.key">
          <span v-if="!c.inMonth" class="cal-out" role="gridcell" aria-hidden="true"></span>
          <span v-else role="gridcell" class="cal-cell">
            <button
              type="button"
              class="cal-day"
              :class="{ sel: c.key === selected, today: c.key === today, has: !!(counts && counts[c.key]) }"
              :data-key="c.key"
              :disabled="off(c.key)"
              :tabindex="c.key === tabKey ? 0 : -1"
              :aria-label="label(c.key)"
              :aria-pressed="c.key === selected"
              @click="emit('select', c.key)"
              @keydown="onKey($event, c.key)"
            >
              <span class="n">{{ c.day }}</span>
              <span v-if="counts && counts[c.key]" class="cal-count" aria-hidden="true">{{ counts[c.key] }}</span>
              <span v-else-if="marks && marks[c.key]" class="cal-dot" aria-hidden="true"></span>
            </button>
          </span>
        </template>
      </div>
    </div>
  </div>
</template>
