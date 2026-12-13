<script setup>
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { t } from '../../i18n'

const props = defineProps({
  modelValue: { type: String, required: true },
  items: { type: Array, required: true },
  label: { type: String, default: '内容分区' },
  id: { type: String, default: '' },
  group: Boolean
})
const emit = defineEmits(['update:modelValue'])
const rail = ref()
let observer
let previousLeft

function placeMarker(animate = false) {
  const nav = rail.value
  const tab = nav?.querySelector('button.active')
  if (!nav) return
  if (!tab?.offsetWidth) {
    previousLeft = undefined
    nav.removeAttribute('data-sweep')
    return
  }
  const left = tab.offsetLeft
  const end = left + tab.offsetWidth
  const width = nav.clientWidth
  const direction = left > previousLeft ? 'forward' : 'back'
  nav.dataset.sweep = animate && previousLeft !== undefined ? direction : 'still'
  nav.style.setProperty('--tab-start', `${left}px`)
  nav.style.setProperty('--tab-end', `${width - end}px`)
  previousLeft = left
  if (left < nav.scrollLeft) nav.scrollLeft = left - 4
  else if (end > nav.scrollLeft + width) nav.scrollLeft = end - width + 4
}

function measureTabs() {
  observer?.disconnect()
  if (!rail.value) return
  observer?.observe(rail.value)
  for (const button of rail.value.querySelectorAll('button')) observer?.observe(button)
  placeMarker()
}
onMounted(() => {
  if (typeof ResizeObserver !== 'undefined') observer = new ResizeObserver(() => placeMarker())
  measureTabs()
})
onBeforeUnmount(() => observer?.disconnect())
watch(() => props.items.map(item => item.id).join('\n'), measureTabs, { flush: 'post' })
watch(() => props.modelValue, () => placeMarker(true), { flush: 'post' })

function move(event, index) {
  const delta = event.key === 'ArrowRight' ? 1 : event.key === 'ArrowLeft' ? -1 : 0
  if (!delta && event.key !== 'Home' && event.key !== 'End') return
  event.preventDefault()
  const next = event.key === 'Home' ? 0 : event.key === 'End' ? props.items.length - 1
    : (index + delta + props.items.length) % props.items.length
  emit('update:modelValue', props.items[next].id)
  nextTick(() => rail.value?.querySelectorAll('button')[next]?.focus({ preventScroll: true }))
}
</script>

<template>
  <nav ref="rail" class="workspace-tabs" :role="group ? 'group' : 'tablist'" :aria-label="t(label)">
    <i class="tab-marker" aria-hidden="true" />
    <button v-for="(item, index) in items" :id="id ? `${id}-tab-${item.id}` : undefined" :key="item.id"
      type="button" :role="group ? undefined : 'tab'" :aria-selected="group ? undefined : modelValue === item.id"
      :aria-pressed="group ? modelValue === item.id : undefined" :aria-controls="item.panelId || undefined"
      :aria-description="item.dirty ? t('尚未保存') : undefined"
      :tabindex="modelValue === item.id ? 0 : -1" :class="{ active: modelValue === item.id }"
      @click="emit('update:modelValue', item.id)" @keydown="move($event, index)">
      <Icon v-if="item.icon" :name="item.icon" :size="15" />
      <span>{{ t(item.label) }}</span>
      <span v-if="item.count != null" class="tab-count">{{ item.count }}</span>
      <span v-if="item.dirty" class="tab-dirty" aria-hidden="true" :title="t('尚未保存')" />
    </button>
  </nav>
</template>

<style scoped>
.workspace-tabs { position:relative; isolation:isolate; }
.workspace-tabs > button { position:relative; }
.workspace-tabs[data-sweep] > button.active { background:transparent; box-shadow:none; }
.tab-marker {
  display:none; pointer-events:none; position:absolute; top:4px; bottom:4px;
  left:var(--tab-start); right:var(--tab-end); border-radius:var(--lc-radius-control);
  background:var(--lc-selected-bg); box-shadow:var(--lc-selection-shadow);
}
[data-sweep] .tab-marker { display:block; }
.tab-count { color: var(--lc-text-soft); font-size: 11px; font-variant-numeric: tabular-nums; font-weight: 400; }
.tab-dirty { flex: 0 0 5px; height: 5px; border-radius: 50%; background: var(--el-color-warning); }
@media (prefers-reduced-motion: no-preference) {
  /* The leading edge reaches the next tab before the trailing edge catches up. */
  .tab-marker { --lead:var(--motion-fast) cubic-bezier(.22,.72,.26,1); --tail:260ms var(--motion-spring-soft) 40ms; }
  [data-sweep="forward"] .tab-marker { transition:right var(--lead), left var(--tail); }
  [data-sweep="back"] .tab-marker { transition:left var(--lead), right var(--tail); }
  .tab-dirty { animation:lc-selection-in var(--motion-standard) var(--motion-spring); }
}
</style>
