<script setup>
import SectionError from './SectionError.vue'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useAuth } from '../../stores/auth'
import { api, resolveEndpoint } from '../../api'
import { useAutoRefresh } from '../../utils/autoRefresh'
import { groupFields, latestRequest, missingRequired, requireSuccess } from '../../utils/panel'
import FieldInput from './FieldInput.vue'
import WorkspaceTabs from './WorkspaceTabs.vue'
import ChatAppearance from '../chat/ChatAppearance.vue'
import { t } from '../../i18n'

const props = defineProps({ section: Object, namespace: String, active: { type: Boolean, default: true }, hideTitle: Boolean })
const model = reactive({})
const loading = ref(false)
const saving = ref(false)
const loaded = ref(false)
const error = ref(null)
const saveError = ref(null)
const lastSaved = ref(null)
const begin = latestRequest()
const auth = useAuth()
const baseline = ref('{}')
const dirty = computed(() => loaded.value && JSON.stringify(model) !== baseline.value)
const savedValues = computed(() => JSON.parse(baseline.value))
const modified = computed(() => new Set(!dirty.value ? [] : Object.keys(model).filter(key =>
  JSON.stringify(model[key]) !== JSON.stringify(savedValues.value[key]))))
const canSave = computed(() => auth.can(props.section.savePermission))
const fieldGroups = computed(() => groupFields((props.section.fields || []).filter(field => field.type !== 'world-aliases')))
const activeGroup = ref('')
const hasAppearance = computed(() => props.namespace === 'chat' && Array.isArray(model.worldAliases))
const editorGroups = computed(() => [
  ...fieldGroups.value.map((group, index) => ({ id: `fields-${index}`, title: group.title || '基本设置', fields: group.fields })),
  ...(hasAppearance.value ? [{ id: 'appearance', title: '世界与预览' }] : [])
])
const tabs = computed(() => editorGroups.value.map(group => ({
  id: group.id, label: group.title,
  dirty: group.fields?.some(field => modified.value.has(field.key)) ?? modified.value.has('worldAliases')
})))

function revertField(key, event) {
  if (saving.value || loading.value || !canSave.value || !modified.value.has(key)) return
  const input = event.currentTarget.closest('.field-cell')?.querySelector('input:not(:disabled), textarea:not(:disabled), [role="switch"]')
  model[key] = JSON.parse(baseline.value)[key]
  saveError.value = null
  input?.focus({ preventScroll: true })
}
watch(editorGroups, groups => {
  if (!groups.some(group => group.id === activeGroup.value)) activeGroup.value = groups[0]?.id || ''
}, { immediate: true })
let discardPrompt
let refreshing = false

async function confirmDiscard() {
  if (saving.value) {
    ElMessage.warning(t('正在保存，请等待保存完成'))
    return false
  }
  if (!dirty.value) return true
  if (!discardPrompt) {
    discardPrompt = ElMessageBox.confirm(t('有尚未保存的修改，确定放弃这些修改吗？'), t('未保存的修改'), {
      type: 'warning', confirmButtonText: t('放弃修改'), cancelButtonText: t('继续编辑'), distinguishCancelAndClose: true
    }).then(() => true, () => false).finally(() => { discardPrompt = null })
  }
  return discardPrompt
}

function beforeUnload(event) {
  if (!dirty.value && !saving.value) return
  event.preventDefault()
  event.returnValue = ''
}

async function load(background = false) {
  background = background === true
  if (refreshing || loading.value || (background && (dirty.value || saving.value)) || (!background && !await confirmDiscard())) return
  const current = begin()
  refreshing = true
  if (!background || !loaded.value) loading.value = true
  try {
    const data = props.section.loadEndpoint
      ? requireSuccess(await api.get(resolveEndpoint(props.section.loadEndpoint, props.namespace))) : {}
    if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error(t('表单接口返回格式错误'))
    if (!current() || (background && (dirty.value || saving.value))) return
    // Only replace the model after a successful load. Failed loads cannot save defaults.
    for (const key of Object.keys(model)) delete model[key]
    for (const f of props.section.fields || []) {
      model[f.key] = data[f.key] !== undefined ? data[f.key] : f.defaultValue !== undefined ? f.defaultValue : ['bool', 'boolean'].includes(f.type) ? false : null
    }
    if (!current()) return
    error.value = null
    saveError.value = null
    baseline.value = JSON.stringify(model)
    loaded.value = true
  } catch (e) {
    if (current()) error.value = { status: e.status, message: e.message }
  } finally {
    refreshing = false
    if (current()) loading.value = false
  }
}

async function save() {
  if (saving.value || loading.value || !loaded.value || !props.section.saveEndpoint || !canSave.value) return
  const missing = missingRequired(props.section.fields, model)
  if (missing) {
    activeGroup.value = editorGroups.value.find(group => group.fields?.some(field => field.key === missing.key))?.id || activeGroup.value
    return ElMessage.warning(t('请填写「{label}」', { label: t(missing.label) }))
  }
  saving.value = true
  saveError.value = null
  try {
    const body = Object.fromEntries(Object.entries(model).filter(([, v]) => v !== null && v !== undefined))
    const saved = JSON.stringify(model)
    const r = requireSuccess(await api.post(resolveEndpoint(props.section.saveEndpoint, props.namespace), body), t('保存失败'))
    baseline.value = saved
    lastSaved.value = saved
    ElMessage.success(t(r?.message || '已保存'))
  } catch (e) {
    saveError.value = { status: e.status, message: e.message }
  } finally { saving.value = false }
  if (!saveError.value) {
    window.dispatchEvent(new CustomEvent('lc:panel-changed', { detail: { namespace: props.namespace } }))
  }
}

useAutoRefresh(() => load(true), {
  namespace: props.namespace,
  active: () => props.active && !dirty.value && !saving.value,
  immediate: true
})
onBeforeRouteLeave(confirmDiscard)
onBeforeRouteUpdate((to, from) => to.path === from.path || confirmDiscard())
onMounted(() => {
  window.addEventListener('beforeunload', beforeUnload)
})
onBeforeUnmount(() => {
  begin() // Ignore responses arriving after this form has been removed.
  window.removeEventListener('beforeunload', beforeUnload)
})
</script>

<template>
  <section class="form-surface" v-loading="loading" :aria-busy="loading || saving">
    <header v-if="!hideTitle" class="surface-header">
      <h2><Icon name="sliders-horizontal" :size="15" />{{ t(section.title || '设置') }}</h2>
      <span v-if="dirty" class="dirty-state" role="status">{{ t('尚未保存') }}</span>
    </header>
    <div v-if="section.saveEndpoint && !canSave" class="read-only"><Icon name="lock-keyhole" :size="14" />{{ t('当前账号仅可查看此配置。') }}</div>
    <SectionError :error="error || saveError" />
    <el-button v-if="error" @click="load" :disabled="loading">{{ t('重新加载') }}</el-button>
    <el-form v-if="loaded" :disabled="saving || loading" label-position="top" @submit.prevent="save" class="panel-form">
      <WorkspaceTabs v-if="editorGroups.length > 1" v-model="activeGroup" class="form-groups" group :items="tabs" label="设置分组" />
      <div v-for="group in editorGroups.filter(item => item.fields)" v-show="activeGroup === group.id" :key="group.id" class="field-group" role="group" :aria-label="t(group.title)">
        <div class="fields-grid">
          <div v-for="f in group.fields" :key="f.key" class="field-cell" :class="{ 'field-wide': ['textarea', 'code'].includes(f.type), 'field-toggle': ['bool', 'boolean'].includes(f.type) }">
            <el-form-item :data-field-key="f.key" :label="t(f.label)" :required="f.required" :class="{ 'field-switch': ['bool', 'boolean'].includes(f.type) }">
              <FieldInput v-if="canSave" v-model="model[f.key]" :field="f" />
              <span v-else class="read-value">{{ f.type === 'password' ? '••••••' : ['bool', 'boolean'].includes(f.type) ? t([true, 'true', 1, '1'].includes(model[f.key]) ? '是' : '否') : model[f.key] ?? '-' }}</span>
              <div v-if="f.help" class="help">{{ t(f.help) }}</div>
            </el-form-item>
            <Transition name="reset-dot">
              <button v-if="canSave && section.saveEndpoint && modified.has(f.key)" type="button" class="reset-field"
                :disabled="saving || loading" :aria-label="`${t('撤销此项修改')} · ${t(f.label)}`"
                :title="t('撤销此项修改')" @click="revertField(f.key, $event)">
                <Icon name="rotate-ccw" :size="14" />
              </button>
            </Transition>
          </div>
        </div>
      </div>
      <ChatAppearance v-if="hasAppearance" v-show="activeGroup === 'appearance'" :model="model" :disabled="!canSave || saving || loading" />
      <footer v-if="section.saveEndpoint" class="form-actions" :class="{ 'is-writing': saving }">
        <Transition name="save-response" mode="out-in">
          <span v-if="saving" class="save-status is-saving" key="saving" role="status">{{ t('正在保存，请稍候…') }}</span>
          <span v-else-if="saveError" class="save-status" key="error" role="alert"><Icon name="circle-alert" :size="15" />{{ t('保存失败') }}</span>
          <span v-else-if="!dirty && lastSaved === baseline" class="save-status" key="saved" role="status"><Icon name="circle-check" :size="15" />{{ t('已保存') }}</span>
          <span v-else-if="hideTitle && dirty" class="dirty-state action-dirty" key="draft" role="status">{{ t('尚未保存') }} · {{ modified.size }}</span>
        </Transition>
        <el-button @click="load" :disabled="saving"><Icon name="rotate-ccw" :size="14" />{{ t('重新加载') }}</el-button>
        <el-button v-if="canSave" type="primary" native-type="submit" :loading="saving" :disabled="!dirty || loading"><Icon name="save" :size="14" />{{ t(section.submitLabel || '保存设置') }}</el-button>
      </footer>
    </el-form>
    <div v-else-if="loading" class="initial-loading" role="status">{{ t('正在加载当前配置…') }}</div>
  </section>
</template>

<style scoped>
.form-surface { padding:0; color:var(--lc-text); min-width:0; container-type:inline-size; }
.surface-header { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px 12px; padding-bottom: 10px; border-bottom: 1px solid var(--lc-line); margin-bottom: 16px; }
h2 { display: flex; align-items: center; gap: 8px; font-size: 15px; font-weight: 600; line-height: 1.5; margin: 0; }
h2 :deep(svg) { flex: none; color: var(--lc-text-soft); }
.dirty-state { padding: 2px 7px; border-radius: 6px; background: var(--el-color-warning-light-9); font-size: 12px; color: var(--el-color-warning-dark-2); }
.read-only { display: flex; align-items: center; gap: 7px; padding: 8px 10px; background: var(--el-fill-color-light); border-radius: 6px; font-size: 12px; margin-bottom: 12px; color: var(--lc-text-soft); }
.initial-loading { min-height: 72px; display: grid; place-items: center; color: var(--lc-text-soft); font-size: 12px; }
.help { font-size: 12px; color: var(--lc-text-soft); line-height: 1.6; width: 100%; overflow-wrap: anywhere; }
.read-value { min-height: 36px; display: flex; align-items: center; overflow-wrap: anywhere; }
.panel-form { width: 100%; min-width: 0; }
.field-group { min-width:0; }
.fields-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 18px 28px; min-width: 0; max-width:1080px; }
.field-cell { position:relative; min-width:0; }
.field-toggle { display:grid; }
.field-cell :deep(.el-form-item__label) { padding-inline-end:32px !important; }
.reset-field { position:absolute; inset-inline-end:0; top:-4px; width:28px; height:28px; display:grid; place-items:center; border:0; background:transparent; border-radius:50%; color:var(--lc-accent); cursor:pointer; }
.field-toggle .reset-field { inset-inline-end:60px; top:14px; }
.reset-field::before { content:''; position:absolute; width:7px; height:7px; border-radius:50%; background:var(--el-color-warning); }
.reset-field :deep(svg) { opacity:0; transform:rotate(85deg) scale(.6); }
.reset-field:is(:hover,:focus-visible) { background:var(--lc-selected-bg); }
.reset-field:is(:hover,:focus-visible)::before { opacity:0; scale:0; }
.reset-field:is(:hover,:focus-visible) :deep(svg) { opacity:1; transform:none; }
@media (hover:none) {
  .reset-field::before { display:none; }
  .reset-field :deep(svg) { opacity:1; transform:none; }
  .reset-field { color:var(--el-color-warning); background:var(--el-color-warning-light-9); }
}
.panel-form :deep(.el-form-item) { min-width: 0; margin-bottom: 0; align-self: start; }
.panel-form :deep(.el-form-item__label) { height: auto; font-size: 13px; line-height: 1.6; padding: 0 0 7px; margin: 0; white-space: normal; overflow-wrap: anywhere; }
.panel-form :deep(.el-form-item__content) { min-width: 0; line-height: 1.6; gap: 6px; }
.panel-form :deep(.el-input__wrapper), .panel-form :deep(.el-select__wrapper) { min-height: 36px; }
.panel-form :deep(.el-input__inner), .panel-form :deep(.el-select__wrapper) { font-size: 13px; }
.panel-form :deep(.el-input-number .el-input__inner) { text-align: left; }
.panel-form .field-switch { display:grid; grid-template-columns:1fr auto; align-self:stretch; padding:10px 14px; background:var(--lc-surface-muted); border-radius:10px; }
.panel-form .field-switch :deep(.el-form-item__label) { align-self:center; padding:0; }
.panel-form .field-switch :deep(.el-form-item__content) { display:contents; }
.field-switch .help { grid-column:1/-1; }
.field-switch :deep(.el-switch) { height: 36px; margin: 0; }
.field-wide { grid-column: 1 / -1; }
.save-status { margin-inline-end:auto; display:flex; align-items:center; gap:6px; font-size:13px; color:var(--el-color-success); }
.save-status[role="alert"] { color:var(--el-color-danger); }
.save-status.is-saving { color:var(--lc-accent); }
.save-response-enter-active { transition:opacity var(--motion-fast),transform var(--motion-standard) var(--motion-spring); }
.save-response-enter-from { opacity:0; transform:translateY(4px) scale(.92); }
.form-actions { position:sticky; bottom:0; z-index:2; background:var(--lc-surface); display: flex; flex-wrap: wrap; justify-content: flex-end; align-items: center; gap: 8px; padding: 16px 0; margin-top: 24px; border-top: 1px solid var(--el-border-color-light); }
.form-actions .el-button { margin: 0; gap: 6px; }
.form-actions .action-dirty { margin-inline-end:auto; }
.form-actions.is-writing::before { content:''; position:absolute; top:-1px; inset-inline:0; height:2px; background:var(--lc-accent); }
@media (prefers-reduced-motion: no-preference) {
  .reset-field::before,.reset-field :deep(svg),.reset-dot-enter-active,.reset-dot-leave-active { transition:opacity var(--motion-fast),scale var(--motion-standard) var(--motion-spring),transform var(--motion-standard) var(--motion-spring-soft); }
  .reset-dot-enter-from,.reset-dot-leave-to { opacity:0; scale:.35; }
  .reset-dot-leave-active { pointer-events:none; }
  .form-actions.is-writing::before { background:linear-gradient(90deg, transparent, var(--lc-accent), transparent) 140% 0 / 36% 100% no-repeat; animation:save-sweep 1s linear infinite; }
  @keyframes save-sweep { from { background-position:-60% 0; } to { background-position:160% 0; } }
}
@container (max-width: 520px) { .fields-grid { grid-template-columns: minmax(0, 1fr); gap: 18px; } .form-actions { justify-content: flex-start; } }
@media (prefers-reduced-motion: reduce) { .form-surface :deep(*) { transition: none !important; animation: none !important; } }
</style>
