<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { branches, confirm, free, types, type Booking, type Branch, type Type } from './api'

const emit = defineEmits<{ expired: [] }>()
const typeList = ref<Type[]>([])
const branchList = ref<Branch[]>([])
const type = ref<Type>()
const branch = ref<Branch>()
const day = ref('')
const starts = ref<string[]>([])
const nearby = ref<string[]>([])
const done = ref<Booking>()
const msg = ref('')

const fmt = (iso: string) => new Date(iso).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })
const guard = async (f: () => Promise<void>) => {
  try { await f() } catch (e) { if (String(e).endsWith(': 401')) emit('expired'); else msg.value = String(e) }
}

onMounted(() => guard(async () => { typeList.value = await types() }))
watch(type, () => guard(async () => {
  branch.value = undefined
  branchList.value = type.value ? await branches(type.value.skillId) : []
}))
const loadFree = () => guard(async () => {
  if (!type.value || !branch.value || !day.value) return
  // the user's local day, as two instants
  const from = new Date(`${day.value}T00:00`)
  const to = new Date(from)
  to.setDate(to.getDate() + 1)
  starts.value = (await free(branch.value.id, type.value.id, from, to)).starts
})
watch([type, branch, day], loadFree)
// Another customer may take a time while this tab is in the background.
const onVisible = () => { if (!document.hidden) loadFree() }
onMounted(() => document.addEventListener('visibilitychange', onVisible))
onUnmounted(() => document.removeEventListener('visibilitychange', onVisible))

const book = (start: string) => guard(async () => {
  msg.value = ''
  nearby.value = []
  const r = await confirm(branch.value!.id, type.value!.id, start)
  if ('booking' in r) { done.value = r.booking; return }
  msg.value = r.code === 'one_booking_per_day' ? 'You already have a booking that day.' : 'That time was just taken. Nearby times:'
  nearby.value = r.nearby
  await loadFree()
})
</script>

<template>
  <p v-if="done" class="ok">Booked {{ fmt(done.start) }} (booking {{ done.id }}). A confirmation email is on its way.</p>
  <template v-else>
    <label>Service
      <select v-model="type">
        <option :value="undefined" disabled>choose</option>
        <option v-for="t in typeList" :key="t.id" :value="t">{{ t.name }}</option>
      </select>
    </label>
    <label v-if="type">Branch
      <select v-model="branch">
        <option :value="undefined" disabled>choose</option>
        <option v-for="b in branchList" :key="b.id" :value="b">{{ b.name }}</option>
      </select>
    </label>
    <label v-if="branch">Day <input type="date" v-model="day" /></label>
    <p v-if="msg" class="err">{{ msg }}</p>
    <ul v-if="nearby.length">
      <li v-for="s in nearby" :key="s"><button @click="book(s)">{{ fmt(s) }}</button></li>
    </ul>
    <p v-if="branch && day && !starts.length">No free times.</p>
    <ul>
      <li v-for="s in starts" :key="s"><button @click="book(s)">{{ fmt(s) }}</button></li>
    </ul>
  </template>
</template>
