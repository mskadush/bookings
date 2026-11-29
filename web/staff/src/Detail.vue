<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import type { Booking } from './api'
import { fmtStamp, minutes, short, statusText, zone } from './format'

const props = defineProps<{ booking: Booking; advisor?: string; busy: boolean; now: number }>()
const emit = defineEmits<{ close: []; cancel: []; finish: [status: 'COMPLETED' | 'NO_SHOW'] }>()

const sure = ref(false)
const confirmed = computed(() => props.booking.status === 'CONFIRMED')
const ended = computed(() => Date.parse(props.booking.end) <= props.now)
watch(() => props.booking.id, () => { sure.value = false })
const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') emit('close') }
onMounted(() => document.addEventListener('keydown', onKey))
onUnmounted(() => document.removeEventListener('keydown', onKey))
</script>

<template>
  <aside class="detail" role="dialog" aria-label="Booking details">
    <header class="d-head">
      <h2>Booking</h2>
      <span class="status" :class="booking.status">{{ statusText(booking.status) }}</span>
      <span class="spacer"></span>
      <button type="button" class="x" aria-label="Close details" @click="emit('close')">&times;</button>
    </header>
    <dl class="facts">
      <dt>Starts</dt><dd>{{ fmtStamp(booking.start) }}</dd>
      <dt>Ends</dt><dd>{{ fmtStamp(booking.end) }} <span class="muted">({{ minutes(booking.start, booking.end) }} min)</span></dd>
      <dt>Zone</dt><dd>{{ zone() }}</dd>
      <dt>Advisor</dt><dd>{{ advisor !== undefined ? advisor : 'name not available' }} <span class="mono muted">{{ short(booking.advisorId) }}</span></dd>
      <dt>Type</dt><dd class="mono">{{ short(booking.typeId) }}</dd>
      <dt>Reference</dt><dd class="mono">{{ booking.id }}</dd>
      <dt>Version</dt><dd class="mono">{{ booking.version }}</dd>
    </dl>
    <template v-if="confirmed">
      <div v-if="sure" class="confirm" role="group" aria-label="Confirm cancellation">
        <p>Cancel this booking? The customer is told by email.</p>
        <div class="row">
          <button type="button" class="btn stamp" :disabled="busy" @click="emit('cancel'); sure = false">Cancel booking</button>
          <button type="button" class="btn" :disabled="busy" @click="sure = false">Keep</button>
        </div>
      </div>
      <div v-else class="row">
        <button type="button" class="btn" :disabled="busy || !ended" :title="ended ? '' : 'Available once the booking has ended'" @click="emit('finish', 'COMPLETED')">Mark completed</button>
        <button type="button" class="btn" :disabled="busy || !ended" :title="ended ? '' : 'Available once the booking has ended'" @click="emit('finish', 'NO_SHOW')">Mark no-show</button>
        <button type="button" class="btn stamp" :disabled="busy" @click="sure = true">Cancel...</button>
      </div>
      <p v-if="!ended && !sure" class="muted small">Completed and no-show open when the booking has ended.</p>
    </template>
    <p v-else class="muted small">This booking is closed; nothing more can be done to it.</p>
  </aside>
</template>
