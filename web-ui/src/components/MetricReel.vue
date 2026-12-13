<script setup>
import { computed, ref, watch } from 'vue'

// DawnUI 04·34: only changed digit positions travel. Units and punctuation stay put.
const props = defineProps({ value: { type: [Number, String], required: true } })
const text = computed(() => String(props.value))
const down = ref(false)
watch(text, (next, last) => {
  down.value = parseFloat(next) < parseFloat(last)
})
</script>

<template>
  <span class="metric-reel" :class="{ down }" :aria-label="text">
    <span v-for="(glyph, index) in text" :key="text.length - index" aria-hidden="true" class="glyph">
      <Transition v-if="/[0-9]/.test(glyph)" name="roll">
        <span :key="glyph">{{ glyph }}</span>
      </Transition>
      <template v-else>{{ glyph }}</template>
    </span>
  </span>
</template>

<style scoped>
.metric-reel { display:inline-flex; white-space:pre; vertical-align:baseline; font-variant-numeric:tabular-nums; --rise:92%; }
.down { --rise:-92%; }
.glyph { display:inline-grid; overflow:hidden; }
.glyph > span { grid-area:1/1; }
@media (prefers-reduced-motion:no-preference) {
  .roll-enter-active { transition:transform 245ms cubic-bezier(.18,.78,.2,1.14), opacity 155ms; }
  .roll-leave-active { transition:transform 195ms ease-out, opacity 155ms; }
  .roll-enter-from { transform:translateY(var(--rise)); opacity:0; }
  .roll-leave-to { transform:translateY(calc(-1 * var(--rise))); opacity:0; }
}
</style>
