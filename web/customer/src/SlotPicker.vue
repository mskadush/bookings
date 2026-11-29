<script setup lang="ts">
import { ref } from 'vue'
import DayPicker from './DayPicker.vue'
import TimePicker from './TimePicker.vue'

// Day and time on one page, for rescheduling: a DayPicker above a TimePicker. The booking flow shows them on separate pages.
defineProps<{ branchId: string; typeId: string; modelValue?: string }>()
const emit = defineEmits<{ 'update:modelValue': [start: string]; expired: [] }>()
const day = ref('')
</script>

<template>
  <div class="stack">
    <DayPicker :branch-id="branchId" :type-id="typeId" :selected="day" @select="day = $event" @expired="emit('expired')" />
    <TimePicker
      v-if="day" :branch-id="branchId" :type-id="typeId" :day="day" :model-value="modelValue"
      @update:model-value="emit('update:modelValue', $event)" @expired="emit('expired')"
    />
    <p v-else class="muted">Choose a day with free times to see the times.</p>
  </div>
</template>
