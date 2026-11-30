<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { addClosure, addLeave, advisors, closures, removeClosure, removeLeave, shifts } from './api'
import type { Advisor, Closure, Shift } from './api'

const props = defineProps<{ branch: number }>()
const emit = defineEmits<{ changed: [] }>()
const DAY = 86_400_000
const win = () => ({ from: new Date().toISOString(), to: new Date(Date.now() + 30 * DAY).toISOString() })
const closureList = ref<Closure[]>([])
const advisorList = ref<Advisor[]>([])
const leave = ref<Shift[]>([])
const advisor = ref<number>()
const from = ref('')
const to = ref('')
const reason = ref('')
const msg = ref('')
const iso = (local: string) => new Date(local).toISOString()
const show = (t: string) => new Date(t).toLocaleString([], { dateStyle: 'short', timeStyle: 'short' })

async function load() {
  closureList.value = await closures(props.branch, win())
  leave.value = advisor.value
    ? (await shifts(props.branch, advisor.value, win())).filter((s) => s.kind === 'LEAVE')
    : []
}
async function run(f?: () => Promise<unknown>) {
  try { msg.value = ''; await f?.(); await load(); if (f) emit('changed') } catch (e) { msg.value = String(e) }
}
onMounted(() => run(async () => { advisorList.value = await advisors(props.branch) }))
watch(advisor, () => run())
const addC = () => run(() => addClosure(props.branch, iso(from.value), iso(to.value), reason.value))
const addL = () => run(() => addLeave(props.branch, advisor.value!, iso(from.value), iso(to.value)))
</script>

<template>
  <h2>Closures and leave (manager)</h2>
  <p v-if="msg" class="err">{{ msg }}</p>
  <input type="datetime-local" v-model="from" /> to <input type="datetime-local" v-model="to" />
  <input v-model="reason" placeholder="reason" />
  <button :disabled="!from || !to" @click="addC">Add closure</button>
  <ul>
    <li v-for="c in closureList" :key="c.id">
      Closure {{ show(c.from) }} to {{ show(c.to) }} {{ c.reason }}
      <button @click="run(() => removeClosure(props.branch, c.id))">Remove</button>
    </li>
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
