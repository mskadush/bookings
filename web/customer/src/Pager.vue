<script setup lang="ts">
import { computed } from 'vue'
import { pageCount } from './paging'

// Prev/Next and "Page x of y" for a list that is cut into pages. Draws nothing when everything fits on one page.
const props = defineProps<{ total: number; page: number; size: number }>()
const emit = defineEmits<{ 'update:page': [page: number] }>()
const pages = computed(() => pageCount(props.total, props.size))
</script>

<template>
  <nav v-if="pages > 1" class="pager" aria-label="Pages">
    <button type="button" class="btn ghost" :disabled="page <= 1" @click="emit('update:page', page - 1)">Previous</button>
    <span class="muted small" aria-live="polite">Page {{ page }} of {{ pages }}</span>
    <button type="button" class="btn ghost" :disabled="page >= pages" @click="emit('update:page', page + 1)">Next</button>
  </nav>
</template>
