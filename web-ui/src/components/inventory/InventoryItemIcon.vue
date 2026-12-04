<script setup>
import { computed } from 'vue'
import { CircleHelp } from 'lucide-vue-next'
import materialIds from './material-ids.json'

const props = defineProps({ type: String, size: { type: Number, default: 24 } })
// Mojang artwork from https://assets.rendermite.dev/icons/26.3/items/minecraft/<id>.webp
// The atlas stores the indexed materials left to right, 48 per row.
const position = computed(() => {
  const id = (props.type || '').toLowerCase().replace(/^minecraft:/, '')
  const index = materialIds.indexOf(id)
  if (index < 0) return null
  return {
    fontSize: `${props.size}px`,
    backgroundPosition: `${-(index % 48)}em ${-Math.floor(index / 48)}em`
  }
})
</script>

<template>
  <span v-if="position" class="material-icon" :style="position" aria-hidden="true" />
  <CircleHelp v-else class="material-unknown" :size="size" aria-hidden="true" />
</template>

<style scoped>
.material-icon {
  display: inline-block;
  flex: none;
  width: 1em;
  height: 1em;
  background: url('./materials-26.3.webp') no-repeat;
  background-size: 48em auto;
  image-rendering: pixelated;
}
.material-unknown { flex: none; color: var(--lc-text-soft); }
</style>
