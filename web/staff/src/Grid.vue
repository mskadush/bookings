<script setup lang="ts">
import { computed } from 'vue'
import type { Booking } from './api'
import { addDays, layoutLanes, minutesIntoDay, parseKey, dateKey } from './calendar'
import { fmtDayLong, fmtDayShort, fmtTime, short, statusText } from './format'

// Time runs down, one column per day. Blocks are positioned from minutes since local midnight.
const props = defineProps<{
  days: string[]
  rows: Booking[]
  names: Record<string, string>
  flashing: Record<string, boolean>
  selectedId?: string
  today: string
  now: number
}>()
const emit = defineEmits<{ select: [id: string]; openDay: [key: string] }>()

const HOUR_PX = 56
// the usual working day; the axis grows to take in anything outside it
const OPEN_HOUR = 8
const CLOSE_HOUR = 18

const inDay = (b: Booking, key: string) => {
  const from = parseKey(key).getTime()
  return Date.parse(b.start) < addDays(parseKey(key), 1).getTime() && Date.parse(b.end) > from
}
const columns = computed(() =>
  props.days.map((key) => {
    const items = props.rows.filter((b) => inDay(b, key)).sort((a, b) => a.start.localeCompare(b.start))
    const lanes = layoutLanes(items)
    return { key, items: items.map((b, i) => ({ b, ...lanes[i]! })) }
  }),
)
const startHour = computed(() => {
  let h = OPEN_HOUR
  for (const c of columns.value) for (const { b } of c.items) h = Math.min(h, Math.floor(minutesIntoDay(b.start, c.key) / 60))
  return h
})
const endHour = computed(() => {
  let h = CLOSE_HOUR
  for (const c of columns.value) for (const { b } of c.items) h = Math.max(h, Math.ceil(minutesIntoDay(b.end, c.key) / 60))
  return h
})
const hours = computed(() => Array.from({ length: endHour.value - startHour.value }, (_, i) => startHour.value + i))
const height = computed(() => hours.value.length * HOUR_PX)
const offset = (iso: string, key: string) => ((minutesIntoDay(iso, key) - startHour.value * 60) / 60) * HOUR_PX
const hourLabel = (h: number) => new Date(2026, 0, 1, h).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })

function style(b: Booking, key: string, lane: number, lanes: number) {
  const top = offset(b.start, key)
  const bottom = offset(b.end, key)
  return {
    top: `${top}px`,
    height: `${Math.max(bottom - top, 22)}px`,
    left: `calc(${(lane / lanes) * 100}% + 2px)`,
    width: `calc(${100 / lanes}% - 4px)`,
  }
}
const nowTop = computed(() => {
  const k = dateKey(new Date(props.now))
  return props.days.includes(k) ? offset(new Date(props.now).toISOString(), k) : null
})
const nowDay = computed(() => dateKey(new Date(props.now)))
const who = (b: Booking) => (b.advisorId in props.names ? props.names[b.advisorId]! : `advisor ${short(b.advisorId)}`)
const label = (b: Booking) => `${fmtTime(b.start)} to ${fmtTime(b.end)}, ${who(b)}, ${statusText(b.status)}`
</script>

<template>
  <div class="grid-scroll">
    <div class="grid" :style="{ '--cols': days.length }">
      <div class="g-head">
        <span class="g-gutter"></span>
        <component
          :is="days.length > 1 ? 'button' : 'div'" v-for="d in days" :key="d" class="g-day" :class="{ today: d === today }"
          :type="days.length > 1 ? 'button' : undefined" :aria-label="fmtDayLong(d)" @click="days.length > 1 && emit('openDay', d)"
        >{{ fmtDayShort(d) }}</component>
      </div>
      <div class="g-body" :style="{ height: height + 'px' }">
        <div class="g-gutter">
          <span v-for="(h, i) in hours" :key="h" class="g-hour" :style="{ top: i * HOUR_PX + 'px' }">{{ hourLabel(h) }}</span>
        </div>
        <div v-for="c in columns" :key="c.key" class="g-col" :class="{ today: c.key === today }" :style="{ '--hour': HOUR_PX + 'px' }">
          <button
            v-for="x in c.items" :key="x.b.id" type="button" class="block" :class="[x.b.status, { flash: flashing[x.b.id], sel: x.b.id === selectedId }]"
            :style="style(x.b, c.key, x.lane, x.lanes)" :aria-label="label(x.b)" @click="emit('select', x.b.id)"
          >
            <span class="b-time">{{ fmtTime(x.b.start) }}</span>
            <span class="b-who">{{ who(x.b) }}</span>
            <span class="b-st">{{ statusText(x.b.status) }}</span>
          </button>
          <span v-if="c.key === nowDay && nowTop !== null" class="nowline" :style="{ top: nowTop + 'px' }" aria-hidden="true"></span>
        </div>
      </div>
    </div>
  </div>
</template>
