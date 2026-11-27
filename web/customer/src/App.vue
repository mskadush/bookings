<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { finishLogin, login, logout } from './auth'
import Booking from './Booking.vue'

const authed = ref(false)
const error = ref('')
// The mock IdP turns client_id into the token subject; keep one per browser.
const clientId = localStorage.getItem('cid') ?? `web-${crypto.randomUUID().slice(0, 8)}`
localStorage.setItem('cid', clientId)

onMounted(async () => {
  try {
    authed.value = !!(await finishLogin())
  } catch (e) {
    error.value = String(e)
  }
})
const out = () => { logout(); authed.value = false }
</script>

<template>
  <h1>Book an appointment</h1>
  <p v-if="error" class="err">{{ error }}</p>
  <Booking v-if="authed" @expired="out" />
  <button v-else @click="login(clientId)">Log in</button>
</template>
