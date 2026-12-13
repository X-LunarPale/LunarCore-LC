<script setup>
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { onBeforeRouteLeave } from 'vue-router'
import { api } from '../api'
import CodeEditor from '../components/CodeEditor.vue'
import { useAuth } from '../stores/auth'
import { t } from '../i18n'
import { requireSuccess } from '../utils/panel'

const PaperWorkspace = defineAsyncComponent(() => import('../components/paper/PaperWorkspace.vue'))
const BrandingSettings = defineAsyncComponent(() => import('../components/branding/BrandingSettings.vue'))

const auth = useAuth()
const activeTab = ref('paper')
const paperDirty = ref(false)
const paperBusy = ref(false)
const brandDirty = ref(false)
const brandBusy = ref(false)
const canEditCore = computed(() => auth.can('core.config.edit'))

const content = ref('')
const original = ref('')
const path = ref('')
const fingerprint = ref('')
const conflict = ref(false)
const loading = ref(false)
const saving = ref(false)
const saveState = ref('')
const validating = ref(false)
const validation = ref(null)
const loadError = ref(null)
const loaded = ref(false)
let loadRevision = 0

const dirty = computed(() => content.value !== original.value)
const checkpoint = computed(() => {
  if (conflict.value || saveState.value === 'failed') return { state: 'failed', label: t('保存失败') }
  if (saveState.value === 'writing') return { state: 'writing', label: t('正在保存，请稍候…') }
  if (dirty.value) return { state: 'draft', label: t('尚未保存') }
  if (saveState.value === 'saved') return { state: 'saved', label: t('已保存') }
  return { state: 'idle', label: '' }
})

async function load() {
  if (!canEditCore.value || saving.value || loading.value || validating.value) return
  const revision = ++loadRevision
  loading.value = true
  try {
    if (dirty.value) {
      const discard = await ElMessageBox.confirm(t('重新加载会丢弃未保存修改，确定继续吗？'), t('重新加载'), { type: 'warning' }).then(() => true).catch(() => false)
      if (!discard) return
    }
    const r = requireSuccess(await api.get('/api/config'))
    if (typeof r?.content !== 'string' || typeof r.fingerprint !== 'string' || !r.fingerprint) {
      throw new Error(t('配置返回格式错误'))
    }
    if (revision !== loadRevision) return
    loaded.value = true
    loadError.value = null
    content.value = r.content
    original.value = r.content
    path.value = r.path
    fingerprint.value = r.fingerprint
    conflict.value = false
    saveState.value = ''
    validation.value = null
  } catch (e) {
    if (revision === loadRevision) {
      loadError.value = e.message
      ElMessage.error(e.message)
    }
  } finally {
    if (revision === loadRevision) loading.value = false
  }
}

async function validate() {
  if (!canEditCore.value || validating.value || saving.value || loading.value || !loaded.value) return
  const submitted = content.value
  validating.value = true
  validation.value = null
  try {
    const r = await api.post('/api/config/validate', { content: submitted })
    if (content.value !== submitted) return
    validation.value = r
  } catch (e) {
    ElMessage.error(e.message)
  } finally { validating.value = false }
}

async function save() {
  if (!canEditCore.value || saving.value || loading.value || validating.value || !loaded.value || conflict.value) return
  saving.value = true
  if (!dirty.value) { saving.value = false; return ElMessage.info(t('没有修改')) }
  const ok = await ElMessageBox.confirm(t('保存并重载核心配置？'), t('保存配置'), { type: 'warning' }).then(() => true).catch(() => false)
  if (!ok) { saving.value = false; return }
  const submitted = content.value
  saveState.value = 'writing'
  validation.value = null
  try {
    const r = requireSuccess(await api.post('/api/config', { content: submitted, fingerprint: fingerprint.value }))
    if (typeof r?.fingerprint !== 'string' || !r.fingerprint) {
      conflict.value = true
      return
    }
    original.value = submitted
    fingerprint.value = r.fingerprint
    saveState.value = 'saved'
    ElMessage({ type: r.webChanged ? 'warning' : 'success', message: r.message, duration: r.webChanged ? 8000 : 3000 })
  } catch (e) {
    saveState.value = 'failed'
    if (e.status === 409) conflict.value = true
    else ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}

function beforeUnload(e) {
  if (dirty.value || paperDirty.value || brandDirty.value || saving.value || paperBusy.value || brandBusy.value) {
    e.preventDefault()
    e.returnValue = ''
  }
}

onBeforeRouteLeave(async () => {
  if (saving.value || paperBusy.value || brandBusy.value) { ElMessage.warning(t('配置正在保存，请等待操作完成。')); return false }
  if (!dirty.value && !paperDirty.value && !brandDirty.value) return true
  return ElMessageBox.confirm(t('配置尚未保存，确定离开吗？'), t('未保存'), { type: 'warning' }).then(() => true).catch(() => false)
})

onMounted(() => {
  window.addEventListener('beforeunload', beforeUnload)
})
onBeforeUnmount(() => window.removeEventListener('beforeunload', beforeUnload))
watch(activeTab, value => { if (value === 'core' && !loaded.value) load() })
watch(content, () => {
  validation.value = null
  saveState.value = ''
})
</script>

<template>
  <div class="page config-page">
    <header class="page-header"><h1 class="page-title"><Icon name="file-cog" />{{ t('服务器配置') }}</h1></header>
    <el-tabs v-model="activeTab">
      <el-tab-pane name="paper" lazy><template #label>{{ t('Paper 设置') }}<el-tag v-if="paperDirty" class="tab-state" size="small" type="warning">{{ t('未保存') }}</el-tag></template><PaperWorkspace @dirty-change="paperDirty = $event" @busy-change="paperBusy = $event" /></el-tab-pane>
      <el-tab-pane name="branding" lazy><template #label>{{ t('品牌设置') }}<el-tag v-if="brandDirty" class="tab-state" size="small" type="warning">{{ t('未保存') }}</el-tag></template><BrandingSettings @dirty-change="brandDirty = $event" @busy-change="brandBusy = $event" /></el-tab-pane>
      <el-tab-pane v-if="canEditCore" name="core" lazy><template #label>{{ t('核心配置') }}<el-tag v-if="dirty" class="tab-state" size="small" type="warning">{{ t('未保存') }}</el-tag></template>
    <el-alert v-if="loadError" class="config-alert" type="error" :title="t('配置加载失败')" :description="loadError" show-icon :closable="false" />
    <el-alert v-if="conflict" class="config-alert" type="warning" :title="t('保存前请重新读取配置')" :description="t('当前草稿已保留，重新读取前请核对修改。')" show-icon :closable="false" />
    <el-alert v-if="validation && !validation.ok" class="config-alert" type="error" :title="t('YAML 校验未通过')" :description="validation.error" show-icon />
    <section class="editor-panel" v-loading="loading">
      <div class="editor-toolbar">
        <div class="file-info" :title="path" :data-checkpoint="checkpoint.state">
          <svg class="checkpoint" width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M6 3v18m-3 0h6" />
            <path class="pennant" d="M6 4c6-4 8 4 15 0v9c-7 4-9-4-15 0Z" fill="currentColor" />
          </svg>
          <strong>config.yml</strong>
          <span role="status">{{ checkpoint.label }}</span>
        </div>
        <div class="editor-actions">
          <el-tooltip :content="t('重新加载')"><el-button class="icon-button" :aria-label="t('重新加载')" :disabled="loading || saving || validating" @click="load"><Icon name="rotate-ccw" :size="15" /></el-button></el-tooltip>
          <el-tooltip :content="t('校验')"><el-button class="icon-button" :data-valid="validation?.ok" :aria-label="t('校验')" :loading="validating" :disabled="!loaded || loading || saving" @click="validate"><Icon :name="validation && !validation.ok ? 'circle-alert' : 'check-check'" :size="15" /></el-button></el-tooltip>
          <el-button type="primary" :loading="saving" :disabled="!dirty || !loaded || loading || validating || conflict" @click="save"><Icon name="save" :size="14" />{{ t('保存并重载') }}</el-button>
        </div>
      </div>
      <div class="editor-body"><CodeEditor v-model="content" :readonly="loading || saving || !loaded" height="clamp(360px, calc(100dvh - 310px), 860px)" @save="save" /></div>
      <div class="editor-status">
        <code>{{ path }}</code>
        <span role="status"><template v-if="validation?.ok"><Icon name="circle-check" :size="14" />{{ t('YAML 格式正确') }}</template></span>
      </div>
    </section>
    <details class="config-notes"><summary>{{ t('配置说明') }}</summary><p>{{ t('密码与密钥以') }} <code>******</code> {{ t('显示，保留占位符即可保留原值。') }}</p><p>{{ t('修改') }} <code>web</code> {{ t('配置后，需执行') }} <code>/lc web reload</code> {{ t('生效。') }}</p></details>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<style scoped>
.tab-state { margin-left: 8px; }
.editor-panel { min-width: 0; overflow: hidden; border: 1px solid var(--el-border-color); border-radius: 7px; background: var(--lc-surface); }
.editor-toolbar { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 12px; padding: 10px 12px; border-bottom: 1px solid var(--el-border-color-light); }
.file-info { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; min-width: 0; color: var(--lc-text-soft); font-size: 12px; }
.file-info strong { font-size: 13px; font-weight: 600; color:var(--lc-text); }
.file-info[data-checkpoint="draft"] { color:var(--el-color-warning-dark-2); }
.file-info[data-checkpoint="failed"] { color:var(--el-color-danger); }
.file-info[data-checkpoint="writing"] { color:var(--lc-accent); }
.file-info[data-checkpoint="saved"], .editor-status > span { color:var(--el-color-success); }
.pennant { fill-opacity:.1; transform-origin:6px 8px; }
[data-checkpoint="draft"] .pennant, [data-checkpoint="failed"] .pennant { transform:translateY(5px) scaleX(.75); }
[data-checkpoint="saved"] .pennant { fill-opacity:.8; }
.editor-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.editor-actions > .el-button { margin-left: 0; }
.editor-actions .icon-button { width: 34px; padding: 0; }
.editor-actions [data-valid="true"] { color:var(--el-color-success); border-color:currentColor; }
.editor-actions [data-valid="false"] { color:var(--el-color-danger); border-color:currentColor; }
.editor-body { padding: 4px; }
.editor-status { display:flex; align-items:center; justify-content:space-between; flex-wrap:wrap; gap:4px 12px; padding: 8px 12px; font-size: 11px; color: var(--lc-text-soft); border-top: 1px solid var(--el-border-color-light); overflow-wrap: anywhere; }
.editor-status > span { display:flex; align-items:center; gap:4px; font-size:12px; }
.editor-status code { padding: 0; background: none; }
.config-alert { margin-bottom: 12px; }
.config-notes { padding: 14px 2px 0; color: var(--lc-text-soft); font-size: 12px; }
.config-notes summary { cursor: pointer; width: fit-content; }
.config-notes p { margin: 10px 0 0; line-height: 1.8; }
code { background: var(--el-fill-color-light); border-radius: 3px; padding: 2px 4px; overflow-wrap: anywhere; }
@media (max-width: 580px) { .file-info { width: 100%; } }
@media (prefers-reduced-motion: no-preference) {
  .file-info { transition:color var(--motion-fast); }
  .pennant { transition:transform var(--motion-standard) var(--motion-spring), fill-opacity var(--motion-fast); }
  [data-checkpoint="writing"] .pennant { animation:flag-wave .46s ease-in-out infinite alternate; }
  [data-checkpoint="saved"] .checkpoint, .editor-actions [data-valid] :deep(svg) { animation:lc-selection-in var(--motion-standard) var(--motion-spring); }
  @keyframes flag-wave { from { transform:translateY(4px) scaleX(.7); } to { transform:translateY(2px) skewY(-7deg); } }
}
</style>
