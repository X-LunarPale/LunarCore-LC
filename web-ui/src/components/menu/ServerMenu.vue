<script setup>
import { computed, onMounted, ref, watch } from 'vue'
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
const activeSubmenu = ref('')
const busy = ref(false)
const error = ref('')
const operation = ref('')
const dragging = ref(null)
const dirty = computed(() => layout.value && JSON.stringify(layout.value) !== saved.value)
const page = computed(() => activeSubmenu.value
  ? layout.value.submenus.find(entry => entry.id === activeSubmenu.value) || layout.value
  : layout.value)
const slots = computed(() => {
  if (!page.value) return []
  const result = Array(page.value.rows * 9).fill(null)
  for (const entry of page.value.items) result[entry.slot] = entry
  if (activeSubmenu.value) result[result.length - 1] = { __back: true }
  return result
})
const isBackSlot = computed(() => !!slots.value[selected.value]?.__back)
const item = computed(() => isBackSlot.value ? null : slots.value[selected.value])
const options = computed(() => materials.value.map(value => ({ value, label: materialName(value) })))
const minimum = computed(() => Math.max(1, ...page.value.items.map(i =>
  Math.ceil((i.slot + (activeSubmenu.value ? 2 : 1)) / 9))))
const actionMode = ref('display')
watch(item, entry => {
  actionMode.value = entry?.submenu ? 'submenu' : entry?.command ? 'command' : 'display'
})
function setAction(value) {
  if (!item.value) return
  actionMode.value = value
  item.value.submenu = value === 'submenu' ? (layout.value.submenus[0]?.id || '') : ''
  if (value !== 'command') item.value.command = ''
}
const valid = computed(() => layout.value.title.trim() && layout.value.submenus.length <= 12
  && layout.value.submenus.every(menu => menu.id && menu.title.trim()
    && menu.items.every(entry => entry.name.trim() && entry.material && !entry.submenu))
  && layout.value.items.every(entry => entry.name.trim() && entry.material
    && (!entry.submenu || !entry.command)))
const first = menu => menu.items[0]?.slot ?? 0
const label = slot => t('格子 {number}', { number: slot + 1 })
const plain = name => (name || '').replace(/&(?:#[0-9a-f]{6}|[0-9a-fklmnor])|<[^>]+>/gi, '')

function switchPage(id = '', slot) {
  activeSubmenu.value = id
  selected.value = slot ?? first(page.value)
  operation.value = ''
  dragging.value = null
}
function accept(menu, keepSelection = false) {
  layout.value = menu
  saved.value = JSON.stringify(menu)
  if (keepSelection && (!activeSubmenu.value || menu.submenus.some(m => m.id === activeSubmenu.value))) {
    switchPage(activeSubmenu.value, Math.min(selected.value, page.value.rows * 9 - 1))
  } else switchPage()
}
async function load() {
  busy.value = true
  error.value = ''
  try {
    const result = requireSuccess(await api.get(path))
    materials.value = result.materials
    accept(result.layout)
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}
async function save() {
  if (busy.value || !dirty.value || !valid.value) return
  busy.value = true
  error.value = ''
  try {
    accept(requireSuccess(await api.post(path, layout.value)), true)
    ElMessage.success(t('菜单已保存'))
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}
function reset() {
  accept(JSON.parse(saved.value))
  error.value = ''
}
function resize(rows) {
  if (!rows || rows < minimum.value || rows > 6) return
  page.value.rows = rows
  selected.value = Math.min(selected.value, rows * 9 - 1)
  operation.value = ''
}
function add() {
  if (isBackSlot.value) return
  page.value.items.push({ slot: selected.value, material: 'CHEST', name: t('新按钮'), lore: '', command: '', submenu: '' })
}
function clear() {
  if (isBackSlot.value) return
  page.value.items = page.value.items.filter(i => i.slot !== selected.value)
  operation.value = ''
}
function select(slot, from = selected.value, mode = operation.value) {
  if (busy.value) return
  if (slots.value[slot]?.__back) { selected.value = slot; operation.value = ''; return }
  const source = slots.value[from]
  const target = slots.value[slot]
  if (source && slot !== from) {
    if (mode === 'copy') {
      if (target) return
      page.value.items.push({ ...source, slot })
    } else if (mode === 'move') {
      if (target) target.slot = from
      source.slot = slot
    }
  }
  selected.value = slot
  operation.value = ''
}
function drop(slot) {
  if (slots.value[slot]?.__back) { dragging.value = null; return }
  if (dragging.value !== null) select(slot, dragging.value, 'move')
  dragging.value = null
}
function addSubmenu() {
  if (layout.value.submenus.length >= 12) return
  const id = `submenu_${Date.now().toString(36)}`
  layout.value.submenus.push({ id, title: t('新建二级菜单'), rows: 3, items: [] })
  switchPage(id)
}
async function removeSubmenu() {
  if (!activeSubmenu.value) return
  try {
    await ElMessageBox.confirm(t('删除此二级菜单并移除所有入口？'), t('删除二级菜单'), { type: 'warning' })
    const removed = activeSubmenu.value
    layout.value.submenus = layout.value.submenus.filter(entry => entry.id !== removed)
    for (const entry of layout.value.items) if (entry.submenu === removed) entry.submenu = ''
    switchPage()
  } catch {}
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
        <nav class="page-tabs" :aria-label="t('菜单页面')">
          <button type="button" :class="{ active: !activeSubmenu }" @click="switchPage()">
            {{ t('主菜单') }}
          </button>
          <button v-for="menu in layout.submenus" :key="menu.id" type="button"
            :class="{ active: activeSubmenu === menu.id }" @click="switchPage(menu.id)">
            {{ plain(menu.title) }}
          </button>
          <el-button :disabled="layout.submenus.length >= 12" :title="t('添加二级菜单')" :aria-label="t('添加二级菜单')" @click="addSubmenu">
            <Plus :size="16" />
          </el-button>
        </nav>
        <div class="options">
          <label>{{ t('菜单标题') }}<el-input v-model="page.title" maxlength="64" /></label>
          <label>{{ t('行数') }}<el-input-number :model-value="page.rows" :min="minimum" :max="6" :precision="0" @change="resize" /></label>
        </div>
        <div class="heading">
          <strong>{{ plain(page.title) }}</strong>
          <span>{{ page.items.length }} / {{ page.rows * 9 - (activeSubmenu ? 1 : 0) }}</span>
        </div>
        <div class="chest" role="group" :aria-label="t('服务器菜单')">
          <button v-for="(entry, i) in slots" :key="i" type="button"
            :draggable="!!entry && !entry.__back" :class="{ current: selected === i, filled: entry && !entry.__back, moving: dragging === i }"
            :aria-pressed="selected === i" :disabled="!!operation && entry?.__back || operation === 'copy' && !!entry && selected !== i"
            :aria-label="entry?.__back ? t('返回主菜单') : label(i) + (entry ? ' · ' + plain(entry.name) : '')"
            :title="entry?.__back ? plain(layout.backButton.name) : entry ? plain(entry.name) + (entry.command ? ' · /' + entry.command.replace(/^\//, '') : entry.submenu ? ' · ' + t('打开二级菜单') : '') : label(i)"
            @click="select(i)" @dragstart="dragging = i" @dragend="dragging = null" @dragover.prevent @drop.prevent="drop(i)">
            <InventoryItemIcon v-if="entry?.__back" :type="layout.backButton.material" :size="28" />
            <InventoryItemIcon v-else-if="entry" :type="entry.material" :size="28" />
            <InventoryItemIcon v-else-if="layout.placeholder.enabled" :type="layout.placeholder.material" :size="28" />
            <Plus v-else-if="selected === i" :size="17" />
          </button>
        </div>
        <div v-if="operation" class="pick" role="status">
          {{ operation === 'copy' ? t('复制到空格') : t('移动或交换位置') }}
          <el-button text :aria-label="t('取消')" :title="t('取消')" @click="operation = ''"><X :size="16" /></el-button>
        </div>
      </section>
      <section class="inspector">
        <div class="heading">
          <strong>{{ isBackSlot ? t('返回主菜单按钮') : label(selected) }}</strong>
          <div v-if="item" class="actions">
            <el-button text :title="t('移动或交换位置')" :aria-label="t('移动或交换位置')" @click="operation = 'move'"><ArrowRightLeft :size="16" /></el-button>
            <el-button text :disabled="page.items.length >= slots.length - (activeSubmenu ? 1 : 0)" :title="t('复制到空格')" :aria-label="t('复制到空格')" @click="operation = 'copy'"><Copy :size="16" /></el-button>
            <el-button text type="danger" :title="t('清空格子')" :aria-label="t('清空格子')" @click="clear"><Trash2 :size="16" /></el-button>
          </div>
        </div>
        <div v-if="isBackSlot" class="fields">
          <label>{{ t('物品图标') }}
            <el-select-v2 v-model="layout.backButton.material" filterable :options="options" :aria-label="t('物品图标')" :height="240">
              <template #default="{ item: option }"><span class="option"><InventoryItemIcon :type="option.value" :size="20" />{{ option.label }}</span></template>
            </el-select-v2>
          </label>
          <label>{{ t('显示名称') }}<el-input v-model="layout.backButton.name" maxlength="80" /></label>
          <label>{{ t('物品描述') }}<el-input v-model="layout.backButton.lore" type="textarea" :rows="2" maxlength="512" /></label>
        </div>
        <div v-else-if="item" class="fields">
          <label>{{ t('物品图标') }}
            <el-select-v2 v-model="item.material" filterable :options="options" :aria-label="t('物品图标')" :height="240">
              <template #default="{ item: option }">
                <span class="option"><InventoryItemIcon :type="option.value" :size="20" />{{ option.label }}<Check v-if="option.value === item.material" :size="14" /></span>
              </template>
            </el-select-v2>
          </label>
          <label>{{ t('显示名称') }}<el-input v-model="item.name" maxlength="80" /></label>
          <label>{{ t('物品描述') }}<el-input v-model="item.lore" type="textarea" :rows="3" maxlength="512" /></label>
          <label>{{ t('点击行为') }}
            <el-select :model-value="actionMode" @change="setAction">
              <el-option :label="t('执行玩家命令')" value="command" />
              <el-option v-if="!activeSubmenu" :label="t('打开二级菜单')" value="submenu" :disabled="!layout.submenus.length" />
              <el-option :label="t('仅展示')" value="display" />
            </el-select>
          </label>
          <label v-if="actionMode === 'submenu'">{{ t('目标二级菜单') }}
            <el-select v-model="item.submenu">
              <el-option v-for="menu in layout.submenus" :key="menu.id" :label="menu.title" :value="menu.id" />
            </el-select>
          </label>
          <label v-if="actionMode === 'command'">{{ t('玩家命令') }}<el-input v-model="item.command" maxlength="256" :placeholder="t('留空仅展示')"><template #prepend>/</template></el-input></label>
        </div>
        <el-button v-else class="add" @click="add"><Plus :size="16" />{{ t('添加按钮') }}</el-button>
        <div v-if="activeSubmenu" class="page-delete">
          <el-button type="danger" plain @click="removeSubmenu"><Trash2 :size="15" />{{ t('删除二级菜单') }}</el-button>
        </div>
      </section>
    </div>
    <section v-if="layout" class="placeholder-settings">
      <div class="placeholder-heading">
        <strong>{{ t('空位占位图标') }}</strong>
        <el-switch v-model="layout.placeholder.enabled" :aria-label="t('启用空位占位图标')" />
      </div>
      <div v-if="layout.placeholder.enabled" class="placeholder-fields">
        <label>{{ t('占位物品') }}
          <el-select-v2 v-model="layout.placeholder.material" filterable :options="options" :aria-label="t('占位物品')" :height="240">
            <template #default="{ item: option }"><span class="option"><InventoryItemIcon :type="option.value" :size="20" />{{ option.label }}</span></template>
          </el-select-v2>
        </label>
        <label>{{ t('占位名称') }}<el-input v-model="layout.placeholder.name" maxlength="80" /></label>
        <label>{{ t('占位描述') }}<el-input v-model="layout.placeholder.lore" maxlength="512" /></label>
      </div>
    </section>
  </section>
</template>

<style scoped>
.menu-workspace { min-height:240px; color:var(--lc-text); }
.page-header,.heading,.actions,.option,.pick { display:flex; align-items:center; gap:10px; }
.page-header,.heading,.pick { justify-content:space-between; }
.page-header { flex-wrap:wrap; }
.actions { gap:4px; }
.actions .el-button { margin:0; padding:0 10px; }
.el-button :deep(span) { gap:6px; }
.editor { display:grid; grid-template-columns:minmax(0, 1.6fr) minmax(280px, 1fr); margin-top:20px; border-block:1px solid var(--lc-line); }
.page-tabs { display:flex; align-items:center; gap:4px; overflow:auto; padding-bottom:12px; }
.page-tabs button { flex:none; min-height:34px; padding:0 12px; color:var(--lc-text-soft); background:transparent; border:1px solid var(--lc-line); border-radius:4px; cursor:pointer; }
.page-tabs button.active { color:var(--el-color-primary); border-color:var(--el-color-primary); background:var(--el-color-primary-light-9); }
.page-tabs .el-button { flex:none; margin:0; }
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
.pick { margin-top:18px; font-size:14px; min-height:36px; }
.option { min-height:24px; }
.add { width:100%; }
.page-delete { margin-top:18px; padding-top:14px; border-top:1px solid var(--lc-line); }
.placeholder-settings { padding:18px 0; border-bottom:1px solid var(--lc-line); }
.placeholder-heading { display:flex; align-items:center; justify-content:space-between; gap:12px; }
.placeholder-fields { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:14px; margin-top:16px; }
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
  .placeholder-fields { grid-template-columns:minmax(0,1fr); }
}
</style>
