<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { free } from './api'
import { dayPart, dayWindow } from './calendar'
import { fmtDayKey, fmtTime, isUnauthorised, zone } from './format'

// The free times of one day, morning and afternoon. The parent owns the chosen start.
const props = defineProps<{ branchId: string; typeId: string; day: string; modelValue?: string }>()
const emit = defineEmits<{ 'update:modelValue': [start: string]; expired: [] }>()

const starts = ref<string[]>([])
const loading = ref(false)
const error = ref('')
let seq = 0

const parts = computed(() =>
  (['morning', 'afternoon'] as const)
    .map((p) => ({ part: p, items: [...starts.value].sort().filter((s) => dayPart(s) === p) }))
    .filter((g) => g.items.length),
)

async function load() {
  const mine = ++seq
  const w = dayWindow(props.day)
  loading.value = true
  error.value = ''
  try {
    const r = await free(props.branchId, props.typeId, w.from, w.to)
    if (mine === seq) starts.value = r.starts
  } catch (e) {
    if (mine !== seq) return
    if (isUnauthorised(e)) emit('expired')
    else error.value = `Could not load free times (${String(e)}).`
  } finally {
    if (mine === seq) loading.value = false
  }
}

watch(() => [props.branchId, props.typeId, props.day], load)
const onVisible = () => { if (!document.hidden) load() }
onMounted(() => { load(); document.addEventListener('visibilitychange', onVisible) })
onUnmounted(() => document.removeEventListener('visibilitychange', onVisible))
defineExpose({ refresh: load })
</script>

<template>
  <section aria-live="polite">
    <h3>{{ fmtDayKey(day) }}</h3>
    <p class="muted small">Times in your device's time zone ({{ zone() }}).</p>
    <p v-if="loading" class="muted" role="status"><span class="spin"></span>Looking for free times...</p>
    <div v-else-if="error" class="note err" role="alert">
      {{ error }} <button type="button" class="btn ghost" @click="load">Try again</button>
    </div>
    <p v-else-if="!parts.length" class="empty">No free times that day. Go back and choose another day.</p>
    <div v-for="g in parts" :key="g.part" class="part">
      <h4>{{ g.part === 'morning' ? 'Morning' : 'Afternoon' }}</h4>
      <ul class="slots">
        <li v-for="s in g.items" :key="s">
          <button type="button" class="slot" :aria-pressed="s === modelValue" @click="emit('update:modelValue', s)">{{ fmtTime(s) }}</button>
        </li>
      </ul>
    </div>
  </section>
</template>
