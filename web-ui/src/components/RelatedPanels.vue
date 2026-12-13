<script setup>
import { computed } from 'vue'
import { useApp } from '../stores/app'
import { t } from '../i18n'

const props = defineProps({ namespaces: { type: Array, required: true } })
const app = useApp()
// Use only panel routes granted to this account, including non-standard IDs.
const panels = computed(() => props.namespaces.flatMap(ns => app.panels.filter(panel => panel.namespace === ns)))
</script>

<template>
  <nav v-if="panels.length" class="connections" :aria-label="t('扩展面板')">
    <RouterLink v-for="p in panels" :key="`${p.namespace}/${p.id}`" :to="{ name: 'panel', params: { ns:p.namespace, id:p.id } }">
      <Icon :name="p.icon" :size="16" />{{ t(p.title) }}<Icon name="chevron-right" :size="13" />
    </RouterLink>
  </nav>
</template>

<style scoped>
.connections { display:flex; flex-wrap:wrap; align-items:center; gap:8px; margin:0 0 18px; }
.connections a { display:inline-flex; align-items:center; gap:7px; min-height:38px; max-width:100%; overflow-wrap:anywhere; padding:7px 12px; color:var(--lc-text); background:var(--lc-surface); border:1px solid var(--lc-line); border-radius:10px; font-size:13px; text-decoration:none; transition:background var(--motion-fast),color var(--motion-fast); }
.connections a:hover { color:var(--lc-accent); background:var(--lc-selected-bg); }
.connections a :first-child { color:var(--lc-accent); }
.connections a :last-child { color:var(--lc-text-soft); transition:transform var(--motion-standard) var(--motion-spring); }
.connections a:hover :last-child { transform:translateX(2px); }
@media(max-width:650px) {
  .connections { overflow:auto; flex-wrap:nowrap; padding:3px; margin-inline:-3px; scrollbar-width:thin; }
  .connections a { flex:none; min-height:42px; }
}
</style>
