<script setup>
import { computed } from 'vue'
import { CircleHelp } from 'lucide-vue-next'
import materialIds from './material-ids.json'
import additionalIds from './additional-items.json'

const props = defineProps({ type: String, size: { type: Number, default: 24 } })
// Mojang artwork from https://assets.rendermite.dev/icons/26.3/items/minecraft/<id>.webp
// The atlas stores the indexed materials left to right, 48 per row.
const position = computed(() => {
  const id = (props.type || '').toLowerCase().replace(/^minecraft:/, '')
  // The 26.4 additions use a separate, original UI sprite sheet.
  const extra = additionalIds.indexOf(id)
  const index = extra < 0 ? materialIds.indexOf(id) : extra
  if (index < 0) return null
  return {
    '--item-atlas': extra < 0 ? 'var(--base-items)' : 'var(--new-items)',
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
  --base-items: url('./materials-26.3.webp');
  --new-items: url('./materials-26.4.png');
  background: var(--item-atlas) no-repeat;
  background-size: 48em auto;
  image-rendering: pixelated;
}
.material-unknown { flex: none; color: var(--lc-text-soft); }
</style>
