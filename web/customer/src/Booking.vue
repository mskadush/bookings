<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { branches, confirm, types, type Booking, type Branch, type Type } from './api'
import DayPicker from './DayPicker.vue'
import { fmtDay, fmtRange, fmtTime, isUnauthorised, refusal, zone } from './format'
import Pager from './Pager.vue'
import { PAGE_SIZE, pageOf, slicePage } from './paging'
import { upsert } from './store'
import TimePicker from './TimePicker.vue'

const props = defineProps<{ clientId: string }>()
const emit = defineEmits<{ expired: []; goBookings: [] }>()

// One page per step. The step lives in history.state, so the browser's Back and Forward move between pages.
const STEPS = ['service', 'branch', 'day', 'time', 'review', 'done'] as const
type Step = (typeof STEPS)[number]
const isStep = (v: unknown): v is Step => typeof v === 'string' && (STEPS as readonly string[]).includes(v)
const step = ref<Step>('service')
const typeList = ref<Type[]>([])
const branchList = ref<Branch[]>([])
const typeId = ref('')
const branchId = ref('')
const day = ref('')
const start = ref('')
const nearby = ref<string[]>([])
const done = ref<Booking>()
const msg = ref('')
const loadingTypes = ref(true)
const loadingBranches = ref(false)
const sending = ref(false)
const typePage = ref(1)
const branchPage = ref(1)

const type = computed(() => typeList.value.find((t) => t.id === typeId.value))
const branch = computed(() => branchList.value.find((b) => b.id === branchId.value))
const end = computed(() => (type.value && start.value ? new Date(Date.parse(start.value) + type.value.durationMinutes * 60_000).toISOString() : ''))
const labels: Record<Exclude<Step, 'done'>, string> = { service: 'Service', branch: 'Branch', day: 'Day', time: 'Time', review: 'Review' }
const order = ['service', 'branch', 'day', 'time', 'review'] as const
const typesOnPage = computed(() => slicePage(typeList.value, typePage.value, PAGE_SIZE))
const branchesOnPage = computed(() => slicePage(branchList.value, branchPage.value, PAGE_SIZE))

const guard = async (f: () => Promise<void>, busy?: { value: boolean }) => {
  if (busy) busy.value = true
  try { await f() } catch (e) { if (isUnauthorised(e)) emit('expired'); else msg.value = `Something went wrong (${String(e)}).` } finally { if (busy) busy.value = false }
}
const loadTypes = () => guard(async () => { msg.value = ''; typeList.value = await types(); typePage.value = 1 }, loadingTypes)

// A page can be shown only when what it needs has been chosen.
const allowed = (s: Step) => {
  switch (s) {
    case 'service': return true
    case 'branch': return !!type.value
    case 'day': return !!branch.value
    case 'time': return !!branch.value && !!day.value
    case 'review': return !!branch.value && !!start.value
    case 'done': return !!done.value
  }
}
// show the page that holds the chosen item when a list step is entered
function showChosen() {
  const t = typeList.value.findIndex((x) => x.id === typeId.value)
  typePage.value = t < 0 ? 1 : pageOf(t, PAGE_SIZE)
  const b = branchList.value.findIndex((x) => x.id === branchId.value)
  branchPage.value = b < 0 ? 1 : pageOf(b, PAGE_SIZE)
}
function show(s: Step) {
  msg.value = ''
  nearby.value = []
  step.value = s
  showChosen()
}
function go(s: Step) {
  show(s)
  history.pushState({ bookingStep: s }, '')
}
const onPop = (e: PopStateEvent) => {
  const s: unknown = e.state?.bookingStep
  if (!isStep(s)) return
  if (done.value && s !== 'done') { reset(); history.replaceState({ bookingStep: 'service' }, ''); return }
  show(allowed(s) ? s : 'service')
}
// move keyboard focus to the new page's title so a screen reader announces it
watch(step, () => nextTick(() => document.querySelector<HTMLElement>('[data-step-title]')?.focus()))

onMounted(() => {
  history.replaceState({ bookingStep: 'service' }, '')
  window.addEventListener('popstate', onPop)
  loadTypes()
})
onUnmounted(() => window.removeEventListener('popstate', onPop))
watch(typeId, () => {
  branchId.value = ''
  branchList.value = []
  branchPage.value = 1
  const t = type.value
  if (t) guard(async () => { branchList.value = await branches(t.skillId) }, loadingBranches)
})
watch(branchId, () => { day.value = ''; start.value = '' })

// Choosing moves on. These are buttons: a click, Enter or Space picks, arrow keys never do.
function pickType(t: Type) {
  typeId.value = t.id
  go('branch')
}
function pickBranch(b: Branch) {
  branchId.value = b.id
  go('day')
}
function pickDay(key: string) {
  if (key !== day.value) { day.value = key; start.value = '' }
  go('time')
}
function pickTime(s: string) {
  start.value = s
  go('review')
}

async function book() {
  if (!type.value || !branch.value || !start.value) throw new Error('booking needs a service, a branch and a time')
  const t = type.value
  const b = branch.value
  msg.value = ''
  await guard(async () => {
    const r = await confirm(b.id, t.id, start.value)
    if ('booking' in r) {
      upsert(props.clientId, { ...r.booking, branchName: b.name, typeName: t.name, durationMinutes: t.durationMinutes })
      done.value = r.booking
      go('done')
      return
    }
    if (r.code === 'slot_taken') { start.value = ''; go('time') }
    msg.value = refusal(r.code)
    nearby.value = r.nearby
  }, sending)
}
function reset() {
  done.value = undefined; start.value = ''; day.value = ''; nearby.value = []; msg.value = ''; typeId.value = ''; show('service')
}
const again = () => { reset(); history.pushState({ bookingStep: 'service' }, '') }
</script>

<template>
  <ol v-if="step !== 'done'" class="steps" aria-label="Progress">
    <li v-for="s in order" :key="s" :class="{ on: s === step, past: order.indexOf(s) < order.indexOf(step) }" :aria-current="s === step ? 'step' : undefined">{{ labels[s] }}</li>
  </ol>
  <p v-if="msg" class="note err" role="alert">{{ msg }}</p>

  <!-- 1. service -->
  <section v-if="step === 'service'" class="stack">
    <h2 data-step-title tabindex="-1">What do you need help with?</h2>
    <div v-if="loadingTypes" role="status" aria-label="Loading services"><div class="skeleton"></div><div class="skeleton"></div><div class="skeleton"></div></div>
    <p v-else-if="!typeList.length && !msg" class="empty">No appointment types are offered right now.</p>
    <p v-else-if="!typeList.length"><button type="button" class="btn ghost" @click="loadTypes">Try again</button></p>
    <ul v-else class="options">
      <li v-for="t in typesOnPage" :key="t.id">
        <button type="button" class="choice" :aria-pressed="t.id === typeId" @click="pickType(t)">
          <strong>{{ t.name }}</strong><span class="muted small">{{ t.durationMinutes }} min</span>
        </button>
      </li>
    </ul>
    <Pager v-model:page="typePage" :total="typeList.length" :size="PAGE_SIZE" />
    <div class="row end"><button type="button" class="btn" :disabled="!type" @click="go('branch')">Continue</button></div>
  </section>

  <!-- 2. branch -->
  <section v-else-if="step === 'branch' && type" class="stack">
    <h2 data-step-title tabindex="-1">Which branch?</h2>
    <p class="muted">{{ type.name }} ({{ type.durationMinutes }} min)</p>
    <div v-if="loadingBranches" role="status" aria-label="Loading branches"><div class="skeleton"></div><div class="skeleton"></div></div>
    <p v-else-if="!branchList.length" class="empty">No branch offers {{ type.name }} at the moment.</p>
    <ul v-else class="options">
      <li v-for="b in branchesOnPage" :key="b.id">
        <button type="button" class="choice" :aria-pressed="b.id === branchId" @click="pickBranch(b)"><strong>{{ b.name }}</strong></button>
      </li>
    </ul>
    <Pager v-model:page="branchPage" :total="branchList.length" :size="PAGE_SIZE" />
    <div class="row end">
      <button type="button" class="btn ghost" @click="go('service')">Back</button>
      <button type="button" class="btn" :disabled="!branch" @click="go('day')">Continue</button>
    </div>
  </section>

  <!-- 3. day -->
  <section v-else-if="step === 'day' && type && branch" class="stack">
    <h2 data-step-title tabindex="-1">Choose a day</h2>
    <p class="muted">{{ type.name }} at <strong>{{ branch.name }}</strong></p>
    <DayPicker :branch-id="branch.id" :type-id="type.id" :selected="day" @select="pickDay" @expired="emit('expired')" />
    <div class="row end">
      <button type="button" class="btn ghost" @click="go('branch')">Back</button>
      <button type="button" class="btn" :disabled="!day" @click="go('time')">Continue</button>
    </div>
  </section>

  <!-- 4. time -->
  <section v-else-if="step === 'time' && type && branch && day" class="stack">
    <h2 data-step-title tabindex="-1">Choose a time</h2>
    <p class="muted">{{ type.name }} ({{ type.durationMinutes }} min) at <strong>{{ branch.name }}</strong></p>
    <div v-if="nearby.length" class="note info">
      Nearest free times:
      <span class="row"><button v-for="s in nearby" :key="s" type="button" class="btn ghost" @click="pickTime(s)">{{ fmtDay(s) }}, {{ fmtTime(s) }}</button></span>
    </div>
    <TimePicker :branch-id="branch.id" :type-id="type.id" :day="day" :model-value="start" @update:model-value="pickTime" @expired="emit('expired')" />
    <div class="row end">
      <button type="button" class="btn ghost" @click="go('day')">Back</button>
      <button type="button" class="btn" :disabled="!start" @click="go('review')">Continue</button>
    </div>
  </section>

  <!-- 5. summary -->
  <section v-else-if="step === 'review' && type && branch" class="stack">
    <h2 data-step-title tabindex="-1">Check your appointment</h2>
    <div class="card">
      <dl class="facts">
        <dt>Service</dt><dd>{{ type.name }}</dd>
        <dt>Branch</dt><dd>{{ branch.name }}</dd>
        <dt>Date</dt><dd>{{ fmtDay(start) }}</dd>
        <dt>Time</dt><dd>{{ fmtRange(start, end) }} <span class="muted small">({{ zone() }})</span></dd>
      </dl>
    </div>
    <p class="muted small">You can have one booking a day. A confirmation email follows.</p>
    <div class="row end stackm">
      <button type="button" class="btn ghost" :disabled="sending" @click="go('time')">Change time</button>
      <button type="button" class="btn" :disabled="sending" @click="book">{{ sending ? 'Booking...' : 'Confirm booking' }}</button>
    </div>
  </section>

  <!-- 6. confirmation -->
  <section v-else-if="step === 'done' && done && type && branch" class="stack" aria-live="polite">
    <div class="ticket">
      <h2 data-step-title tabindex="-1">You are booked</h2>
      <p>{{ fmtDay(done.start) }}<br /><strong>{{ fmtRange(done.start, done.end) }}</strong> <span class="small">({{ zone() }})</span></p>
      <p class="small">Booking reference</p>
      <p class="ref">{{ done.id }}</p>
    </div>
    <div class="card">
      <dl class="facts"><dt>Service</dt><dd>{{ type.name }}</dd><dt>Branch</dt><dd>{{ branch.name }}</dd></dl>
    </div>
    <p class="muted small">A confirmation email is on its way. Bring the reference with you.</p>
    <div class="row end stackm">
      <button type="button" class="btn ghost" @click="again">Book another</button>
      <button type="button" class="btn" @click="emit('goBookings')">My bookings</button>
    </div>
  </section>
</template>
