<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { free } from './api'
import { countByDay, dateKey, dayPart, monthWindow } from './calendar'
import Calendar from './Calendar.vue'
import { fmtDayKey, fmtTime, isUnauthorised, zone } from './format'

// A month calendar of the days that have free times, and the times of the chosen day, morning and afternoon.
const props = defineProps<{ branchId: string; typeId: string; modelValue?: string }>()
const emit = defineEmits<{ 'update:modelValue': [start: string]; expired: [] }>()

const now = () => new Date()
const thisMonth = () => new Date(now().getFullYear(), now().getMonth(), 1)
const month = ref(thisMonth())
const starts = ref<string[]>([])
const loading = ref(false)
const error = ref('')
const day = ref('')
let seq = 0

const today = computed(() => dateKey(now()))
const counts = computed(() => countByDay(starts.value))
const canPrev = computed(() => month.value > thisMonth())
const dayStarts = computed(() => starts.value.filter((s) => dateKey(new Date(s)) === day.value).sort())
const parts = computed(() =>
  (['morning', 'afternoon'] as const)
    .map((p) => ({ part: p, items: dayStarts.value.filter((s) => dayPart(s) === p) }))
    .filter((g) => g.items.length),
)
const freeDays = computed(() => Object.keys(counts.value).length)

async function load() {
  const mine = ++seq
  const w = monthWindow(month.value.getFullYear(), month.value.getMonth(), now())
  if (!w) { starts.value = []; return }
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

function go(m: Date) {
  month.value = new Date(m.getFullYear(), m.getMonth(), 1)
  if (day.value && !day.value.startsWith(`${m.getFullYear()}-${String(m.getMonth() + 1).padStart(2, '0')}`)) day.value = ''
}
watch(month, load)
watch(() => [props.branchId, props.typeId], () => { day.value = ''; load() })
// another customer may take a time while this tab is in the background
const onVisible = () => { if (!document.hidden) load() }
onMounted(() => { load(); document.addEventListener('visibilitychange', onVisible) })
onUnmounted(() => document.removeEventListener('visibilitychange', onVisible))
defineExpose({ refresh: load })
</script>

<template>
  <div class="stack">
    <Calendar
      :month="month" :today="today" :selected="day" :counts="counts" :busy="loading"
      disable-past :can-prev="canPrev" @select="day = $event" @navigate="go"
    />
    <p class="legend" aria-hidden="true">
      <span><i style="background: var(--moss-soft); border: 1px solid var(--moss)"></i>free times</span>
      <span><i style="border: 2px solid var(--edge)"></i>today</span>
      <span><i style="background: var(--clay)"></i>chosen</span>
    </p>
    <p v-if="loading" class="muted" role="status"><span class="spin"></span>Looking for free times...</p>
    <div v-else-if="error" class="note err" role="alert">
      {{ error }} <button type="button" class="btn ghost" @click="load">Try again</button>
    </div>
    <p v-else-if="!freeDays" class="empty">No free times this month. Try the next month.</p>

    <section v-if="day && !loading && !error" aria-live="polite">
      <h3>{{ fmtDayKey(day) }}</h3>
      <p class="muted small">Times in your device's time zone ({{ zone() }}).</p>
      <div v-for="g in parts" :key="g.part" class="part">
        <h4>{{ g.part === 'morning' ? 'Morning' : 'Afternoon' }}</h4>
        <ul class="slots">
          <li v-for="s in g.items" :key="s">
            <button type="button" class="slot" :aria-pressed="s === modelValue" @click="emit('update:modelValue', s)">
              {{ fmtTime(s) }}
            </button>
          </li>
        </ul>
      </div>
    </section>
    <p v-else-if="!loading && !error && freeDays" class="muted">Choose a day with free times to see the times.</p>
  </div>
</template>
