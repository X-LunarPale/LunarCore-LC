<script setup>
import { computed, onMounted, ref } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowRightLeft, Check, Copy, Package, Plus, RotateCcw, Save, Trash2, X } from 'lucide-vue-next'
import { api } from '../../api'
import { t } from '../../i18n'
import { requireSuccess } from '../../utils/panel'
import InventoryItemIcon from '../inventory/InventoryItemIcon.vue'
import { materialName } from '../inventory/inventory'

const path = '/api/ext/essentials/menu'
const layout = ref(null)
const saved = ref('')
const materials = ref([])
const selected = ref(0)
const busy = ref(false)
const error = ref('')
const operation = ref('')
const dragging = ref(null)
const dirty = computed(() => layout.value && JSON.stringify(layout.value) !== saved.value)
const slots = computed(() => {
  const result = Array(layout.value.rows * 9).fill(null)
  for (const item of layout.value.items) result[item.slot] = item
  return result
})
const item = computed(() => slots.value[selected.value])
const options = computed(() => materials.value.map(value => ({ value, label: materialName(value) })))
const minimum = computed(() => Math.max(1, ...layout.value.items.map(i => Math.floor(i.slot / 9) + 1)))
const valid = computed(() => layout.value.title.trim() && layout.value.items.every(i => i.name.trim() && i.material))
const first = menu => menu.items[0]?.slot ?? 0
const label = slot => t('格子 {number}', { number: slot + 1 })
const plain = name => name.replace(/&(?:#[0-9a-f]{6}|[0-9a-fklmnor])|<[^>]+>/gi, '')

function accept(menu) {
  layout.value = menu
  saved.value = JSON.stringify(menu)
  operation.value = ''
}
async function load() {
  busy.value = true
  error.value = ''
  try {
    const result = requireSuccess(await api.get(path))
    materials.value = result.materials
    accept(result.layout)
    selected.value = first(result.layout)
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}
async function save() {
  if (busy.value || !dirty.value || !valid.value) return
  busy.value = true
  error.value = ''
  try {
    accept(requireSuccess(await api.post(path, layout.value)))
    ElMessage.success(t('菜单已保存'))
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}
function reset() {
  accept(JSON.parse(saved.value))
  selected.value = first(layout.value)
  error.value = ''
}
function resize(rows) {
  if (!rows || rows < minimum.value || rows > 6) return
  layout.value.rows = rows
  selected.value = Math.min(selected.value, rows * 9 - 1)
  operation.value = ''
}
function add() {
  layout.value.items.push({ slot: selected.value, material: 'CHEST', name: t('新按钮'), lore: '', command: '' })
}
function clear() {
  layout.value.items = layout.value.items.filter(i => i.slot !== selected.value)
  operation.value = ''
}
function select(slot, from = selected.value, mode = operation.value) {
  if (busy.value) return
  const source = slots.value[from]
  const target = slots.value[slot]
  if (source && slot !== from) {
    if (mode === 'copy') {
      if (target) return
      layout.value.items.push({ ...source, slot })
    } else if (mode === 'move') {
      if (target) target.slot = from
      source.slot = slot
    }
  }
  selected.value = slot
  operation.value = ''
}
function drop(slot) {
  if (dragging.value !== null) select(slot, dragging.value, 'move')
  dragging.value = null
}
function leave() {
  if (busy.value && dirty.value) return false
  if (!dirty.value) return true
  return ElMessageBox.confirm(t('放弃尚未保存的菜单修改？'), t('未保存的修改'), {
    confirmButtonText: t('放弃修改'), cancelButtonText: t('继续编辑'), type: 'warning'
  }).then(() => true).catch(() => false)
}
onBeforeRouteLeave(leave)
onBeforeRouteUpdate(leave)
onMounted(load)
</script>

<template>
  <section class="menu-workspace" v-loading="busy" @keydown.esc="operation = ''">
    <header class="page-header">
      <h1 class="page-title"><Package :size="20" />{{ t('服务器菜单') }}</h1>
      <div class="actions">
        <el-button :disabled="!dirty || busy" :title="t('撤销修改')" :aria-label="t('撤销修改')" @click="reset"><RotateCcw :size="16" /></el-button>
        <el-button type="primary" :disabled="!dirty || busy || !valid" @click="save"><Save :size="16" />{{ t('保存菜单') }}</el-button>
      </div>
    </header>
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon>
      <el-button v-if="!layout" link @click="load">{{ t('重试') }}</el-button>
    </el-alert>
    <div v-if="layout" class="editor">
      <section class="layout">
        <div class="options">
          <label>{{ t('菜单标题') }}<el-input v-model="layout.title" maxlength="64" /></label>
          <label>{{ t('行数') }}<el-input-number :model-value="layout.rows" :min="minimum" :max="6" :precision="0" @change="resize" /></label>
        </div>
        <div class="heading">
          <strong>{{ plain(layout.title) }}</strong>
          <span>{{ layout.items.length }} / {{ layout.rows * 9 }}</span>
        </div>
        <div class="chest" role="group" :aria-label="t('服务器菜单')">
          <button v-for="(entry, i) in slots" :key="i" type="button"
            :draggable="!!entry" :class="{ current: selected === i, filled: entry, moving: dragging === i }"
            :aria-pressed="selected === i" :disabled="operation === 'copy' && !!entry && selected !== i"
            :aria-label="label(i) + (entry ? ' · ' + plain(entry.name) : '')"
            :title="entry ? plain(entry.name) + (entry.command ? ' · /' + entry.command.replace(/^\//, '') : '') : label(i)"
            @click="select(i)" @dragstart="dragging = i" @dragend="dragging = null" @dragover.prevent @drop.prevent="drop(i)">
            <InventoryItemIcon v-if="entry" :type="entry.material" :size="28" />
            <Plus v-else-if="selected === i" :size="17" />
          </button>
        </div>
        <div v-if="operation" class="pick" role="status">
          {{ operation === 'copy' ? t('复制到空格') : t('移动或交换位置') }}
          <el-button text :aria-label="t('取消')" :title="t('取消')" @click="operation = ''"><X :size="16" /></el-button>
        </div>
        <div v-else-if="item" class="summary">
          <InventoryItemIcon :type="item.material" :size="32" />
          <div><strong>{{ plain(item.name) }}</strong><p v-if="item.lore">{{ plain(item.lore) }}</p></div>
        </div>
      </section>
      <section class="inspector">
        <div class="heading">
          <strong>{{ label(selected) }}</strong>
          <div v-if="item" class="actions">
            <el-button text :title="t('移动或交换位置')" :aria-label="t('移动或交换位置')" @click="operation = 'move'"><ArrowRightLeft :size="16" /></el-button>
            <el-button text :disabled="layout.items.length === slots.length" :title="t('复制到空格')" :aria-label="t('复制到空格')" @click="operation = 'copy'"><Copy :size="16" /></el-button>
            <el-button text type="danger" :title="t('清空格子')" :aria-label="t('清空格子')" @click="clear"><Trash2 :size="16" /></el-button>
          </div>
        </div>
        <div v-if="item" class="fields">
          <label>{{ t('物品图标') }}
            <el-select-v2 v-model="item.material" filterable :options="options" :aria-label="t('物品图标')" :height="240">
              <template #default="{ item: option }">
                <span class="option"><InventoryItemIcon :type="option.value" :size="20" />{{ option.label }}<Check v-if="option.value === item.material" :size="14" /></span>
              </template>
            </el-select-v2>
          </label>
          <label>{{ t('显示名称') }}<el-input v-model="item.name" maxlength="80" /></label>
          <label>{{ t('物品描述') }}<el-input v-model="item.lore" type="textarea" :rows="3" maxlength="512" /></label>
          <label>{{ t('玩家命令') }}<el-input v-model="item.command" maxlength="256" :placeholder="t('留空仅展示')"><template #prepend>/</template></el-input></label>
        </div>
        <el-button v-else class="add" @click="add"><Plus :size="16" />{{ t('添加按钮') }}</el-button>
      </section>
    </div>
  </section>
</template>

<style scoped>
.menu-workspace { min-height:240px; color:var(--lc-text); }
.page-header,.heading,.actions,.summary,.option,.pick { display:flex; align-items:center; gap:10px; }
.page-header,.heading,.pick { justify-content:space-between; }
.page-header { flex-wrap:wrap; }
.actions { gap:4px; }
.actions .el-button { margin:0; padding:0 10px; }
.el-button :deep(span) { gap:6px; }
.editor { display:grid; grid-template-columns:minmax(0, 1.6fr) minmax(280px, 1fr); margin-top:20px; border-block:1px solid var(--lc-line); }
.layout,.inspector { min-width:0; padding:22px 0; }
.layout { padding-right:26px; }
.inspector { border-left:1px solid var(--lc-line); padding-left:26px; }
.options { display:grid; grid-template-columns:minmax(0,1fr) 120px; gap:14px; margin-bottom:24px; }
.el-input-number { width:100%; }
label,.fields { display:grid; min-width:0; gap:8px; font-size:13px; color:var(--lc-text-soft); }
.fields { gap:16px; }
.heading { min-height:32px; margin-bottom:12px; font-size:14px; }
.heading span { color:var(--lc-text-soft); font-size:12px; white-space:nowrap; font-variant-numeric:tabular-nums; }
strong { overflow-wrap:anywhere; }
.chest { display:grid; grid-template-columns:repeat(9,minmax(0,1fr)); gap:4px; padding:8px; background:var(--lc-line); border-radius:6px; }
.chest button { display:grid; place-items:center; width:100%; aspect-ratio:1; min-width:0; padding:0; background:var(--lc-surface); border:1px solid transparent; border-radius:4px; color:var(--lc-text-soft); cursor:pointer; }
.chest button.filled { cursor:grab; }
.chest button:disabled,.chest button.moving { opacity:.48; }
.chest button:hover,.chest button:focus-visible { outline:1px solid var(--el-color-primary); }
.chest button.current { box-shadow:inset 0 0 0 2px var(--el-color-primary); background:var(--el-color-primary-light-9); color:var(--el-color-primary); }
.summary,.pick { margin-top:18px; font-size:14px; min-height:36px; }
.summary p { white-space:pre-line; overflow-wrap:anywhere; color:var(--lc-text-soft); margin:4px 0 0; font-size:13px; }
.summary div { min-width:0; }
.add { width:100%; }
@media (max-width:1020px) {
  .editor { grid-template-columns:minmax(0,1fr); }
  .layout,.inspector { padding:16px 0; }
  .inspector { border-left:0; border-top:1px solid var(--lc-line); }
  .actions .el-button { height:38px; }
}
@media (max-width:540px) {
  .chest { gap:2px; padding:4px; }
  .chest :deep(.material-icon) { transform:scale(.75); }
  .options { grid-template-columns:minmax(0,1fr) 108px; gap:10px; margin-bottom:12px; }
}
</style>
