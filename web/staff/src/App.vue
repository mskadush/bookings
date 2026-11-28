<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { act, calendar, me, type Assignment, type Booking } from './api'
import { finishLogin, login, logout, token } from './auth'
import { API } from './env'
import Schedule from './Schedule.vue'
import { stream } from './stream'

const authed = ref(false)
const clientId = ref('staff-1-1')
const rows = ref<Booking[]>([])
const msg = ref('')
const ac = new AbortController()
const branches = ref<Assignment[]>([])
const branch = ref('')
const permissionSet = ref('')

const time = (iso: string) => new Date(iso).toLocaleTimeString([], { timeStyle: 'short' })

async function refetch() {
  try {
    const from = new Date()
    from.setHours(0, 0, 0, 0)
    const to = new Date(from)
    to.setDate(to.getDate() + 1)
    rows.value = await calendar(branch.value, from, to)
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
async function start(a: Assignment) {
  const id = a.branchId
  branch.value = id
  permissionSet.value = a.permissionSet
  await refetch()
  // The stream refetches on connect, on every event (RESYNC included) and after each reconnect.
  stream(`${API}/staff/branches/${id}/events`, token()!, refetch, ac.signal)
}
const out = () => { logout(); authed.value = false; ac.abort() }

onMounted(async () => {
  try {
    authed.value = !!(await finishLogin())
  } catch (e) {
    msg.value = String(e)
  }
  if (!authed.value) return
  try {
    branches.value = await me()
    if (branches.value.length === 1) await start(branches.value[0])
  } catch (e) {
    msg.value = String(e)
  }
})
onUnmounted(() => ac.abort())
</script>

<template>
  <h1>Branch {{ branch || '' }} today</h1>
  <p v-if="msg" class="err">{{ msg }}</p>
  <template v-if="!authed">
    <input v-model="clientId" /> <button @click="login(clientId)">Log in</button>
  </template>
  <p v-else-if="!branches.length">No branch assigned.</p>
  <template v-else-if="!branch">
    <button v-for="a in branches" :key="a.branchId" @click="start(a)">Branch {{ a.branchId }} ({{ a.permissionSet }})</button>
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
  <Schedule v-if="authed && branch && permissionSet === 'manager'" :branch="branch" @changed="refetch" />
</template>
