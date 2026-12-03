<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../../api'
import { useAuth } from '../../stores/auth'
import { requireSuccess } from '../../utils/panel'
import MinecraftTextPreview from '../text-preview/MinecraftTextPreview.vue'
import InventoryItemIcon from './InventoryItemIcon.vue'
import { t } from '../../i18n'
import { INVENTORY_GROUPS, customDataText, draftErrors, enchantmentName, itemDraft, materialName, searchInventory, slotLabel } from './inventory'

const props = defineProps({ modelValue: Boolean, player: { type: Object, default: null } })
const emit = defineEmits(['update:modelValue'])
const auth = useAuth()
const visible = computed({ get: () => props.modelValue, set: value => emit('update:modelValue', value) })
const snapshot = ref(null)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const stale = ref(false)
const selectedSlot = ref(null)
const draft = reactive(itemDraft())
let generation = 0
let discardPrompt
const busy = computed(() => loading.value || saving.value)
const canEdit = computed(() => auth.can('core.players.inventory.manage'))
const selected = computed(() => snapshot.value?.slots.find(item => item.slot === selectedSlot.value))
const catalog = computed(() => snapshot.value?.enchantments || [])
const search = ref('')
const results = computed(() => searchInventory(snapshot.value?.slots || [], catalog.value, search.value))
const selectedData = computed(() => customDataText(selected.value?.customData))
const dirty = computed(() => selected.value && !selected.value.empty && JSON.stringify(draft) !== JSON.stringify(itemDraft(selected.value)))
const validation = computed(() => selected.value && !selected.value.empty ? draftErrors(draft, selected.value, catalog.value) : [])
const unusualEnchantments = computed(() => draft.enchantments.filter(entry => entry.level > (catalog.value.find(item => item.key === entry.key)?.maxLevel || 255)))
const nameFormats = computed(() => [{ label: 'MiniMessage', value: 'minimessage' }, { label: t('颜色代码'), value: 'legacy' }])
const selectedLabel = computed(() => labelFor(selectedSlot.value))

function labelFor(slot) {
  const [label, number] = slotLabel(slot)
  return t(label, { slot: number })
}
function itemAt(slot) { return snapshot.value?.slots.find(item => item.slot === slot) || { slot, empty: true } }
function itemTitle(slot) {
  const item = itemAt(slot)
  return item.empty ? `${labelFor(slot)} · ${t('空')}` : `${labelFor(slot)} · ${materialName(item.type)} × ${item.amount}`
}
function applySnapshot(value, keepSelection = true) {
  if (!Array.isArray(value?.slots) || !Array.isArray(value?.enchantments)) throw new Error(t('背包数据返回格式错误'))
  snapshot.value = value
  const slot = keepSelection && value.slots.some(item => item.slot === selectedSlot.value)
    ? selectedSlot.value : value.slots.find(item => !item.empty)?.slot ?? 0
  selectedSlot.value = slot
  Object.assign(draft, itemDraft(itemAt(slot)))
  stale.value = false
}
async function discardDraft() {
  if (!dirty.value) return true
  if (!discardPrompt) {
    discardPrompt = ElMessageBox.confirm(t('放弃尚未保存的物品修改？'), t('未保存的修改'), {
      type: 'warning', confirmButtonText: t('放弃修改'), cancelButtonText: t('继续编辑')
    }).then(() => true).catch(() => false).finally(() => { discardPrompt = null })
  }
  return discardPrompt
}
async function selectSlot(slot) {
  if (busy.value || slot === selectedSlot.value || !await discardDraft()) return
  selectedSlot.value = slot
  Object.assign(draft, itemDraft(itemAt(slot)))
}
async function load(confirm = true) {
  if (busy.value || !props.player?.uuid || confirm && !await discardDraft()) return
  const current = ++generation
  loading.value = true
  error.value = ''
  try {
    const value = requireSuccess(await api.get(`/api/players/${encodeURIComponent(props.player.uuid)}/inventory`))
    if (current !== generation || !props.modelValue) return
    applySnapshot(value)
  } catch (failure) {
    if (current === generation) error.value = failure.message
  } finally {
    if (current === generation) loading.value = false
  }
}
function resetDraft() { Object.assign(draft, itemDraft(selected.value)) }
function addEnchantment() { draft.enchantments.push({ key: '', level: 1 }) }
function unavailableEnchantment(key, index) {
  return draft.enchantments.some((entry, other) => other !== index && (entry.key === key ||
    catalog.value.find(item => item.key === key)?.conflicts?.includes(entry.key) ||
    catalog.value.find(item => item.key === entry.key)?.conflicts?.includes(key)))
}
async function save() {
  if (busy.value || !canEdit.value || !dirty.value || stale.value || validation.value.length || selected.value?.empty) return
  const player = props.player?.uuid
  const slot = selectedSlot.value
  const current = generation
  saving.value = true
  error.value = ''
  try {
    const confirmed = await ElMessageBox.confirm(t('确认保存 {name} 的 {item}？', {
      name: snapshot.value.player?.name || props.player.name, item: materialName(selected.value.type)
    }), t('修改玩家物品'), { type: 'warning', confirmButtonText: t('保存修改'), cancelButtonText: t('取消') }).then(() => true).catch(() => false)
    if (!confirmed || current !== generation || !props.modelValue) return
    const value = requireSuccess(await api.post(`/api/players/${encodeURIComponent(player)}/inventory/${slot}`, {
      ...itemDraft(draft), revision: selected.value.revision, confirmed: true
    }))
    if (current !== generation || !props.modelValue) return
    applySnapshot(value)
    ElMessage.success(t('物品已保存'))
  } catch (failure) {
    if (current !== generation) return
    stale.value = failure.status === 409 || failure.status === 0
    error.value = failure.status === 409 ? t('背包已发生变化，请刷新后重新编辑。') : failure.message
  } finally {
    if (current === generation) saving.value = false
  }
}
async function beforeClose(done) {
  if (!saving.value && await discardDraft()) done()
}
watch(() => [props.modelValue, props.player?.uuid], ([open]) => {
  generation++
  loading.value = false
  saving.value = false
  error.value = ''
  snapshot.value = null
  search.value = ''
  selectedSlot.value = null
  stale.value = false
  if (open && auth.can('core.players.inventory.view')) load(false)
}, { immediate: true })
function beforeUnload(event) {
  if (!props.modelValue || !dirty.value && !saving.value) return
  event.preventDefault()
  event.returnValue = ''
}
const leave = () => !props.modelValue || !saving.value && discardDraft()
onBeforeRouteLeave(leave)
onBeforeRouteUpdate(leave)
onMounted(() => window.addEventListener('beforeunload', beforeUnload))
onUnmounted(() => { generation++; window.removeEventListener('beforeunload', beforeUnload) })
</script>

<template>
  <el-dialog v-model="visible" :title="t('{name} 的背包', { name: player?.name || '' })" width="1120px"
    class="inventory-dialog" :before-close="beforeClose" :show-close="!saving" :close-on-click-modal="false" append-to-body destroy-on-close>
    <div class="inventory-toolbar">
      <span class="muted">{{ t(canEdit ? '在线玩家背包' : '只读背包') }}</span>
      <el-tooltip :content="t('刷新背包')"><el-button :aria-label="t('刷新背包')" :loading="loading" :disabled="saving" @click="load()"><Icon name="refresh-cw" :size="16" /></el-button></el-tooltip>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon class="inventory-error" />
    <div v-loading="loading" class="inventory-workspace">
      <template v-if="snapshot">
        <div class="inventory-board">
          <div class="inventory-search">
            <el-input v-model="search" clearable :placeholder="t('搜索材质 ID、物品名称或附魔')" :aria-label="t('搜索材质 ID、物品名称或附魔')">
              <template #prefix><Icon name="search" :size="15" /></template>
            </el-input>
            <span role="status" class="muted">
              {{ results ? t('匹配 {slots} 格，共 {amount} 件', { slots: results.matches.size, amount: results.amount }) : '' }}
            </span>
          </div>
          <section v-for="group in INVENTORY_GROUPS" :key="group.id" class="inventory-group" :aria-label="t(group.label)">
            <h3>{{ t(group.label) }}</h3>
            <div class="inventory-grid-scroll">
              <div class="inventory-grid" :class="`inventory-grid-${group.id}`">
                <button v-for="slot in group.slots" :key="slot" type="button" class="inventory-slot"
                  :class="{ selected: selectedSlot === slot, matched: results?.matches.has(slot), empty: itemAt(slot).empty, enchanted: itemAt(slot).enchantments?.length }"
                  :aria-label="itemTitle(slot)" :aria-pressed="selectedSlot === slot" :title="itemTitle(slot)" :disabled="busy" @click="selectSlot(slot)">
                  <span class="slot-number">{{ group.id === 'equipment' ? labelFor(slot) : slot < 9 ? slot + 1 : slot - 8 }}</span>
                  <InventoryItemIcon v-if="!itemAt(slot).empty" :type="itemAt(slot).type" />
                  <span v-if="!itemAt(slot).empty" class="slot-type">{{ materialName(itemAt(slot).type).split(' ').at(-1) }}</span>
                  <span v-if="!itemAt(slot).empty" class="slot-amount">{{ itemAt(slot).amount }}</span>
                  <span v-if="itemAt(slot).maxDurability" class="slot-durability" :style="{ '--durability': `${Math.max(0, 1 - itemAt(slot).damage / itemAt(slot).maxDurability) * 100}%` }" />
                </button>
              </div>
            </div>
          </section>
        </div>
        <section v-if="selected" class="inventory-editor" :aria-label="selectedLabel">
          <header class="item-heading">
            <div><h3>{{ selectedLabel }}</h3><span class="item-material">{{ selected.empty ? t('空槽位') : selected.type }}</span></div>
            <InventoryItemIcon v-if="!selected.empty" :type="selected.type" :size="32" />
          </header>
          <el-empty v-if="selected.empty" :description="t('此槽位没有物品')" :image-size="64" />
          <el-form v-else label-position="top" :disabled="!canEdit || busy || stale" @submit.prevent="save">
            <el-form-item :label="t('物品名称')">
              <el-input v-model="draft.displayName" maxlength="1024" :aria-label="t('物品名称')" clearable />
            </el-form-item>
            <el-form-item :label="t('名称格式')">
              <el-segmented v-model="draft.displayNameFormat" :options="nameFormats" :aria-label="t('名称格式')" />
              <MinecraftTextPreview v-if="draft.displayName" :text="draft.displayName" :legacy="draft.displayNameFormat === 'legacy'" :placeholder-api="false" :show-help="false" label="物品名称预览" />
            </el-form-item>
            <div class="item-number-fields">
              <el-form-item :label="t('数量')"><el-input-number v-model="draft.amount" :min="1" :max="selected.maxStackSize || 64" :precision="0" controls-position="right" :aria-label="t('物品数量')" /></el-form-item>
              <el-form-item v-if="selected.maxDurability" :label="t('耐久损耗 / {max}', { max: selected.maxDurability })"><el-input-number v-model="draft.damage" :min="0" :max="selected.maxDurability" :precision="0" controls-position="right" :aria-label="t('耐久损耗')" /></el-form-item>
            </div>
            <div class="enchantments-heading"><h4>{{ t('附魔') }}</h4><el-tooltip v-if="canEdit" :content="t('添加附魔')"><el-button :aria-label="t('添加附魔')" :disabled="busy || stale" @click="addEnchantment"><Icon name="plus" :size="15" /></el-button></el-tooltip></div>
            <div v-for="(enchantment, index) in draft.enchantments" :key="index" class="enchantment-row">
              <el-select v-model="enchantment.key" filterable :placeholder="t('选择附魔')" :aria-label="t('附魔类型')">
                <el-option v-for="entry in catalog" :key="entry.key" :label="enchantmentName(entry)" :value="entry.key" :disabled="unavailableEnchantment(entry.key, index)" />
              </el-select>
              <el-input-number v-model="enchantment.level" :min="1" :max="255" :precision="0" controls-position="right" :aria-label="t('附魔等级')" />
              <el-tooltip :content="t('移除附魔')"><el-button :aria-label="t('移除附魔')" :disabled="!canEdit || busy || stale" @click="draft.enchantments.splice(index, 1)"><Icon name="trash-2" :size="15" /></el-button></el-tooltip>
            </div>
            <p v-if="!draft.enchantments.length" class="muted item-empty">{{ t('没有附魔') }}</p>
            <el-alert v-if="unusualEnchantments.length" :title="t('附魔等级高于原版上限')" type="warning" :closable="false" show-icon />
            <p v-for="message in validation" :key="message" class="item-validation" role="alert">{{ t(message) }}</p>
            <div v-if="canEdit" class="item-save">
              <el-button :disabled="!dirty || busy" @click="resetDraft"><Icon name="undo-2" :size="15" />{{ t('重置') }}</el-button>
              <el-button type="primary" native-type="submit" :loading="saving" :disabled="!dirty || busy || stale || !!validation.length"><Icon name="save" :size="15" />{{ t('保存修改') }}</el-button>
            </div>
          </el-form>
          <details v-if="!selected.empty && selectedData" class="item-data"><summary>{{ t('自定义数据') }}</summary><pre>{{ selectedData }}</pre></details>
        </section>
      </template>
      <el-empty v-else-if="!loading" :description="t('背包暂不可用')" :image-size="64" />
    </div>
  </el-dialog>
</template>

<style scoped>
.inventory-toolbar { display:flex; align-items:center; justify-content:space-between; gap:12px; margin-bottom:16px; font-size:12px; }
.inventory-toolbar .el-button { width:36px; padding:0; }
.inventory-search { display:flex; align-items:center; flex-wrap:wrap; gap:8px 12px; margin-bottom:16px; font-size:12px; }
.inventory-search .el-input { flex:1; min-width:min(100%, 200px); }
.inventory-slot.matched::after { content:""; position:absolute; top:3px; right:3px; width:7px; height:7px; border-radius:50%; background:var(--el-color-success); }
.inventory-slot.matched { background:var(--el-color-success-light-9); }
.inventory-error { margin-bottom:16px; }
.inventory-workspace { display:grid; grid-template-columns:minmax(0,1fr) minmax(280px,340px); gap:28px; min-height:320px; align-items:start; }
.inventory-board,.inventory-group,.inventory-editor { min-width:0; }
.inventory-group + .inventory-group { margin-top:24px; }
.inventory-group h3,.item-heading h3 { font-size:13px; font-weight:600; margin:0 0 9px; }
.inventory-grid-scroll { overflow-x:auto; overscroll-behavior-x:contain; padding:3px; margin:-3px; scrollbar-width:thin; }
.inventory-grid { display:grid; grid-template-columns:repeat(9,minmax(44px,1fr)); gap:5px; min-width:436px; padding-bottom:4px; }
.inventory-grid-equipment { grid-template-columns:repeat(5,minmax(44px,1fr)); min-width:0; max-width:330px; }
.inventory-slot { position:relative; display:flex; flex-direction:column; align-items:center; justify-content:center; width:100%; aspect-ratio:1; min-height:50px; min-width:0; overflow:hidden; padding:13px 2px 7px; border:1px solid var(--lc-line); border-radius:5px; background:var(--el-fill-color-extra-light); color:var(--lc-text); cursor:pointer; transition:background-color var(--motion-fast),border-color var(--motion-fast); }
.inventory-slot:hover { background:var(--el-fill-color); }
.inventory-slot.selected { border-color:var(--lc-accent); box-shadow:inset 0 0 0 1px var(--lc-accent); background:var(--el-color-primary-light-9); }
.inventory-slot.enchanted :deep(.material-icon),.inventory-slot.enchanted > .lc-icon { filter:drop-shadow(0 0 2px #a269e0); }
.inventory-slot.empty { background:var(--lc-surface); }
.slot-number { position:absolute; inset:2px auto auto 4px; font-size:9px; line-height:1.3; color:var(--lc-text-soft); }
.slot-type { display:block; width:100%; overflow:hidden; text-overflow:ellipsis; font-size:8px; line-height:1.3; text-align:center; white-space:nowrap; }
.slot-amount { position:absolute; bottom:2px; right:3px; font-size:11px; line-height:1; font-variant-numeric:tabular-nums; font-weight:650; background:var(--el-fill-color-extra-light); padding:1px; }
.slot-durability { position:absolute; inset:auto 4px 2px; height:2px; background:var(--el-border-color); }
.slot-durability::before { content:""; display:block; height:100%; width:var(--durability); background:var(--el-color-success); }
.inventory-editor { border-left:1px solid var(--lc-line); padding-left:24px; }
.item-heading { display:flex; align-items:center; justify-content:space-between; gap:12px; padding-bottom:16px; border-bottom:1px solid var(--lc-line); margin-bottom:18px; }
.item-heading > div { min-width:0; }
.item-heading h3 { margin:0 0 3px; }
.item-material { display:block; font-size:11px; color:var(--lc-text-soft); overflow-wrap:anywhere; }
.item-number-fields { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:12px; }
.item-number-fields :deep(.el-input-number) { width:100%; }
.inventory-editor :deep(.el-form-item__content) { min-width:0; }
.inventory-editor :deep(.minecraft-preview) { width:100%; }
.enchantments-heading { display:flex; align-items:center; justify-content:space-between; margin:2px 0 10px; gap:12px; }
.enchantments-heading h4 { margin:0; font-size:13px; font-weight:600; }
.enchantments-heading .el-button,.enchantment-row > .el-button { width:32px; padding:0; flex:none; }
.enchantment-row { display:flex; gap:6px; margin-bottom:8px; align-items:center; min-width:0; }
.enchantment-row > .el-select { flex:1; min-width:0; }
.enchantment-row > .el-input-number { width:88px; flex:none; }
.item-empty { font-size:12px; margin:0 0 18px; }
.item-validation { font-size:12px; color:var(--el-color-danger); margin:8px 0; }
.item-save { display:flex; justify-content:flex-end; flex-wrap:wrap; gap:8px; margin-top:20px; }
.item-save .el-button { margin:0; }
.item-data { margin-top:20px; padding-top:14px; border-top:1px solid var(--lc-line); font-size:12px; }
.item-data summary { cursor:pointer; color:var(--lc-text-soft); min-height:32px; }
.item-data pre { margin:10px 0 0; max-height:220px; overflow:auto; padding:10px; background:var(--el-fill-color-light); border-radius:4px; font-size:11px; white-space:pre-wrap; overflow-wrap:anywhere; }
@media (max-width:800px) {
  .inventory-workspace { grid-template-columns:minmax(0,1fr); gap:24px; }
  .inventory-grid { grid-template-columns:repeat(9,minmax(44px,1fr)); }
  .inventory-grid-equipment { grid-template-columns:repeat(5,minmax(44px,1fr)); }
  .inventory-editor { padding:20px 0 0; border-left:0; border-top:1px solid var(--lc-line); }
  .inventory-toolbar .el-button,.enchantments-heading .el-button,.enchantment-row > .el-button { width:44px; height:44px; }
  .enchantment-row > .el-input-number { width:96px; }
}
</style>
