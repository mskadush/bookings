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
  <h2>Opening hours and leave (manager)</h2>
  <p v-if="msg" class="err">{{ msg }}</p>
  <input type="datetime-local" v-model="from" /> to <input type="datetime-local" v-model="to" />
  <button :disabled="!from || !to" @click="setHours">Set opening hours</button>
  <ul>
    <li v-for="h in hoursList" :key="h.from">Open {{ show(h.from) }} to {{ show(h.to) }}</li>
  </ul>
  <select v-model="advisor">
    <option :value="undefined" disabled>advisor</option>
    <option v-for="a in advisorList" :key="a.id" :value="a.id">{{ a.name }}{{ a.active ? '' : ' (inactive)' }}</option>
  </select>
  <button :disabled="!from || !to || !advisor" @click="addL">Add leave</button>
  <ul>
    <li v-for="s in leave" :key="s.id">
      Leave {{ show(s.from) }} to {{ show(s.to) }}
      <button @click="run(() => removeLeave(props.branch, advisor!, s.id))">Remove</button>
    </li>
  </ul>
</template>
