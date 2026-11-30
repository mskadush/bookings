<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { act, advisors, calendar, me, type Assignment, type Booking } from './api'
import { addDays, countByDay, dateKey, monthGrid, parseKey, startOfWeek, weekDays } from './calendar'
import Calendar from './Calendar.vue'
import { fetchDemoStaff, groupByBranch, rememberPick, storedPick, type DemoGroup } from './demo'
import Detail from './Detail.vue'
import { finishLogin, login, logout, token } from './auth'
import { API } from './env'
import { fmtDayLong, fmtSpan, refusal, short, zone } from './format'
import Grid from './Grid.vue'
import Schedule from './Schedule.vue'
import { stream } from './stream'

const authed = ref(false)
const ready = ref(false)
const pick = ref('')
const demo = ref<DemoGroup[]>([])
const demoErr = ref('')
const demoLoading = ref(false)
const rows = ref<Booking[]>([])
const monthRows = ref<Booking[]>([])
const err = ref('')
const note = ref('')
const ac = new AbortController()
const branches = ref<Assignment[]>([])
const branch = ref('')
const permissionSet = ref('')
const names = ref<Record<string, string>>({})
const namesNote = ref('')
const view = ref<'day' | 'week'>('week')
const tab = ref<'calendar' | 'hours'>('calendar')
const focus = ref(dateKey(new Date()))
const viewMonth = ref(new Date(new Date().getFullYear(), new Date().getMonth(), 1))
const selectedId = ref('')
const flashing = ref<Record<string, boolean>>({})
const loading = ref(false)
const busy = ref(false)
const nowMs = ref(Date.now())
const clock = setInterval(() => { nowMs.value = Date.now() }, 30_000)

const today = computed(() => dateKey(new Date(nowMs.value)))
const days = computed(() => (view.value === 'day' ? [focus.value] : weekDays(parseKey(focus.value)).map(dateKey)))
const range = computed(() => {
  const from = view.value === 'day' ? parseKey(focus.value) : startOfWeek(parseKey(focus.value))
  return { from, to: addDays(from, view.value === 'day' ? 1 : 7) }
})
const monthRange = computed(() => {
  const grid = monthGrid(viewMonth.value.getFullYear(), viewMonth.value.getMonth())
  return { from: parseKey(grid[0]![0]!.key), to: addDays(parseKey(grid[grid.length - 1]![6]!.key), 1) }
})
const title = computed(() => (view.value === 'day' ? fmtDayLong(focus.value) : fmtSpan(days.value[0]!, days.value[6]!)))
const marks = computed(() => countByDay(monthRows.value.filter((b) => b.status !== 'CANCELLED').map((b) => b.start)))
const selected = computed(() => rows.value.find((b) => b.id === selectedId.value))
const isManager = computed(() => permissionSet.value === 'manager')

// what a booking looks like, for spotting a change between two reads
const signature = (b: Booking) => `${b.version}|${b.status}|${b.start}|${b.advisorId}`
let lastWindow = ''
let seq = 0

function flash(changed: string[]) {
  if (!changed.length) return
  flashing.value = { ...flashing.value, ...Object.fromEntries(changed.map((id) => [id, true])) }
  setTimeout(() => {
    const next = { ...flashing.value }
    for (const id of changed) delete next[id]
    flashing.value = next
  }, 2400)
}

async function refetch() {
  const mine = ++seq
  const r = range.value
  const m = monthRange.value
  const win = `${branch.value}|${r.from.getTime()}|${r.to.getTime()}`
  loading.value = true
  try {
    const [inView, inMonth] = await Promise.all([calendar(branch.value, r.from, r.to), calendar(branch.value, m.from, m.to)])
    if (mine !== seq) return
    // a change seen in the same window as the last read is a live update: flash it
    if (win === lastWindow) {
      const before = new Map(rows.value.map((b) => [b.id, signature(b)]))
      flash(inView.filter((b) => before.get(b.id) !== signature(b)).map((b) => b.id))
    }
    lastWindow = win
    rows.value = inView
    monthRows.value = inMonth
    err.value = ''
  } catch (e) {
    if (mine !== seq) return
    err.value = String(e)
    if (String(e).endsWith(': 401')) out()
  } finally {
    if (mine === seq) loading.value = false
  }
}
async function run(b: Booking, what: Parameters<typeof act>[1]) {
  busy.value = true
  note.value = ''
  try {
    const code = await act(b.id, what, b.version)
    if (code) note.value = refusal(code)
  } catch (e) {
    note.value = String(e)
    if (String(e).endsWith(': 401')) out()
  } finally {
    busy.value = false
  }
  await refetch()
}
async function start(a: Assignment) {
  const id = a.branchId
  branch.value = id
  permissionSet.value = a.permissionSet
  await refetch()
  // advisor names are an extra: a manager route may refuse a plain staff member
  try {
    names.value = Object.fromEntries((await advisors(id)).map((x) => [x.id, x.name]))
  } catch {
    namesNote.value = 'Advisor names are not available to you; ids are shown instead.'
  }
  // The stream refetches on connect, on every event (RESYNC included) and after each reconnect.
  stream(`${API}/staff/branches/${id}/events`, token()!, refetch, ac.signal)
}
async function loadDemo() {
  demoLoading.value = true
  demoErr.value = ''
  try {
    const list = await fetchDemoStaff()
    demo.value = groupByBranch(list)
    pick.value = storedPick(list)
  } catch (e) {
    demoErr.value = `Could not load the staff list (${String(e)}).`
  } finally {
    demoLoading.value = false
  }
}
const signIn = () => { rememberPick(pick.value); login(pick.value) }
const out = () => { logout(); authed.value = false; ac.abort() }

const shift = (n: number) => { focus.value = dateKey(addDays(parseKey(focus.value), n * (view.value === 'day' ? 1 : 7))) }
const goToday = () => { focus.value = today.value }
const pickDay = (key: string) => { focus.value = key }
const openDay = (key: string) => { focus.value = key; view.value = 'day' }

watch(focus, (k) => {
  const d = parseKey(k)
  if (d.getMonth() !== viewMonth.value.getMonth() || d.getFullYear() !== viewMonth.value.getFullYear()) viewMonth.value = new Date(d.getFullYear(), d.getMonth(), 1)
})
watch(() => `${range.value.from.getTime()}|${range.value.to.getTime()}|${monthRange.value.from.getTime()}`, () => { if (branch.value) { selectedId.value = ''; refetch() } })

onMounted(async () => {
  try {
    authed.value = !!(await finishLogin())
  } catch (e) {
    err.value = String(e)
  }
  ready.value = true
  if (!authed.value) { await loadDemo(); return }
  try {
    branches.value = await me()
    if (branches.value.length === 1) await start(branches.value[0]!)
  } catch (e) {
    err.value = String(e)
  }
})
onUnmounted(() => { ac.abort(); clearInterval(clock) })
</script>

<template>
  <header class="top">
    <h1>Branch schedule</h1>
    <span v-if="branch" class="muted">Branch <span class="mono">{{ short(branch) }}</span></span>
    <nav v-if="branch && isManager" class="tabs" aria-label="Sections">
      <button type="button" :aria-current="tab === 'calendar' ? 'page' : undefined" @click="tab = 'calendar'">Calendar</button>
      <button type="button" :aria-current="tab === 'hours' ? 'page' : undefined" @click="tab = 'hours'">Hours and leave</button>
    </nav>
    <span class="spacer"></span>
    <button v-if="authed" type="button" class="btn" @click="out">Log out</button>
  </header>

  <p v-if="err && !branch" class="note err" role="alert">{{ err }}</p>
  <p v-if="!ready" class="muted" role="status"><span class="spin"></span>Loading...</p>

  <main v-else-if="!authed" class="sheet login">
    <h2>Staff sign in</h2>
    <p class="muted">For advisors and branch staff.</p>
    <p class="demo-note">Demo sign-in: pick any staff member. Staff see only their own branch's bookings.</p>
    <p v-if="demoLoading" class="muted" role="status"><span class="spin"></span>Loading staff...</p>
    <div v-else-if="demoErr" class="note err" role="alert">{{ demoErr }} <button type="button" class="btn" @click="loadDemo">Retry</button></div>
    <label v-else>Staff member
      <select v-model="pick">
        <option value="" disabled>Choose a staff member</option>
        <optgroup v-for="g in demo" :key="g.branch" :label="g.branch">
          <option v-for="m in g.members" :key="m.subject" :value="m.subject">{{ m.subject }} · {{ m.role }}</option>
        </optgroup>
      </select>
    </label>
    <button type="button" class="btn solid" :disabled="!pick" @click="signIn">Log in</button>
  </main>

  <main v-else-if="!branches.length && !err" class="empty">You have no branch assignment today.</main>

  <main v-else-if="!branch" class="sheet">
    <h2>Choose a branch</h2>
    <ul class="plain">
      <li v-for="a in branches" :key="a.branchId">
        <button type="button" class="btn wide" @click="start(a)">Branch <span class="mono">{{ short(a.branchId) }}</span> <span class="muted">({{ a.permissionSet }})</span></button>
      </li>
    </ul>
  </main>

  <main v-else-if="tab === 'hours' && isManager">
    <Schedule :branch="branch" @changed="refetch" />
  </main>

  <main v-else class="shell">
    <aside class="side" aria-label="Date navigation">
      <Calendar
        :month="viewMonth" :today="today" :selected="focus" :marks="marks" :disable-past="false"
        :can-prev="true" :highlight-week="view === 'week'" @select="pickDay" @navigate="viewMonth = $event"
      />
      <p class="muted small">A dot marks a day with bookings.</p>
      <p class="muted small">Times in {{ zone() }}.</p>
      <dl class="key" aria-label="Status key">
        <dt><i class="sw CONFIRMED"></i>Confirmed</dt>
        <dt><i class="sw COMPLETED"></i>Completed</dt>
        <dt><i class="sw NO_SHOW"></i>No-show</dt>
        <dt><i class="sw CANCELLED"></i>Cancelled</dt>
      </dl>
      <p v-if="namesNote" class="muted small">{{ namesNote }}</p>
    </aside>

    <section class="main" aria-label="Schedule">
      <div class="bar">
        <button type="button" class="btn" @click="goToday">Today</button>
        <button type="button" class="btn sq" :aria-label="view === 'day' ? 'Previous day' : 'Previous week'" @click="shift(-1)">&lsaquo;</button>
        <button type="button" class="btn sq" :aria-label="view === 'day' ? 'Next day' : 'Next week'" @click="shift(1)">&rsaquo;</button>
        <h2 class="when" aria-live="polite">{{ title }}</h2>
        <span class="spacer"></span>
        <span v-if="loading" class="muted small" role="status"><span class="spin"></span>Updating</span>
        <div class="seg" role="group" aria-label="View">
          <button type="button" :aria-pressed="view === 'day'" @click="view = 'day'">Day</button>
          <button type="button" :aria-pressed="view === 'week'" @click="view = 'week'">Week</button>
        </div>
      </div>
      <div v-if="err" class="note err" role="alert">{{ err }} <button type="button" class="btn" @click="refetch">Retry</button></div>
      <p v-if="note" class="note err" role="alert">{{ note }}</p>
      <Grid :days="days" :rows="rows" :names="names" :flashing="flashing" :selected-id="selectedId" :today="today" :now="nowMs" @select="selectedId = $event" @open-day="openDay" />
      <p v-if="!loading && !err && !rows.length" class="empty">Nothing booked {{ view === 'day' ? 'on this day' : 'this week' }}.</p>
    </section>

    <Detail
      v-if="selected" :booking="selected" :advisor="names[selected.advisorId]" :busy="busy" :now="nowMs"
      @close="selectedId = ''" @cancel="run(selected, 'cancel')" @finish="run(selected, { status: $event })"
    />
  </main>
</template>
