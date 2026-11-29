<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { finishLogin, login, logout } from './auth'
import Booking from './Booking.vue'
import MyBookings from './MyBookings.vue'

const authed = ref(false)
const ready = ref(false)
const error = ref('')
const tab = ref<'book' | 'mine'>('book')
// The mock IdP turns client_id into the token subject; keep one per browser.
const clientId = localStorage.getItem('cid') ?? `web-${crypto.randomUUID().slice(0, 8)}`
localStorage.setItem('cid', clientId)

onMounted(async () => {
  try {
    authed.value = !!(await finishLogin())
  } catch (e) {
    error.value = String(e)
  }
  ready.value = true
})
const out = () => { logout(); authed.value = false }
</script>

<template>
  <header class="top">
    <div class="brand"><span class="mark" aria-hidden="true"></span><h1>Book a branch visit</h1></div>
    <span class="spacer"></span>
    <button v-if="authed" type="button" class="btn ghost" @click="out">Log out</button>
  </header>
  <p v-if="error" class="note err" role="alert">{{ error }}</p>
  <p v-if="!ready" class="muted" role="status"><span class="spin"></span>Loading...</p>
  <main v-else-if="authed">
    <nav class="tabs" aria-label="Sections">
      <button type="button" class="tab" :aria-current="tab === 'book' ? 'page' : undefined" @click="tab = 'book'">New booking</button>
      <button type="button" class="tab" :aria-current="tab === 'mine' ? 'page' : undefined" @click="tab = 'mine'">My bookings</button>
    </nav>
    <Booking v-if="tab === 'book'" :client-id="clientId" @expired="out" @go-bookings="tab = 'mine'" />
    <MyBookings v-else :client-id="clientId" @expired="out" @go-book="tab = 'book'" />
  </main>
  <main v-else class="card login">
    <h2>Welcome</h2>
    <p class="muted">Sign in to book, move or cancel an appointment at one of our branches.</p>
    <button type="button" class="btn" @click="login(clientId)">Log in</button>
  </main>
</template>
