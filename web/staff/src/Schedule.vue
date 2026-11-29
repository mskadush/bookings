<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { addLeave, advisors, openingHours, putOpeningHours, removeLeave, shifts } from './api'
import type { Advisor, Shift, Span } from './api'

const props = defineProps<{ branch: string }>()
const emit = defineEmits<{ changed: [] }>()
const DAY = 86_400_000
const win = () => ({ from: new Date().toISOString(), to: new Date(Date.now() + 30 * DAY).toISOString() })
const hoursList = ref<Span[]>([])
const advisorList = ref<Advisor[]>([])
const leave = ref<Shift[]>([])
const advisor = ref<string>()
const from = ref('')
const to = ref('')
const msg = ref('')
const iso = (local: string) => new Date(local).toISOString()
const show = (t: string) => new Date(t).toLocaleString([], { dateStyle: 'short', timeStyle: 'short' })

async function load() {
  hoursList.value = await openingHours(props.branch, win())
  leave.value = advisor.value
    ? (await shifts(props.branch, advisor.value, win())).filter((s) => s.kind === 'LEAVE')
    : []
}
async function run(f?: () => Promise<unknown>) {
  try { msg.value = ''; await f?.(); await load(); if (f) emit('changed') } catch (e) { msg.value = String(e) }
}
onMounted(() => run(async () => { advisorList.value = await advisors(props.branch) }))
watch(advisor, () => run())
// replaces every span inside [from, to]: the browser-local times become one dated UTC span
const setHours = () => run(() => putOpeningHours(props.branch, [{ from: iso(from.value), to: iso(to.value) }]))
const addL = () => run(() => addLeave(props.branch, advisor.value!, iso(from.value), iso(to.value)))
</script>

<template>
  <section class="sheet">
    <h2>Opening hours and leave</h2>
    <p class="muted small">Manager only. Times are entered in your browser's time zone and stored as UTC instants.</p>
    <p v-if="msg" class="note err" role="alert">{{ msg }}</p>

    <div class="form">
      <label>From <input v-model="from" type="datetime-local" /></label>
      <label>To <input v-model="to" type="datetime-local" /></label>
    </div>

    <h3>Opening hours, next 30 days</h3>
    <p class="muted small">Setting hours replaces every opening span inside the range you enter.</p>
    <p><button type="button" class="btn solid" :disabled="!from || !to" @click="setHours">Set opening hours</button></p>
    <ul class="ledger">
      <li v-for="h in hoursList" :key="h.from"><span>Open</span> <span>{{ show(h.from) }}</span> <span>to</span> <span>{{ show(h.to) }}</span></li>
      <li v-if="!hoursList.length" class="muted">No opening hours set in this window.</li>
    </ul>

    <h3>Advisor leave</h3>
    <div class="form">
      <label>Advisor
        <select v-model="advisor">
          <option :value="undefined" disabled>choose an advisor</option>
          <option v-for="a in advisorList" :key="a.id" :value="a.id">{{ a.name }}{{ a.active ? '' : ' (inactive)' }}</option>
        </select>
      </label>
      <button type="button" class="btn solid" :disabled="!from || !to || !advisor" @click="addL">Add leave for the range above</button>
    </div>
    <ul class="ledger">
      <li v-for="s in leave" :key="s.id">
        <span>Leave</span> <span>{{ show(s.from) }}</span> <span>to</span> <span>{{ show(s.to) }}</span>
        <button type="button" class="btn" @click="run(() => removeLeave(props.branch, advisor!, s.id))">Remove</button>
      </li>
      <li v-if="advisor && !leave.length" class="muted">No leave in the next 30 days.</li>
    </ul>
  </section>
</template>
