<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { branches, confirm, types, type Booking, type Branch, type Type } from './api'
import { fmtDay, fmtRange, fmtTime, isUnauthorised, refusal, zone } from './format'
import SlotPicker from './SlotPicker.vue'
import { upsert } from './store'

const props = defineProps<{ clientId: string }>()
const emit = defineEmits<{ expired: []; goBookings: [] }>()

type Step = 'service' | 'time' | 'review' | 'done'
const step = ref<Step>('service')
const typeList = ref<Type[]>([])
const branchList = ref<Branch[]>([])
const typeId = ref('')
const branchId = ref('')
const start = ref('')
const nearby = ref<string[]>([])
const done = ref<Booking>()
const msg = ref('')
const loadingTypes = ref(true)
const loadingBranches = ref(false)
const sending = ref(false)
const picker = ref<InstanceType<typeof SlotPicker>>()

const type = computed(() => typeList.value.find((t) => t.id === typeId.value))
const branch = computed(() => branchList.value.find((b) => b.id === branchId.value))
const end = computed(() => (type.value && start.value ? new Date(Date.parse(start.value) + type.value.durationMinutes * 60_000).toISOString() : ''))
const labels: Record<Step, string> = { service: 'Service and branch', time: 'Day and time', review: 'Review', done: 'Booked' }
const order: Step[] = ['service', 'time', 'review']

const guard = async (f: () => Promise<void>, busy?: { value: boolean }) => {
  if (busy) busy.value = true
  try { await f() } catch (e) { if (isUnauthorised(e)) emit('expired'); else msg.value = `Something went wrong (${String(e)}).` } finally { if (busy) busy.value = false }
}
const loadTypes = () => guard(async () => { msg.value = ''; typeList.value = await types() }, loadingTypes)
onMounted(loadTypes)
watch(typeId, () => {
  branchId.value = ''
  branchList.value = []
  const t = type.value
  if (t) guard(async () => { branchList.value = await branches(t.skillId) }, loadingBranches)
})
watch(branchId, () => { start.value = '' })

async function book() {
  if (!type.value || !branch.value || !start.value) throw new Error('booking needs a service, a branch and a time')
  const t = type.value
  const b = branch.value
  msg.value = ''
  nearby.value = []
  await guard(async () => {
    const r = await confirm(b.id, t.id, start.value)
    if ('booking' in r) {
      upsert(props.clientId, { ...r.booking, branchName: b.name, typeName: t.name, durationMinutes: t.durationMinutes })
      done.value = r.booking
      step.value = 'done'
      return
    }
    msg.value = refusal(r.code)
    nearby.value = r.nearby
    if (r.code === 'slot_taken') { start.value = ''; step.value = 'time'; await picker.value?.refresh() }
  }, sending)
}
const again = () => { done.value = undefined; start.value = ''; nearby.value = []; msg.value = ''; typeId.value = ''; step.value = 'service' }
</script>

<template>
  <ol v-if="step !== 'done'" class="steps" aria-label="Progress">
    <li v-for="s in order" :key="s" :class="{ on: s === step, past: order.indexOf(s) < order.indexOf(step) }" :aria-current="s === step ? 'step' : undefined">{{ labels[s] }}</li>
  </ol>
  <p v-if="msg" class="note err" role="alert">{{ msg }}</p>

  <!-- 1. service and branch -->
  <section v-if="step === 'service'" class="stack">
    <fieldset>
      <legend>What do you need help with?</legend>
      <div v-if="loadingTypes" role="status" aria-label="Loading services"><div class="skeleton"></div><div class="skeleton"></div><div class="skeleton"></div></div>
      <p v-else-if="!typeList.length && !msg" class="empty">No appointment types are offered right now.</p>
      <p v-else-if="!typeList.length"><button type="button" class="btn ghost" @click="loadTypes">Try again</button></p>
      <label v-for="t in typeList" :key="t.id" class="choice">
        <input v-model="typeId" type="radio" name="type" :value="t.id" />
        <span class="face"><strong>{{ t.name }}</strong><span class="muted small">{{ t.durationMinutes }} min</span></span>
      </label>
    </fieldset>
    <fieldset v-if="type">
      <legend>Which branch?</legend>
      <div v-if="loadingBranches" role="status" aria-label="Loading branches"><div class="skeleton"></div><div class="skeleton"></div></div>
      <p v-else-if="!branchList.length" class="empty">No branch offers {{ type.name }} at the moment.</p>
      <label v-for="b in branchList" :key="b.id" class="choice">
        <input v-model="branchId" type="radio" name="branch" :value="b.id" />
        <span class="face"><strong>{{ b.name }}</strong></span>
      </label>
    </fieldset>
    <div class="row end"><button type="button" class="btn" :disabled="!branch" @click="step = 'time'">Choose a day</button></div>
  </section>

  <!-- 2. calendar and times -->
  <section v-else-if="step === 'time' && type && branch" class="stack">
    <p class="muted">{{ type.name }} ({{ type.durationMinutes }} min) at <strong>{{ branch.name }}</strong></p>
    <SlotPicker ref="picker" v-model="start" :branch-id="branch.id" :type-id="type.id" @expired="emit('expired')" />
    <div v-if="nearby.length" class="note info">
      Nearest free times:
      <span class="row"><button v-for="s in nearby" :key="s" type="button" class="btn ghost" @click="start = s; step = 'review'; msg = ''">{{ fmtDay(s) }}, {{ fmtTime(s) }}</button></span>
    </div>
    <div class="row end">
      <button type="button" class="btn ghost" @click="step = 'service'">Back</button>
      <button type="button" class="btn" :disabled="!start" @click="step = 'review'">Review</button>
    </div>
  </section>

  <!-- 3. summary -->
  <section v-else-if="step === 'review' && type && branch" class="stack">
    <h2>Check your appointment</h2>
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
      <button type="button" class="btn ghost" :disabled="sending" @click="step = 'time'">Change time</button>
      <button type="button" class="btn" :disabled="sending" @click="book">{{ sending ? 'Booking...' : 'Confirm booking' }}</button>
    </div>
  </section>

  <!-- 4. confirmation -->
  <section v-else-if="step === 'done' && done && type && branch" class="stack" aria-live="polite">
    <div class="ticket">
      <h2>You are booked</h2>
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
