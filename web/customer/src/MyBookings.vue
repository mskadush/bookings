<script setup lang="ts">
import { computed, ref } from 'vue'
import { cancel, reschedule } from './api'
import { fmtDay, fmtRange, fmtTime, isUnauthorised, refusal, zone } from './format'
import SlotPicker from './SlotPicker.vue'
import { forget, loadSaved, upsert, type Saved } from './store'

const props = defineProps<{ clientId: string }>()
const emit = defineEmits<{ expired: []; goBook: [] }>()

const list = ref<Saved[]>(loadSaved(props.clientId))
const cancelling = ref('')
const moving = ref('')
const newStart = ref('')
const nearby = ref<string[]>([])
const busy = ref(false)
const msg = ref('')
const msgFor = ref('')

const now = () => Date.now()
const isLive = (b: Saved) => b.status === 'CONFIRMED' && Date.parse(b.end) > now()
const upcoming = computed(() => list.value.filter(isLive).sort((a, b) => a.start.localeCompare(b.start)))
const earlier = computed(() => list.value.filter((b) => !isLive(b)).sort((a, b) => b.start.localeCompare(a.start)))
const STATUS: Record<string, string> = { CONFIRMED: 'Confirmed', CANCELLED: 'Cancelled', COMPLETED: 'Completed', NO_SHOW: 'Missed' }
const statusText = (s: string) => (s in STATUS ? STATUS[s]! : s)
const badge = (s: string) => (s === 'CONFIRMED' || s === 'CANCELLED' ? s : 'other')

function store(b: Saved, fresh: Saved) {
  upsert(props.clientId, { ...b, ...fresh })
  list.value = loadSaved(props.clientId)
}
async function run(b: Saved, f: () => ReturnType<typeof cancel>, then: (fresh: Saved) => void) {
  busy.value = true
  msg.value = ''
  nearby.value = []
  try {
    const r = await f()
    if ('booking' in r) then({ ...b, ...r.booking })
    else { msg.value = refusal(r.code); msgFor.value = b.id; nearby.value = r.nearby }
  } catch (e) {
    if (isUnauthorised(e)) emit('expired')
    else { msg.value = `Something went wrong (${String(e)}).`; msgFor.value = b.id }
  } finally {
    busy.value = false
  }
}
const doCancel = (b: Saved) => run(b, () => cancel(b.id, b.version), (f) => { store(b, f); cancelling.value = '' })
const doMove = (b: Saved) => run(b, () => reschedule(b.id, b.version, newStart.value), (f) => { store(b, f); moving.value = ''; newStart.value = '' })
const startMove = (b: Saved) => { moving.value = b.id; cancelling.value = ''; newStart.value = ''; msg.value = ''; nearby.value = [] }
const startCancel = (b: Saved) => { cancelling.value = b.id; moving.value = ''; msg.value = '' }
const remove = (b: Saved) => { forget(props.clientId, b.id); list.value = loadSaved(props.clientId) }
</script>

<template>
  <h2>My bookings</h2>
  <p class="muted small">The bank keeps no list for you to read back, so this page shows the bookings made in this browser.</p>

  <p v-if="!list.length" class="empty">
    You have no bookings here yet.<br /><br />
    <button type="button" class="btn" @click="emit('goBook')">Book an appointment</button>
  </p>

  <template v-for="group in [{ title: 'Upcoming', items: upcoming }, { title: 'Earlier and cancelled', items: earlier }]" :key="group.title">
    <section v-if="group.items.length" :aria-label="group.title">
      <h3 class="muted" style="margin: 1rem 0 .5rem">{{ group.title }}</h3>
      <article v-for="b in group.items" :key="b.id" class="card bk" :class="{ gone: !isLive(b) }">
        <h3>
          <span>{{ b.typeName }} at {{ b.branchName }}</span>
          <span class="badge" :class="badge(b.status)">{{ statusText(b.status) }}</span>
        </h3>
        <p>{{ fmtDay(b.start) }}, <strong>{{ fmtRange(b.start, b.end) }}</strong> <span class="muted small">({{ zone() }})</span></p>
        <p class="muted small">Reference <span style="font-family: ui-monospace, Menlo, monospace; word-break: break-all">{{ b.id }}</span></p>
        <p v-if="msg && msgFor === b.id" class="note err" role="alert">{{ msg }}</p>

        <div v-if="cancelling === b.id" class="note info" role="group" aria-label="Confirm cancellation">
          Cancel this booking? The time is released for others.
          <span class="row">
            <button type="button" class="btn danger" :disabled="busy" @click="doCancel(b)">{{ busy ? 'Cancelling...' : 'Yes, cancel it' }}</button>
            <button type="button" class="btn ghost" :disabled="busy" @click="cancelling = ''">Keep it</button>
          </span>
        </div>

        <div v-else-if="moving === b.id" class="stack">
          <h3>Pick a new time</h3>
          <SlotPicker v-model="newStart" :branch-id="b.branchId" :type-id="b.typeId" @expired="emit('expired')" />
          <div v-if="nearby.length" class="note info">
            Nearest free times:
            <span class="row"><button v-for="s in nearby" :key="s" type="button" class="btn ghost" @click="newStart = s">{{ fmtDay(s) }}, {{ fmtTime(s) }}</button></span>
          </div>
          <p v-if="newStart" class="note ok">Move to {{ fmtDay(newStart) }}, {{ fmtTime(newStart) }}?</p>
          <div class="row end">
            <button type="button" class="btn ghost" :disabled="busy" @click="moving = ''">Never mind</button>
            <button type="button" class="btn" :disabled="busy || !newStart" @click="doMove(b)">{{ busy ? 'Moving...' : 'Move booking' }}</button>
          </div>
        </div>

        <div v-else class="row">
          <template v-if="isLive(b)">
            <button type="button" class="btn ghost" @click="startMove(b)">Reschedule</button>
            <button type="button" class="btn ghost" @click="startCancel(b)">Cancel</button>
          </template>
          <button v-else type="button" class="btn ghost" :aria-label="`Remove ${b.typeName} on ${fmtDay(b.start)} from this list`" @click="remove(b)">Remove from list</button>
        </div>
      </article>
    </section>
  </template>
</template>
