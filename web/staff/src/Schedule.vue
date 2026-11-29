<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { addLeave, advisors, openingHours, putOpeningHours, removeLeave, shifts } from './api'
import type { Advisor, Shift, Span } from './api'
import Pager from './Pager.vue'
import { PAGE_SIZE, pageCount } from './paging'
import { groupWeeks, weekLabel } from './weeks'

const props = defineProps<{ branch: string }>()
const emit = defineEmits<{ changed: [] }>()
const DAY = 86_400_000
const TABS = ['hours', 'leave'] as const
type Tab = (typeof TABS)[number]

const tab = ref<Tab>('hours')
const hoursList = ref<Span[]>([])
const winFrom = ref(new Date())
const winTo = ref(new Date())
const weekIdx = ref(0)
const advisorList = ref<Advisor[]>([])
const leave = ref<Shift[]>([])
const leavePage = ref(1)
const advisor = ref<string>()
const hoursFrom = ref('')
const hoursTo = ref('')
const leaveFrom = ref('')
const leaveTo = ref('')
const msg = ref('')
const iso = (local: string) => new Date(local).toISOString()
const show = (t: string) =>
  new Date(t).toLocaleString([], { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' })

const weeks = computed(() => groupWeeks(hoursList.value, winFrom.value, winTo.value))
const week = computed(() => weeks.value[weekIdx.value]!)
const leaveRows = computed(() => leave.value.slice((leavePage.value - 1) * PAGE_SIZE, leavePage.value * PAGE_SIZE))

async function load() {
  const from = new Date()
  const to = new Date(from.getTime() + 30 * DAY)
  const win = { from: from.toISOString(), to: to.toISOString() }
  const spans = await openingHours(props.branch, win)
  const mine = advisor.value ? (await shifts(props.branch, advisor.value, win)).filter((s) => s.kind === 'LEAVE') : []
  winFrom.value = from
  winTo.value = to
  hoursList.value = spans
  leave.value = mine
  weekIdx.value = Math.min(weekIdx.value, groupWeeks(spans, from, to).length - 1)
  leavePage.value = Math.min(leavePage.value, pageCount(mine.length, PAGE_SIZE))
}
async function run(f?: () => Promise<unknown>) {
  try { msg.value = ''; await f?.(); await load(); if (f) emit('changed') } catch (e) { msg.value = String(e) }
}
onMounted(() => run(async () => { advisorList.value = await advisors(props.branch) }))
watch(advisor, () => { leavePage.value = 1; run() })
// replaces every span inside [from, to]: the browser-local times become one dated UTC span
const setHours = () => run(() => putOpeningHours(props.branch, [{ from: iso(hoursFrom.value), to: iso(hoursTo.value) }]))
const addL = () => run(() => addLeave(props.branch, advisor.value!, iso(leaveFrom.value), iso(leaveTo.value)))

// tabs: roving tabindex, arrow keys move between tabs and select them
async function onTabKey(e: KeyboardEvent) {
  const i = TABS.indexOf(tab.value)
  const next =
    e.key === 'ArrowRight' ? (i + 1) % TABS.length
    : e.key === 'ArrowLeft' ? (i + TABS.length - 1) % TABS.length
    : e.key === 'Home' ? 0
    : e.key === 'End' ? TABS.length - 1
    : -1
  if (next < 0) return
  e.preventDefault()
  tab.value = TABS[next]!
  await nextTick()
  document.getElementById(`tab-${tab.value}`)!.focus()
}
</script>

<template>
  <section class="sheet schedule">
    <h2>Opening hours and leave</h2>
    <p class="muted small">Manager only. Times are entered in your browser's time zone and stored as UTC instants.</p>
    <p v-if="msg" class="note err" role="alert">{{ msg }}</p>

    <div class="stabs" role="tablist" aria-label="Opening hours and leave" @keydown="onTabKey">
      <button id="tab-hours" type="button" role="tab" aria-controls="panel-hours" :aria-selected="tab === 'hours'"
        :tabindex="tab === 'hours' ? 0 : -1" @click="tab = 'hours'">Opening hours</button>
      <button id="tab-leave" type="button" role="tab" aria-controls="panel-leave" :aria-selected="tab === 'leave'"
        :tabindex="tab === 'leave' ? 0 : -1" @click="tab = 'leave'">Advisor leave</button>
    </div>

    <div v-if="tab === 'hours'" id="panel-hours" role="tabpanel" aria-labelledby="tab-hours">
      <div class="form">
        <label>From <input v-model="hoursFrom" type="datetime-local" /></label>
        <label>To <input v-model="hoursTo" type="datetime-local" /></label>
        <button type="button" class="btn solid" :disabled="!hoursFrom || !hoursTo" @click="setHours">Set opening hours</button>
      </div>
      <p class="muted small">Setting hours replaces every opening span inside the range you enter.</p>
      <div class="weeknav">
        <button type="button" class="btn sq" aria-label="Previous week" :disabled="weekIdx <= 0" @click="weekIdx--">◀</button>
        <h3 aria-live="polite">{{ weekLabel(week) }}</h3>
        <button type="button" class="btn sq" aria-label="Next week" :disabled="weekIdx >= weeks.length - 1" @click="weekIdx++">▶</button>
      </div>
      <ul class="ledger">
        <li v-for="h in week.items" :key="h.from"><span>Open</span> <span>{{ show(h.from) }}</span> <span>to</span> <span>{{ show(h.to) }}</span></li>
        <li v-if="!week.items.length" class="muted">Closed all week</li>
      </ul>
    </div>

    <div v-else id="panel-leave" role="tabpanel" aria-labelledby="tab-leave">
      <div class="form">
        <label>Advisor
          <select v-model="advisor">
            <option :value="undefined" disabled>choose an advisor</option>
            <option v-for="a in advisorList" :key="a.id" :value="a.id">{{ a.name }}{{ a.active ? '' : ' (inactive)' }}</option>
          </select>
        </label>
        <label>From <input v-model="leaveFrom" type="datetime-local" /></label>
        <label>To <input v-model="leaveTo" type="datetime-local" /></label>
        <button type="button" class="btn solid" :disabled="!leaveFrom || !leaveTo || !advisor" @click="addL">Add leave</button>
      </div>
      <ul class="ledger">
        <li v-for="s in leaveRows" :key="s.id">
          <span>Leave</span> <span>{{ show(s.from) }}</span> <span>to</span> <span>{{ show(s.to) }}</span>
          <button type="button" class="btn" @click="run(() => removeLeave(props.branch, advisor!, s.id))">Remove</button>
        </li>
        <li v-if="advisor && !leave.length" class="muted">No leave in the next 30 days.</li>
      </ul>
      <Pager v-model:page="leavePage" :total="leave.length" :size="PAGE_SIZE" />
    </div>
  </section>
</template>
