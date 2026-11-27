<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { act, calendar, type Booking } from './api'
import { finishLogin, login, logout, token } from './auth'
import { API } from './env'
import { stream } from './stream'

const authed = ref(false)
const clientId = ref('staff-1-1')
const rows = ref<Booking[]>([])
const msg = ref('')
const ac = new AbortController()

// Seed convention: staff subjects are staff-<branch>-<n>, and the assignment is for that branch.
const branch = computed(() => {
  const t = token()
  const sub: string = t ? JSON.parse(atob(t.split('.')[1].replace(/-/g, '+').replace(/_/g, '/'))).sub : ''
  return Number(sub.split('-')[1])
})
const time = (iso: string) => new Date(iso).toLocaleTimeString([], { timeStyle: 'short' })

async function refetch() {
  try {
    rows.value = await calendar(branch.value)
    msg.value = ''
  } catch (e) {
    msg.value = String(e)
    if (String(e).endsWith(': 401')) out()
  }
}
async function run(b: Booking, what: Parameters<typeof act>[1]) {
  try {
    if (!(await act(b.id, what, b.version))) msg.value = 'Changed by someone else; reloaded.'
  } catch (e) {
    msg.value = String(e)
  }
  await refetch()
}
const out = () => { logout(); authed.value = false; ac.abort() }

onMounted(async () => {
  try {
    authed.value = !!(await finishLogin())
  } catch (e) {
    msg.value = String(e)
  }
  // The stream refetches on connect, on every event (RESYNC included) and after each reconnect.
  if (authed.value) stream(`${API}/staff/branches/${branch.value}/events`, token()!, refetch, ac.signal)
})
onUnmounted(() => ac.abort())
</script>

<template>
  <h1>Branch {{ authed ? branch : '' }} today</h1>
  <p v-if="msg" class="err">{{ msg }}</p>
  <template v-if="!authed">
    <input v-model="clientId" /> <button @click="login(clientId)">Log in</button>
  </template>
  <ul v-else>
    <li v-for="b in rows" :key="b.id">
      {{ time(b.start) }}-{{ time(b.end) }} advisor {{ b.advisorId }} {{ b.status }}
      <template v-if="b.status === 'CONFIRMED'">
        <button @click="run(b, 'cancel')">Cancel</button>
        <button @click="run(b, { status: 'COMPLETED' })">Completed</button>
        <button @click="run(b, { status: 'NO_SHOW' })">No-show</button>
      </template>
    </li>
    <li v-if="!rows.length">No bookings.</li>
  </ul>
</template>
