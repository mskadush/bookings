<script setup lang="ts">
import { ref } from 'vue'
import { addClosure, addLeave, removeClosure, removeLeave } from './api'

const props = defineProps<{ branch: number }>()
const emit = defineEmits<{ changed: [] }>()
// The API has no list route: these are the closures and leave created in this session.
type Item = { id: number; label: string; advisor?: number }
const items = ref<Item[]>([])
const from = ref('')
const to = ref('')
const reason = ref('')
const advisor = ref<number>()
const msg = ref('')
const iso = (local: string) => new Date(local).toISOString()

async function run(f: () => Promise<void>) {
  try { msg.value = ''; await f(); emit('changed') } catch (e) { msg.value = String(e) }
}
const closure = () => run(async () => {
  const id = await addClosure(props.branch, iso(from.value), iso(to.value), reason.value)
  items.value.push({ id, label: `Closure ${from.value} to ${to.value} ${reason.value}` })
})
const leave = () => run(async () => {
  const id = await addLeave(props.branch, advisor.value!, iso(from.value), iso(to.value))
  items.value.push({ id, advisor: advisor.value, label: `Leave advisor ${advisor.value} ${from.value} to ${to.value}` })
})
const remove = (i: Item) => run(async () => {
  if (i.advisor === undefined) await removeClosure(props.branch, i.id)
  else await removeLeave(props.branch, i.advisor, i.id)
  items.value = items.value.filter((x) => x !== i)
})
</script>

<template>
  <h2>Closures and leave (manager)</h2>
  <p v-if="msg" class="err">{{ msg }}</p>
  <input type="datetime-local" v-model="from" /> to <input type="datetime-local" v-model="to" />
  <input v-model="reason" placeholder="reason" />
  <button :disabled="!from || !to" @click="closure">Add closure</button>
  <input type="number" v-model.number="advisor" placeholder="advisor id" />
  <button :disabled="!from || !to || !advisor" @click="leave">Add leave</button>
  <ul>
    <li v-for="i in items" :key="`${i.advisor ?? 'c'}-${i.id}`">{{ i.label }} <button @click="remove(i)">Remove</button></li>
  </ul>
</template>
